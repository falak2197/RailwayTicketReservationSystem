import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** JDBC storage for the railway application using an embedded H2 database. */
final class JdbcDataStore implements AutoCloseable {

    private final Connection connection;

    private JdbcDataStore(Connection connection) {
        this.connection = connection;
    }

    static Path resolveDatabasePath() {
        String configuredPath = System.getenv("RAILWAY_DB_PATH");
        if (configuredPath != null && !configuredPath.isBlank()) {
            return Paths.get(configuredPath).toAbsolutePath().normalize();
        }
        return LegacyDataImport.resolveDataDir().resolve("railway");
    }

    static JdbcDataStore open(Path path, RailwayService service) throws IOException, SQLException {
        String file = path.toAbsolutePath().normalize().toString().replace(File.separatorChar, '/');
        if (file.indexOf(';') >= 0) {
            throw new IOException("RAILWAY_DB_PATH cannot contain a semicolon in an H2 file path.");
        }
        Connection connection = DriverManager.getConnection(
                "jdbc:h2:file:" + file + ";DB_CLOSE_ON_EXIT=FALSE;WRITE_DELAY=0", "sa", "");
        JdbcDataStore store = new JdbcDataStore(connection);
        try {
            store.createSchema();
            connection.setAutoCommit(false);
            if (store.isInitialized()) {
                store.loadState(service);
                connection.commit();
            } else {
                LegacyDataImport.importState(service);
                List<Map<String, Object>> contacts = LegacyDataImport.readContactsForImport();
                store.seed(service, contacts);
            }
            return store;
        } catch (IOException | SQLException | RuntimeException e) {
            try {
                store.close();
            } catch (SQLException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }

    private void createSchema() throws SQLException {
        try (Statement sql = connection.createStatement()) {
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS railway_initialized (id INT PRIMARY KEY CHECK (id = 1))");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS train_seats ("
                    + "train_number INT PRIMARY KEY, available_seats INT NOT NULL CHECK (available_seats >= 0))");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS bookings ("
                    + "booking_order BIGINT GENERATED ALWAYS AS IDENTITY UNIQUE, "
                    + "pnr BIGINT PRIMARY KEY, train_number INT NOT NULL REFERENCES train_seats(train_number), "
                    + "total_fare DOUBLE PRECISION NOT NULL, booking_status VARCHAR NOT NULL "
                    + "CHECK (booking_status IN ('CONFIRMED', 'CANCELLED')))");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS booking_passengers ("
                    + "pnr BIGINT NOT NULL REFERENCES bookings(pnr), passenger_order INT NOT NULL, "
                    + "passenger_id INT NOT NULL, name VARCHAR NOT NULL, age INT NOT NULL, "
                    + "gender VARCHAR NOT NULL, phone_number VARCHAR NOT NULL, PRIMARY KEY (pnr, passenger_order))");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS contact_messages ("
                    + "id BIGINT PRIMARY KEY, name VARCHAR NOT NULL, email VARCHAR NOT NULL, "
                    + "subject VARCHAR NOT NULL, message VARCHAR NOT NULL, submitted_at VARCHAR NOT NULL)");
        }
    }

    private boolean isInitialized() throws SQLException {
        try (Statement sql = connection.createStatement();
             ResultSet rows = sql.executeQuery("SELECT id FROM railway_initialized WHERE id = 1")) {
            return rows.next();
        }
    }

    private void seed(RailwayService service, List<Map<String, Object>> contacts) throws SQLException {
        inTransaction(() -> {
            try (PreparedStatement sql = connection.prepareStatement(
                    "INSERT INTO train_seats (train_number, available_seats) VALUES (?, ?)")) {
                for (Train train : service.getAllTrains()) {
                    sql.setInt(1, train.getTrainNumber());
                    sql.setInt(2, train.getAvailableSeats());
                    sql.addBatch();
                }
                sql.executeBatch();
            }
            for (Booking booking : service.getAllBookings()) {
                insertBooking(booking);
            }
            for (Map<String, Object> contact : contacts) {
                insertContact(((Number) contact.get("id")).longValue(), (String) contact.get("name"),
                        (String) contact.get("email"), (String) contact.get("subject"),
                        (String) contact.get("message"), (String) contact.get("submittedAt"));
            }
            try (Statement sql = connection.createStatement()) {
                sql.executeUpdate("INSERT INTO railway_initialized (id) VALUES (1)");
            }
            return null;
        });
    }

    private void loadState(RailwayService service) throws SQLException {
        try (PreparedStatement sql = connection.prepareStatement(
                "SELECT available_seats FROM train_seats WHERE train_number = ?")) {
            for (Train train : service.getAllTrains()) {
                sql.setInt(1, train.getTrainNumber());
                try (ResultSet row = sql.executeQuery()) {
                    if (!row.next()) {
                        throw new SQLException("Missing stored seat count for train " + train.getTrainNumber());
                    }
                    int seats = row.getInt("available_seats");
                    if (seats < 0 || seats > train.getTotalSeats()) {
                        throw new SQLException("Invalid stored seat count for train " + train.getTrainNumber());
                    }
                    train.setAvailableSeats(seats);
                }
            }
        }

        // Sort the result so bookings and their passengers keep their original display order.
        String query = "SELECT b.pnr, b.train_number, b.total_fare, b.booking_status, "
                + "p.passenger_id, p.name, p.age, p.gender, p.phone_number "
                + "FROM bookings b LEFT JOIN booking_passengers p ON p.pnr = b.pnr "
                + "ORDER BY b.booking_order, p.passenger_order";
        int maxPassengerId = 100;
        try (Statement sql = connection.createStatement(); ResultSet rows = sql.executeQuery(query)) {
            Booking booking = null;
            while (rows.next()) {
                long pnr = rows.getLong("pnr");
                if (booking == null || pnr != booking.getPnrNumber()) {
                    Train train = service.findTrainByNumber(rows.getInt("train_number"));
                    if (train == null) {
                        throw new SQLException("Unknown train in stored booking " + pnr);
                    }
                    booking = new Booking(pnr, train, new ArrayList<>(), rows.getDouble("total_fare"),
                            rows.getString("booking_status"));
                    service.getAllBookings().add(booking);
                }
                int id = rows.getInt("passenger_id");
                if (rows.wasNull()) {
                    throw new SQLException("No passengers in stored booking " + pnr);
                }
                booking.getPassengers().add(new Passenger(id, rows.getString("name"), rows.getInt("age"),
                        rows.getString("gender"), rows.getString("phone_number")));
                maxPassengerId = Math.max(maxPassengerId, id);
            }
        }
        service.getPassengerManager().ensureNextPassengerId(maxPassengerId + 1);
    }

    synchronized void saveBooking(Booking booking, int previousSeats) throws SQLException {
        inTransaction(() -> {
            updateSeats(booking.getTrain(), previousSeats);
            insertBooking(booking);
            return null;
        });
    }

    synchronized void saveCancellation(Booking booking, int previousSeats) throws SQLException {
        inTransaction(() -> {
            updateSeats(booking.getTrain(), previousSeats);
            try (PreparedStatement sql = connection.prepareStatement(
                    "UPDATE bookings SET booking_status = 'CANCELLED' WHERE pnr = ? AND booking_status = 'CONFIRMED'")) {
                sql.setLong(1, booking.getPnrNumber());
                if (sql.executeUpdate() != 1) {
                    throw new SQLException("Stored booking changed before cancellation.");
                }
            }
            return null;
        });
    }

    private void updateSeats(Train train, int previousSeats) throws SQLException {
        try (PreparedStatement sql = connection.prepareStatement(
                "UPDATE train_seats SET available_seats = ? WHERE train_number = ? AND available_seats = ?")) {
            sql.setInt(1, train.getAvailableSeats());
            sql.setInt(2, train.getTrainNumber());
            sql.setInt(3, previousSeats);
            if (sql.executeUpdate() != 1) {
                throw new SQLException("Stored seat availability changed for train " + train.getTrainNumber());
            }
        }
    }

    private void insertBooking(Booking booking) throws SQLException {
        try (PreparedStatement sql = connection.prepareStatement(
                "INSERT INTO bookings (pnr, train_number, total_fare, booking_status) VALUES (?, ?, ?, ?)")) {
            sql.setLong(1, booking.getPnrNumber());
            sql.setInt(2, booking.getTrain().getTrainNumber());
            sql.setDouble(3, booking.getTotalFare());
            sql.setString(4, booking.getBookingStatus());
            sql.executeUpdate();
        }

        try (PreparedStatement sql = connection.prepareStatement(
                "INSERT INTO booking_passengers (pnr, passenger_order, passenger_id, name, age, gender, phone_number) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            int order = 0;
            for (Passenger passenger : booking.getPassengers()) {
                sql.setLong(1, booking.getPnrNumber());
                sql.setInt(2, order++);
                sql.setInt(3, passenger.getPassengerId());
                sql.setString(4, passenger.getName());
                sql.setInt(5, passenger.getAge());
                sql.setString(6, passenger.getGender());
                sql.setString(7, passenger.getPhoneNumber());
                sql.addBatch();
            }
            sql.executeBatch();
        }
    }

    synchronized long saveContactMessage(String name, String email, String subject, String message) throws SQLException {
        return inTransaction(() -> {
            long id;
            try (Statement sql = connection.createStatement();
                 ResultSet row = sql.executeQuery("SELECT COALESCE(MAX(id), 0) + 1 FROM contact_messages")) {
                row.next();
                id = row.getLong(1);
            }
            insertContact(id, name, email, subject, message, Instant.now().toString());
            return id;
        });
    }

    private void insertContact(long id, String name, String email, String subject, String message, String submittedAt)
            throws SQLException {
        try (PreparedStatement sql = connection.prepareStatement(
                "INSERT INTO contact_messages (id, name, email, subject, message, submitted_at) VALUES (?, ?, ?, ?, ?, ?)")) {
            sql.setLong(1, id);
            sql.setString(2, name);
            sql.setString(3, email);
            sql.setString(4, subject);
            sql.setString(5, message);
            sql.setString(6, submittedAt);
            sql.executeUpdate();
        }
    }

    private <T> T inTransaction(SqlWork<T> work) throws SQLException {
        try {
            T result = work.run();
            connection.commit();
            return result;
        } catch (SQLException | RuntimeException e) {
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
            }
            throw e;
        }
    }

    @Override
    public synchronized void close() throws SQLException {
        connection.close();
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T run() throws SQLException;
    }
}
