import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reads the old JSON files when initializing a new database. */
final class LegacyDataImport {

    private static final String RAILWAY_DATA_FILE = "railway_data.json";
    private static final String CONTACT_DATA_FILE = "contact_messages.json";

    private LegacyDataImport() {
    }

    static Path resolveDataDir() {
        // Keep data/ at the project root even if launched from backend/.
        if (!Files.isDirectory(Paths.get("frontend")) && Files.isDirectory(Paths.get("..", "frontend"))) {
            return Paths.get("..", "data").toAbsolutePath().normalize();
        }
        return Paths.get("data").toAbsolutePath().normalize();
    }

    static void importState(RailwayService service) throws IOException {
        Path file = resolveDataDir().resolve(RAILWAY_DATA_FILE);
        String content = readImportSource(file);
        if (content.trim().isEmpty()) {
            return;
        }

        try {
            Map<String, Object> root = JsonUtil.parseObject(content);
            restoreSeats(service, requireList(root.get("trains"), "train list"));
            restoreBookings(service, requireList(root.get("bookings"), "booking list"));
        } catch (IllegalArgumentException e) {
            throw new IOException("Could not import " + file + ": " + e.getMessage(), e);
        }
    }

    private static void restoreSeats(RailwayService service, List<?> records) {
        Set<Integer> seenTrainNumbers = new HashSet<>();
        for (Object item : records) {
            Map<?, ?> row = requireObject(item, "train entry");
            Integer trainNumber = asInt(row.get("trainNumber"));
            Integer availableSeats = asInt(row.get("availableSeats"));
            Train train = trainNumber == null ? null : service.findTrainByNumber(trainNumber);
            if (train == null || availableSeats == null || availableSeats < 0
                    || availableSeats > train.getTotalSeats() || !seenTrainNumbers.add(trainNumber)) {
                throw new IllegalArgumentException("Invalid train number or seat availability.");
            }
            train.setAvailableSeats(availableSeats);
        }
    }

    private static void restoreBookings(RailwayService service, List<?> records) {
        Set<Long> seenPnrs = new HashSet<>();
        for (Booking existing : service.getAllBookings()) {
            seenPnrs.add(existing.getPnrNumber());
        }

        int maxPassengerId = 100;
        for (Object item : records) {
            Map<?, ?> row = requireObject(item, "booking entry");
            Long pnr = exactLong(row.get("pnrNumber"));
            Integer trainNumber = asInt(row.get("trainNumber"));
            Object fare = row.get("totalFare");
            double totalFare = fare instanceof Number ? ((Number) fare).doubleValue() : Double.NaN;
            String status = asString(row.get("bookingStatus"));
            Train train = trainNumber == null ? null : service.findTrainByNumber(trainNumber);
            if (pnr == null || pnr <= 0 || !seenPnrs.add(pnr) || train == null
                    || !Double.isFinite(totalFare) || totalFare < 0
                    || (!"CONFIRMED".equals(status) && !"CANCELLED".equals(status))) {
                throw new IllegalArgumentException("Invalid booking PNR, train, fare or status.");
            }

            List<?> passengerRows = requireList(row.get("passengers"), "passenger list");
            if (passengerRows.isEmpty()) {
                throw new IllegalArgumentException("Invalid passenger details.");
            }
            ArrayList<Passenger> passengers = new ArrayList<>();
            for (Object passengerRow : passengerRows) {
                Passenger passenger = restorePassenger(requireObject(passengerRow, "passenger details"));
                maxPassengerId = Math.max(maxPassengerId, passenger.getPassengerId());
                passengers.add(passenger);
            }
            service.getAllBookings().add(new Booking(pnr, train, passengers, totalFare, status));
        }
        service.getPassengerManager().ensureNextPassengerId(maxPassengerId + 1);
    }

    private static Passenger restorePassenger(Map<?, ?> row) {
        Integer id = asInt(row.get("passengerId"));
        String name = asString(row.get("name"));
        Integer age = asInt(row.get("age"));
        String gender = asString(row.get("gender"));
        String phone = asString(row.get("phoneNumber"));
        if (id == null || id <= 0 || id == Integer.MAX_VALUE || age == null
                || !PassengerValidator.isValidName(name) || !PassengerValidator.isValidAge(age)
                || !PassengerValidator.isValidGender(gender) || !PassengerValidator.isValidPhoneNumber(phone)) {
            throw new IllegalArgumentException("Invalid passenger details.");
        }
        return new Passenger(id, name.trim(), age, gender.trim(), phone.trim());
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> readContactsForImport() throws IOException {
        Path file = resolveDataDir().resolve(CONTACT_DATA_FILE);
        String content = readImportSource(file);
        List<Map<String, Object>> messages = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();
        try {
            for (Object item : JsonUtil.parseArray(content)) {
                Map<String, Object> row = (Map<String, Object>) requireObject(item, "contact entry");
                Long id = exactLong(row.get("id"));
                if (id == null || id <= 0 || !seenIds.add(id)
                        || !(row.get("name") instanceof String) || !(row.get("email") instanceof String)
                        || !(row.get("subject") instanceof String) || !(row.get("message") instanceof String)
                        || !(row.get("submittedAt") instanceof String)) {
                    throw new IllegalArgumentException("Invalid or duplicate contact entry.");
                }
                messages.add(row);
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("Could not import " + file + ": " + e.getMessage(), e);
        }
        return messages;
    }

    private static String readImportSource(Path file) throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            return "";
        }
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IOException("Could not read legacy data from " + file, e);
        }
    }

    private static List<?> requireList(Object value, String description) {
        if (!(value instanceof List<?>)) {
            throw new IllegalArgumentException("Invalid " + description + ".");
        }
        return (List<?>) value;
    }

    private static Map<?, ?> requireObject(Object value, String description) {
        if (!(value instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("Invalid " + description + ".");
        }
        return (Map<?, ?>) value;
    }

    private static Integer asInt(Object value) {
        Long number = exactLong(value);
        return number == null || number < Integer.MIN_VALUE || number > Integer.MAX_VALUE
                ? null : number.intValue();
    }

    private static Long exactLong(Object value) {
        if (value instanceof Long) {
            return (Long) value;
        }
        if (value instanceof Double) {
            double number = (Double) value;
            if (number >= Long.MIN_VALUE && number < 0x1.0p63 && number == Math.rint(number)) {
                return (long) number;
            }
        }
        return null;
    }

    private static String asString(Object value) {
        return value instanceof String ? (String) value : null;
    }
}
