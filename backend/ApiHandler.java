import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.InetAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

/**
 * ApiHandler.java
 * REST API controller bridging HTTP requests from the web frontend
 * directly to RailwayService and the existing Java business classes.
 */
public class ApiHandler implements HttpHandler {

    private static final String BOOKINGS_PATH = "/api/bookings";
    private static final String BOOKING_NOT_FOUND = "Booking not found.";
    private static final Duration CLAIM_WINDOW = Duration.ofMinutes(15);

    private final RailwayService railwayService;
    private final AccountService accountService;
    private final Object lock = new Object();
    private final AccountService.AttemptLimiter<Long> claimsByAccount = new AccountService.AttemptLimiter<>(10, CLAIM_WINDOW);
    private final AccountService.AttemptLimiter<InetAddress> claimsByAddress = new AccountService.AttemptLimiter<>(40, CLAIM_WINDOW);

    public ApiHandler(RailwayService railwayService, AccountService accountService) {
        this.railwayService = railwayService;
        this.accountService = accountService;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        String path = normalizePath(exchange.getRequestURI().getPath());
        boolean bookingRoute = BOOKINGS_PATH.equals(path) || path.startsWith(BOOKINGS_PATH + "/");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        if (bookingRoute) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
        } else {
            addCorsHeaders(exchange.getResponseHeaders());
        }

        String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
        if ("OPTIONS".equals(method)) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }

        try {
            if (bookingRoute) {
                handleBookingRoutes(exchange, method, path);
                return;
            }
            Map<String, String> query = parseQueryParams(exchange.getRequestURI().getRawQuery());
            if ("GET".equals(method) && "/api/trains".equals(path)) {
                handleGetAllTrains(exchange);
                return;
            }
            if ("GET".equals(method) && "/api/trains/search".equals(path)) {
                handleSearchTrains(exchange, query);
                return;
            }
            if ("GET".equals(method) && "/api/fare".equals(path)) {
                handleCalculateFare(exchange, query);
                return;
            }
            if ("POST".equals(method) && "/api/contact".equals(path)) {
                handleContactSubmission(exchange);
                return;
            }

            // Parameterized routes under /api/
            if (path.startsWith("/api/")) {
                String subPath = path.substring("/api/".length());
                String[] parts = subPath.split("/");

                if ("GET".equals(method) && parts.length == 2 && "trains".equals(parts[0])) {
                    handleGetTrainByNumber(exchange, parts[1]);
                    return;
                }
                if ("GET".equals(method) && parts.length == 3 && "trains".equals(parts[0]) && "availability".equals(parts[2])) {
                    handleGetTrainByNumber(exchange, parts[1]);
                    return;
                }
            }

            sendJson(exchange, 404, JsonUtil.errorToJson("API endpoint not found."));
        } catch (IllegalArgumentException e) {
            sendJson(exchange, 400, JsonUtil.errorToJson(e.getMessage()));
        } catch (IllegalStateException e) {
            sendJson(exchange, 409, JsonUtil.errorToJson(e.getMessage()));
        } catch (Exception e) {
            if (bookingRoute) {
                System.err.println("Booking request failed: " + e.getClass().getSimpleName());
            } else {
                e.printStackTrace();
            }
            sendJson(exchange, 500, JsonUtil.errorToJson("Internal server error."));
        }
    }

    private void handleBookingRoutes(HttpExchange exchange, String method, String path) throws IOException, SQLException {
        Long accountId = accountService.getAuthenticatedAccountId(exchange);
        String expectedAccount = exchange.getRequestHeaders().getFirst("X-RailReserve-Account");
        if (accountId == null || (expectedAccount != null && !accountId.toString().equals(expectedAccount))) {
            sendJson(exchange, 401, JsonUtil.errorToJson("Sign in to manage your bookings."));
            return;
        }
        boolean isPost = "POST".equals(method);
        if (isPost && !AccountService.isSameOrigin(exchange)) {
            sendJson(exchange, 403, JsonUtil.errorToJson("Request origin is not allowed."));
            return;
        }

        if (BOOKINGS_PATH.equals(path) && "GET".equals(method)) {
            handleGetAllBookings(exchange, accountId);
        } else if (isPost && (BOOKINGS_PATH.equals(path) || (BOOKINGS_PATH + "/claim").equals(path))) {
            if (!hasJsonContentType(exchange)) {
                sendJson(exchange, 415, JsonUtil.errorToJson("Use application/json for this request."));
            } else if (BOOKINGS_PATH.equals(path)) {
                handleCreateBooking(exchange, accountId);
            } else {
                handleClaimBooking(exchange, accountId);
            }
        } else if (path.startsWith(BOOKINGS_PATH + "/")) {
            String[] parts = path.substring(BOOKINGS_PATH.length() + 1).split("/", -1);
            if ("GET".equals(method) && parts.length == 1) {
                handleGetBookingByPnr(exchange, parts[0], accountId);
            } else if (isPost && parts.length == 2 && "cancel".equals(parts[1])) {
                handleCancelBooking(exchange, parts[0], accountId);
            } else {
                sendJson(exchange, 404, JsonUtil.errorToJson("API endpoint not found."));
            }
        } else {
            sendJson(exchange, 404, JsonUtil.errorToJson("API endpoint not found."));
        }
    }

    private void handleGetAllTrains(HttpExchange exchange) throws IOException {
        String json;
        synchronized (lock) {
            json = JsonUtil.trainsToJson(railwayService.getAllTrains(), railwayService::countWaitlistedBookings);
        }
        sendJson(exchange, 200, json);
    }

    private void handleSearchTrains(HttpExchange exchange, Map<String, String> query) throws IOException {
        String source = query.get("source");
        String destination = query.get("destination");

        if (source == null || source.trim().isEmpty() || destination == null || destination.trim().isEmpty()) {
            sendJson(exchange, 400, JsonUtil.errorToJson("Both source and destination are required."));
            return;
        }

        String json;
        synchronized (lock) {
            ArrayList<Train> matches = railwayService.searchTrains(source, destination);
            json = JsonUtil.trainsToJson(matches, railwayService::countWaitlistedBookings);
        }
        sendJson(exchange, 200, json);
    }

    private void handleGetTrainByNumber(HttpExchange exchange, String trainNumberStr) throws IOException {
        int trainNumber = parseTrainNumber(trainNumberStr);
        String json = null;
        synchronized (lock) {
            Train train = railwayService.findTrainByNumber(trainNumber);
            if (train != null) {
                json = JsonUtil.trainToJson(train, railwayService.countWaitlistedBookings(train));
            }
        }
        if (json == null) {
            sendJson(exchange, 404, JsonUtil.errorToJson("Train not found."));
            return;
        }
        sendJson(exchange, 200, json);
    }

    private void handleCalculateFare(HttpExchange exchange, Map<String, String> query) throws IOException {
        String trainStr = query.get("trainNumber");
        String countStr = query.get("passengers");

        if (trainStr == null || trainStr.trim().isEmpty()) {
            throw new IllegalArgumentException("Train number is required.");
        }
        if (countStr == null || countStr.trim().isEmpty()) {
            throw new IllegalArgumentException("Passenger count is required.");
        }

        int trainNumber = parseTrainNumber(trainStr);
        int passengerCount;
        try {
            passengerCount = Integer.parseInt(countStr.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Passenger count must be a whole number.");
        }

        double totalFare;
        double farePerSeat;
        synchronized (lock) {
            Train train = railwayService.findTrainByNumber(trainNumber);
            if (train == null) {
                sendJson(exchange, 404, JsonUtil.errorToJson("Train not found."));
                return;
            }
            farePerSeat = train.getFarePerSeat();
            totalFare = railwayService.calculateFare(trainNumber, passengerCount);
        }

        String json = "{"
                + "\"trainNumber\":" + trainNumber + ","
                + "\"farePerSeat\":" + farePerSeat + ","
                + "\"passengerCount\":" + passengerCount + ","
                + "\"totalFare\":" + totalFare
                + "}";
        sendJson(exchange, 200, json);
    }

    @SuppressWarnings("unchecked")
    private void handleCreateBooking(HttpExchange exchange, long accountId) throws IOException, SQLException {
        Map<String, Object> payload = readBookingPayload(exchange, 256 * 1024);

        int trainNumber = extractInt(payload.get("trainNumber"), "Invalid train number.");
        Object waitlistOption = payload.get("allowWaitlist");
        if (waitlistOption != null && !(waitlistOption instanceof Boolean)) {
            throw new IllegalArgumentException("allowWaitlist must be true or false.");
        }
        Object rawPassengers = payload.get("passengers");
        if (!(rawPassengers instanceof List)) {
            throw new IllegalArgumentException("At least one passenger is required.");
        }

        List<Object> passengerItems = (List<Object>) rawPassengers;
        if (!PassengerValidator.isValidPassengerCount(passengerItems.size())) {
            throw new IllegalArgumentException("At least one passenger is required.");
        }

        String json;
        synchronized (lock) {
            Train train = railwayService.findTrainByNumber(trainNumber);
            if (train == null) {
                sendJson(exchange, 404, JsonUtil.errorToJson("Train not found."));
                return;
            }
            PassengerManager pm = railwayService.getPassengerManager();
            pm.clearPassengers();

            for (int i = 0; i < passengerItems.size(); i++) {
                Object item = passengerItems.get(i);
                if (!(item instanceof Map)) {
                    throw new IllegalArgumentException("Invalid passenger entry at index " + (i + 1) + ".");
                }
                Map<String, Object> pMap = (Map<String, Object>) item;
                String name = pMap.get("name") == null ? null : String.valueOf(pMap.get("name"));
                int age = extractInt(pMap.get("age"), "Invalid age for passenger " + (i + 1) + ". Age must be a positive number.");
                String gender = pMap.get("gender") == null ? null : String.valueOf(pMap.get("gender"));
                String phoneNumber = pMap.get("phoneNumber") == null ? null : String.valueOf(pMap.get("phoneNumber"));

                try {
                    pm.addPassenger(name, age, gender, phoneNumber);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Passenger " + (i + 1) + ": " + e.getMessage());
                }
            }

            ArrayList<Passenger> validatedPassengers = pm.getPassengers();
            Booking booking = railwayService.createBooking(trainNumber, validatedPassengers,
                    Boolean.TRUE.equals(waitlistOption), accountId);
            json = bookingToJson(booking);
        }

        sendJson(exchange, 201, json);
    }

    private void handleGetBookingByPnr(HttpExchange exchange, String pnrStr, long accountId) throws IOException {
        long pnr = parsePnr(pnrStr);
        String json = null;
        synchronized (lock) {
            Booking booking = railwayService.findBookingByPnr(pnr, accountId);
            if (booking != null) {
                json = bookingToJson(booking);
            }
        }
        if (json == null) {
            sendJson(exchange, 404, JsonUtil.errorToJson(BOOKING_NOT_FOUND));
            return;
        }
        sendJson(exchange, 200, json);
    }

    private void handleCancelBooking(HttpExchange exchange, String pnrStr, long accountId) throws IOException, SQLException {
        long pnr = parsePnr(pnrStr);
        String bookingJson;
        String message;
        synchronized (lock) {
            Booking existing = railwayService.findBookingByPnr(pnr, accountId);
            if (existing == null) {
                sendJson(exchange, 404, JsonUtil.errorToJson(BOOKING_NOT_FOUND));
                return;
            }
            message = Booking.WAITLISTED.equals(existing.getBookingStatus())
                    ? "Waitlist request cancelled." : "Ticket cancelled.";
            Booking cancelledBooking = railwayService.cancelTicket(pnr, accountId);
            bookingJson = bookingToJson(cancelledBooking);
        }

        String json = "{"
                + "\"message\":\"" + message + "\","
                + "\"booking\":" + bookingJson
                + "}";
        sendJson(exchange, 200, json);
    }

    private void handleClaimBooking(HttpExchange exchange, long accountId) throws IOException, SQLException {
        Map<String, Object> payload = readBookingPayload(exchange, 4096);
        String pnr = String.valueOf(payload.get("pnrNumber")).trim();
        Object rawPhone = payload.get("phoneNumber");
        String phone = rawPhone instanceof String ? ((String) rawPhone).trim() : null;
        if (!pnr.matches("[0-9]{10}") || !PassengerValidator.isValidPhoneNumber(phone)) {
            throw new IllegalArgumentException("Enter the 10-digit PNR and passenger phone number.");
        }
        if (!claimsByAccount.tryAcquire(accountId)
                || !claimsByAddress.tryAcquire(exchange.getRemoteAddress().getAddress())) {
            exchange.getResponseHeaders().set("Retry-After", Long.toString(CLAIM_WINDOW.getSeconds()));
            sendJson(exchange, 429, JsonUtil.errorToJson("Too many claim attempts. Try again later."));
            return;
        }

        String json = null;
        synchronized (lock) {
            Booking booking = railwayService.claimBooking(Long.parseLong(pnr), phone, accountId);
            if (booking != null) {
                json = bookingToJson(booking);
            }
        }
        if (json == null) {
            sendJson(exchange, 404, JsonUtil.errorToJson(BOOKING_NOT_FOUND));
            return;
        }
        sendJson(exchange, 200, json);
    }

    private void handleGetAllBookings(HttpExchange exchange, long accountId) throws IOException {
        StringJoiner result = new StringJoiner(",", "[", "]");
        synchronized (lock) {
            for (Booking booking : railwayService.getBookingsForAccount(accountId)) {
                result.add(bookingToJson(booking));
            }
        }
        sendJson(exchange, 200, result.toString());
    }

    private String bookingToJson(Booking booking) {
        return JsonUtil.bookingToJson(booking, railwayService.getWaitlistPosition(booking),
                railwayService.countWaitlistedBookings(booking.getTrain()));
    }

    private void handleContactSubmission(HttpExchange exchange) throws IOException, SQLException {
        String body = readRequestBody(exchange.getRequestBody());
        Map<String, Object> payload = JsonUtil.parseObject(body);

        String name = payload.get("name") == null ? "" : String.valueOf(payload.get("name")).trim();
        String email = payload.get("email") == null ? "" : String.valueOf(payload.get("email")).trim();
        String subject = payload.get("subject") == null ? "" : String.valueOf(payload.get("subject")).trim();
        String message = payload.get("message") == null ? "" : String.valueOf(payload.get("message")).trim();

        if (name.isEmpty()) {
            throw new IllegalArgumentException("Please enter your full name.");
        }
        if (email.isEmpty() || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw new IllegalArgumentException("Please enter a valid email address.");
        }
        if (subject.isEmpty()) {
            throw new IllegalArgumentException("Please enter a subject for your inquiry.");
        }
        if (message.length() < 10) {
            throw new IllegalArgumentException("Message must be at least 10 characters long.");
        }

        long ticketId;
        synchronized (lock) {
            ticketId = railwayService.saveContactMessage(name, email, subject, message);
        }

        String json = "{"
                + "\"id\":" + ticketId + ","
                + "\"message\":\"Thank you! Your inquiry (#" + ticketId + ") has been saved by our support desk.\""
                + "}";
        sendJson(exchange, 201, json);
    }

    private int parseTrainNumber(String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid input! Please enter a valid train number.");
        }
    }

    private long parsePnr(String raw) {
        try {
            return Long.parseLong(raw.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid PNR! Please enter numbers only.");
        }
    }

    private int extractInt(Object value, String errorMessage) {
        if (value instanceof Number) {
            double d = ((Number) value).doubleValue();
            if (d != Math.floor(d) || d > Integer.MAX_VALUE || d < Integer.MIN_VALUE) {
                throw new IllegalArgumentException(errorMessage);
            }
            return (int) d;
        }
        if (value instanceof String) {
            try {
                return Integer.parseInt(((String) value).trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(errorMessage);
            }
        }
        throw new IllegalArgumentException(errorMessage);
    }

    private String normalizePath(String path) {
        if (path == null || path.isEmpty()) {
            return "/";
        }
        if (path.length() > 1 && path.endsWith("/")) {
            return path.substring(0, path.length() - 1);
        }
        return path;
    }

    private Map<String, String> parseQueryParams(String rawQuery) {
        Map<String, String> params = new HashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return params;
        }
        String[] pairs = rawQuery.split("&");
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            int idx = pair.indexOf('=');
            String key = idx >= 0 ? pair.substring(0, idx) : pair;
            String val = idx >= 0 ? pair.substring(idx + 1) : "";
            params.put(urlDecode(key), urlDecode(val));
        }
        return params;
    }

    private String urlDecode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            return value;
        }
    }

    private String readRequestBody(InputStream is) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int bytesRead;
        while ((bytesRead = is.read(chunk)) != -1) {
            buffer.write(chunk, 0, bytesRead);
        }
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    private boolean hasJsonContentType(HttpExchange exchange) {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        return contentType != null && "application/json".equalsIgnoreCase(contentType.split(";", 2)[0].trim());
    }

    private Map<String, Object> readBookingPayload(HttpExchange exchange, int maxBytes) throws IOException {
        byte[] bytes = exchange.getRequestBody().readNBytes(maxBytes + 1);
        if (bytes.length > maxBytes) {
            throw new IllegalArgumentException("Booking request is too large.");
        }
        return JsonUtil.parseObject(new String(bytes, StandardCharsets.UTF_8));
    }

    private void addCorsHeaders(Headers headers) {
        headers.set("Access-Control-Allow-Origin", "*");
        headers.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        headers.set("Access-Control-Allow-Headers", "Content-Type");
    }

    private void sendJson(HttpExchange exchange, int statusCode, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
