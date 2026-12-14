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
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** JDBC storage for the railway application using an embedded H2 database. */
final class JdbcDataStore implements AutoCloseable {

    private static final String BOOKING_STATUS_CHECK = "bookings_valid_status "
            + "CHECK (booking_status IN ('CONFIRMED', 'WAITLISTED', 'CANCELLED'))";

    private static final Map<Integer, Integer> DEMO_AVAILABLE_PERCENT = Map.ofEntries(
            Map.entry(12001, 48), Map.entry(12002, 50), Map.entry(12003, 46),
            Map.entry(12004, 50), Map.entry(12005, 45), Map.entry(12006, 48),
            Map.entry(12007, 0), Map.entry(12008, 50), Map.entry(12009, 47),
            Map.entry(12010, 50), Map.entry(12011, 45), Map.entry(12012, 0));
    private static final int DEMO_RELEASE_GROUP_SIZE = 4;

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

    static String jdbcUrl(Path path) throws IOException {
        String file = path.toAbsolutePath().normalize().toString().replace(File.separatorChar, '/');
        if (file.indexOf(';') >= 0) {
            throw new IOException("RAILWAY_DB_PATH cannot contain a semicolon in an H2 file path.");
        }
        return "jdbc:h2:file:" + file + ";DB_CLOSE_ON_EXIT=FALSE;WRITE_DELAY=0";
    }

    static JdbcDataStore open(Path path, RailwayService service) throws IOException, SQLException {
        Connection connection = DriverManager.getConnection(jdbcUrl(path), "sa", "");
        JdbcDataStore store = new JdbcDataStore(connection);
        try {
            store.createSchema();
            connection.setAutoCommit(false);
            if (store.isInitialized()) {
                store.inTransaction(() -> {
                    store.insertMissingTrains(service.getAllTrains());
                    store.assignDemoAccount();
                    store.loadState(service);
                    store.seedDemoBookings(service);
                    return null;
                });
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
        AccountService.initializeSchema(connection);
        try (Statement sql = connection.createStatement()) {
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS railway_initialized (id INT PRIMARY KEY CHECK (id = 1))");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS demo_bookings_initialized (id INT PRIMARY KEY CHECK (id = 1))");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS train_seats ("
                    + "train_number INT PRIMARY KEY, available_seats INT NOT NULL CHECK (available_seats >= 0))");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS trains ("
                    + "train_number INT PRIMARY KEY REFERENCES train_seats(train_number), "
                    + "train_name VARCHAR NOT NULL, source_station VARCHAR NOT NULL, destination_station VARCHAR NOT NULL, "
                    + "source_station_name VARCHAR, source_station_code VARCHAR, "
                    + "destination_station_name VARCHAR, destination_station_code VARCHAR, "
                    + "total_seats INT NOT NULL CHECK (total_seats > 0), "
                    + "fare_per_seat DOUBLE PRECISION NOT NULL CHECK (fare_per_seat > 0), "
                    + "departure_time TIME NOT NULL, arrival_time TIME NOT NULL)");
            // Existing source_station and destination_station columns store city names.
            sql.executeUpdate("ALTER TABLE trains ADD COLUMN IF NOT EXISTS source_station_name VARCHAR");
            sql.executeUpdate("ALTER TABLE trains ADD COLUMN IF NOT EXISTS source_station_code VARCHAR");
            sql.executeUpdate("ALTER TABLE trains ADD COLUMN IF NOT EXISTS destination_station_name VARCHAR");
            sql.executeUpdate("ALTER TABLE trains ADD COLUMN IF NOT EXISTS destination_station_code VARCHAR");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS bookings ("
                    + "booking_order BIGINT GENERATED ALWAYS AS IDENTITY UNIQUE, "
                    + "pnr BIGINT PRIMARY KEY, train_number INT NOT NULL REFERENCES train_seats(train_number), "
                    + "total_fare DOUBLE PRECISION NOT NULL, booking_status VARCHAR NOT NULL, "
                    + "CONSTRAINT " + BOOKING_STATUS_CHECK + ")");
            sql.executeUpdate("ALTER TABLE bookings ADD COLUMN IF NOT EXISTS demo_booking BOOLEAN DEFAULT FALSE NOT NULL");
            sql.executeUpdate("ALTER TABLE bookings ADD COLUMN IF NOT EXISTS owner_account_id BIGINT REFERENCES accounts(account_id)");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS booking_passengers ("
                    + "pnr BIGINT NOT NULL REFERENCES bookings(pnr), passenger_order INT NOT NULL, "
                    + "passenger_id INT NOT NULL, name VARCHAR NOT NULL, age INT NOT NULL, "
                    + "gender VARCHAR NOT NULL, phone_number VARCHAR NOT NULL, PRIMARY KEY (pnr, passenger_order))");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS contact_messages ("
                    + "id BIGINT PRIMARY KEY, name VARCHAR NOT NULL, email VARCHAR NOT NULL, "
                    + "subject VARCHAR NOT NULL, message VARCHAR NOT NULL, submitted_at VARCHAR NOT NULL)");
        }
        migrateBookingStatusCheck();
    }

    private void migrateBookingStatusCheck() throws SQLException {
        String query = "SELECT t.CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS t "
                + "JOIN INFORMATION_SCHEMA.CHECK_CONSTRAINTS c ON c.CONSTRAINT_CATALOG = t.CONSTRAINT_CATALOG "
                + "AND c.CONSTRAINT_SCHEMA = t.CONSTRAINT_SCHEMA AND c.CONSTRAINT_NAME = t.CONSTRAINT_NAME "
                + "WHERE t.TABLE_SCHEMA = CURRENT_SCHEMA AND t.TABLE_NAME = 'BOOKINGS' "
                + "AND c.CHECK_CLAUSE LIKE '%BOOKING_STATUS%' AND c.CHECK_CLAUSE LIKE '%CONFIRMED%' "
                + "AND c.CHECK_CLAUSE LIKE '%CANCELLED%' AND c.CHECK_CLAUSE NOT LIKE '%WAITLISTED%'";
        List<String> oldChecks = new ArrayList<>();
        try (Statement sql = connection.createStatement(); ResultSet rows = sql.executeQuery(query)) {
            while (rows.next()) {
                oldChecks.add(rows.getString("CONSTRAINT_NAME"));
            }
        }
        // Install the replacement before removing the old two-status check.
        try (Statement sql = connection.createStatement()) {
            sql.executeUpdate("ALTER TABLE bookings ADD CONSTRAINT IF NOT EXISTS " + BOOKING_STATUS_CHECK);
            for (String oldCheck : oldChecks) {
                sql.executeUpdate("ALTER TABLE bookings DROP CONSTRAINT IF EXISTS " + sql.enquoteIdentifier(oldCheck, true));
            }
        }
    }

    private boolean isInitialized() throws SQLException {
        try (Statement sql = connection.createStatement();
             ResultSet rows = sql.executeQuery("SELECT id FROM railway_initialized WHERE id = 1 FOR UPDATE")) {
            return rows.next();
        }
    }

    private void seed(RailwayService service, List<Map<String, Object>> contacts) throws SQLException {
        inTransaction(() -> {
            insertMissingTrains(service.getAllTrains());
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
            seedDemoBookings(service);
            return null;
        });
    }

    private void insertMissingTrains(List<Train> trains) throws SQLException {
        String seatsInsert = "INSERT INTO train_seats (train_number, available_seats) SELECT ?, ? "
                + "WHERE NOT EXISTS (SELECT 1 FROM train_seats WHERE train_number = ?)";
        String trainsInsert = "INSERT INTO trains (train_number, train_name, source_station, destination_station, "
                + "total_seats, fare_per_seat, departure_time, arrival_time) SELECT ?, ?, ?, ?, ?, ?, ?, ? "
                + "WHERE NOT EXISTS (SELECT 1 FROM trains WHERE train_number = ?)";
        String stationsBackfill = "UPDATE trains SET source_station_name = COALESCE(source_station_name, ?), "
                + "source_station_code = COALESCE(source_station_code, ?), "
                + "destination_station_name = COALESCE(destination_station_name, ?), "
                + "destination_station_code = COALESCE(destination_station_code, ?) WHERE train_number = ? "
                + "AND (source_station_name IS NULL OR source_station_code IS NULL "
                + "OR destination_station_name IS NULL OR destination_station_code IS NULL)";
        try (PreparedStatement seats = connection.prepareStatement(seatsInsert);
             PreparedStatement catalog = connection.prepareStatement(trainsInsert);
             PreparedStatement stations = connection.prepareStatement(stationsBackfill)) {
            for (Train train : trains) {
                int trainNumber = train.getTrainNumber();
                seats.setInt(1, trainNumber);
                seats.setInt(2, train.getAvailableSeats());
                seats.setInt(3, trainNumber);
                seats.addBatch();

                catalog.setInt(1, trainNumber);
                catalog.setString(2, train.getTrainName());
                catalog.setString(3, train.getSource());
                catalog.setString(4, train.getDestination());
                catalog.setInt(5, train.getTotalSeats());
                catalog.setDouble(6, train.getFarePerSeat());
                catalog.setObject(7, train.getDepartureTime());
                catalog.setObject(8, train.getArrivalTime());
                catalog.setInt(9, trainNumber);
                catalog.addBatch();

                stations.setString(1, train.getSourceStation());
                stations.setString(2, train.getSourceStationCode());
                stations.setString(3, train.getDestinationStation());
                stations.setString(4, train.getDestinationStationCode());
                stations.setInt(5, trainNumber);
                stations.addBatch();
            }
            seats.executeBatch();
            catalog.executeBatch();
            stations.executeBatch();
        }
    }

    private void loadTrains(RailwayService service) throws SQLException {
        String query = "SELECT t.train_number, t.train_name, t.source_station, t.destination_station, "
                + "t.source_station_name, t.source_station_code, t.destination_station_name, t.destination_station_code, "
                + "t.total_seats, t.fare_per_seat, t.departure_time, t.arrival_time, s.available_seats "
                + "FROM trains t JOIN train_seats s ON s.train_number = t.train_number ORDER BY t.train_number";
        List<Train> trains = new ArrayList<>();
        try (Statement sql = connection.createStatement(); ResultSet rows = sql.executeQuery(query)) {
            while (rows.next()) {
                int trainNumber = rows.getInt("train_number");
                int totalSeats = rows.getInt("total_seats");
                int availableSeats = rows.getInt("available_seats");
                if (availableSeats < 0 || availableSeats > totalSeats) {
                    throw new SQLException("Invalid stored seat count for train " + trainNumber);
                }
                trains.add(new Train(trainNumber, rows.getString("train_name"), rows.getString("source_station"),
                        rows.getString("destination_station"), totalSeats, availableSeats, rows.getDouble("fare_per_seat"),
                        rows.getObject("departure_time", LocalTime.class), rows.getObject("arrival_time", LocalTime.class),
                        rows.getString("source_station_name"), rows.getString("source_station_code"),
                        rows.getString("destination_station_name"), rows.getString("destination_station_code")));
            }
        }
        service.getAllTrains().clear();
        service.getAllTrains().addAll(trains);
    }

    private void loadState(RailwayService service) throws SQLException {
        loadTrains(service);

        // Sort the result so bookings and their passengers keep their original display order.
        String query = "SELECT b.pnr, b.train_number, b.total_fare, b.booking_status, b.demo_booking, b.owner_account_id, "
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
                            rows.getString("booking_status"), rows.getBoolean("demo_booking"),
                            rows.getObject("owner_account_id", Long.class));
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

    private void assignDemoAccount() throws SQLException {
        try (PreparedStatement sql = connection.prepareStatement(
                "UPDATE bookings SET owner_account_id = ? WHERE demo_booking AND owner_account_id IS NULL")) {
            sql.setLong(1, AccountService.DEMO_ACCOUNT_ID);
            sql.executeUpdate();
        }
    }

    /** Called under the initialization transaction so the marker, bookings, and seat counts commit together. */
    private void seedDemoBookings(RailwayService service) throws SQLException {
        try (Statement sql = connection.createStatement();
             ResultSet marker = sql.executeQuery("SELECT id FROM demo_bookings_initialized WHERE id = 1")) {
            if (marker.next()) {
                return;
            }
        }

        long demoPnr = 9_000_000_000L;
        for (Train train : service.getAllTrains()) {
            Integer availablePercent = DEMO_AVAILABLE_PERCENT.get(train.getTrainNumber());
            if (availablePercent == null) {
                continue;
            }
            int targetSeats = (int) (train.getTotalSeats() * (long) availablePercent / 100);
            int seatsToBook = train.getAvailableSeats() - targetSeats;
            // Keep a small group on sold-out trains so a single cancellation can demonstrate promotion.
            int groupSize = availablePercent == 0 && seatsToBook > DEMO_RELEASE_GROUP_SIZE
                    ? DEMO_RELEASE_GROUP_SIZE : seatsToBook;
            while (seatsToBook > 0) {
                while (service.findBookingByPnr(demoPnr) != null) {
                    demoPnr++;
                }
                saveDemoBooking(service, train, demoPnr++, groupSize);
                seatsToBook -= groupSize;
                groupSize = seatsToBook;
            }
        }

        try (Statement sql = connection.createStatement()) {
            sql.executeUpdate("INSERT INTO demo_bookings_initialized (id) VALUES (1)");
        }
    }

    private void saveDemoBooking(RailwayService service, Train train, long pnr, int seats) throws SQLException {
        PassengerManager passengers = service.getPassengerManager();
        passengers.clearPassengers();
        for (int i = 1; i <= seats; i++) {
            passengers.addPassenger("Demo Passenger " + i, 30, "Other", "0000000000");
        }
        Booking booking = new Booking(pnr, train, passengers.getPassengers(),
                service.calculateFare(train.getTrainNumber(), seats), Booking.CONFIRMED, true,
                AccountService.DEMO_ACCOUNT_ID);
        int previousSeats = train.getAvailableSeats();
        if (!train.bookSeats(seats)) {
            throw new SQLException("Unable to assign seats for sample booking on train " + train.getTrainNumber());
        }
        updateSeats(train, previousSeats);
        insertBooking(booking);
        service.getAllBookings().add(booking);
        passengers.clearPassengers();
    }

    synchronized void saveBooking(Booking booking, int previousSeats) throws SQLException {
        inTransaction(() -> {
            updateSeats(booking.getTrain(), previousSeats);
            insertBooking(booking);
            return null;
        });
    }

    synchronized boolean claimUnownedBooking(long pnr, String phoneNumber, long accountId) throws SQLException {
        String update = "UPDATE bookings SET owner_account_id = ? WHERE pnr = ? AND owner_account_id IS NULL "
                + "AND NOT demo_booking AND EXISTS (SELECT 1 FROM booking_passengers p "
                + "WHERE p.pnr = bookings.pnr AND p.phone_number = ?)";
        return inTransaction(() -> {
            try (PreparedStatement claim = connection.prepareStatement(update)) {
                claim.setLong(1, accountId);
                claim.setLong(2, pnr);
                claim.setString(3, phoneNumber);
                return claim.executeUpdate() == 1;
            }
        });
    }

    synchronized void saveCancellation(Booking booking, String previousStatus, int previousSeats, List<Booking> promoted)
            throws SQLException {
        inTransaction(() -> {
            updateSeats(booking.getTrain(), previousSeats);
            try (PreparedStatement sql = connection.prepareStatement(
                    "UPDATE bookings SET booking_status = ?, total_fare = ? WHERE pnr = ? AND booking_status = ?")) {
                updateBookingStatus(sql, booking, previousStatus);
                for (Booking promotion : promoted) {
                    updateBookingStatus(sql, promotion, Booking.WAITLISTED);
                }
            }
            return null;
        });
    }

    private void updateBookingStatus(PreparedStatement sql, Booking booking, String previousStatus) throws SQLException {
        sql.setString(1, booking.getBookingStatus());
        sql.setDouble(2, booking.getTotalFare());
        sql.setLong(3, booking.getPnrNumber());
        sql.setString(4, previousStatus);
        if (sql.executeUpdate() != 1) {
            throw new SQLException("Stored booking changed before its status could be updated.");
        }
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
                "INSERT INTO bookings (pnr, train_number, total_fare, booking_status, demo_booking, owner_account_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?)")) {
            sql.setLong(1, booking.getPnrNumber());
            sql.setInt(2, booking.getTrain().getTrainNumber());
            sql.setDouble(3, booking.getTotalFare());
            sql.setString(4, booking.getBookingStatus());
            sql.setBoolean(5, booking.isDemoBooking());
            sql.setObject(6, booking.getOwnerAccountId());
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
