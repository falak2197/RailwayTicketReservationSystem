// RailwayService.java
// Purpose: Connects all the managers together. Main.java talks only to this class.

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Scanner;

public class RailwayService implements AutoCloseable {

    private final TrainManager trainManager;
    private final BookingManager bookingManager;
    private final PassengerManager passengerManager;
    private final JdbcDataStore dataStore;

    public RailwayService() throws IOException, SQLException {
        this(JdbcDataStore.resolveDatabasePath());
    }

    RailwayService(Path databasePath) throws IOException, SQLException {
        trainManager = new TrainManager();
        bookingManager = new BookingManager();
        passengerManager = new PassengerManager(new Scanner(""));
        dataStore = JdbcDataStore.open(databasePath, this);
    }

    // 1. View All Trains
    public void displayAllTrains() {
        trainManager.displayAllTrains();
    }

    // 2. Search Trains by Source and Destination
    public void searchTrains(Scanner scanner) {
        System.out.print("Enter Source: ");
        String source = scanner.nextLine();
        System.out.print("Enter Destination: ");
        String destination = scanner.nextLine();

        ArrayList<Train> matchingTrains = trainManager.searchTrains(source, destination);

        if (matchingTrains.isEmpty()) {
            System.out.println("No trains found for route: " + source + " -> " + destination);
        } else {
            System.out.println("\nMatching Trains:");
            for (Train train : matchingTrains) {
                System.out.println(train.getTrainNumber() + " | " + train.getTrainName()
                        + " | " + train.getSourceStation() + " -> " + train.getDestinationStation()
                        + " | Seats: " + train.getAvailableSeats() + "/" + train.getTotalSeats()
                        + " | Fare: " + train.getFarePerSeat());
            }
        }
    }

    public void searchTrains() {
        searchTrains(new Scanner(System.in));
    }

    // Reusable helper method to safely read and validate a train number
    private Integer readTrainNumber(Scanner scanner) {
        System.out.print("Enter Train Number: ");
        String input = scanner.nextLine().trim();
        try {
            return Integer.parseInt(input);
        } catch (NumberFormatException e) {
            System.out.println("Invalid input! Please enter a valid train number.");
            return null;
        }
    }

    // Reads a PNR number safely. Returns null if the input is not a number.
    private Long readPnr(Scanner scanner, String prompt) {
        System.out.print(prompt);
        String input = scanner.nextLine().trim();
        try {
            return Long.parseLong(input);
        } catch (NumberFormatException e) {
            System.out.println("Invalid PNR! Please enter numbers only.");
            return null;
        }
    }

    // Reusable helper method to display complete details of a train
    public void displayTrainDetails(Train train) {
        System.out.println("Train Number   : " + train.getTrainNumber());
        System.out.println("Train Name     : " + train.getTrainName());
        System.out.println("Source         : " + train.getSourceStation());
        System.out.println("Destination    : " + train.getDestinationStation());
        System.out.println("Total Seats    : " + train.getTotalSeats());
        System.out.println("Available Seats: " + train.getAvailableSeats());
        System.out.println("Fare Per Seat  : " + train.getFarePerSeat());
    }

    // Find Train by Train Number (not in the 7-option menu, kept for later use)
    public void findTrainByNumber(Scanner scanner) {
        Integer trainNumber = readTrainNumber(scanner);
        if (trainNumber == null) {
            return;
        }

        Train train = trainManager.findTrainByNumber(trainNumber);
        if (train != null) {
            System.out.println("\nTrain Found:");
            displayTrainDetails(train);
        } else {
            System.out.println("Train not found.");
        }
    }

    public void findTrainByNumber() {
        findTrainByNumber(new Scanner(System.in));
    }

    // Check Seat Availability (not in the 7-option menu, kept for later use)
    public void checkSeatAvailability(Scanner scanner) {
        Integer trainNumber = readTrainNumber(scanner);
        if (trainNumber == null) {
            return;
        }

        Train train = trainManager.findTrainByNumber(trainNumber);
        if (train != null) {
            System.out.println("\nSeat Availability for " + train.getTrainName() + " (" + train.getTrainNumber() + "):");
            System.out.println("Total Seats    : " + train.getTotalSeats());
            System.out.println("Available Seats: " + train.getAvailableSeats());
        } else {
            System.out.println("Train not found.");
        }
    }

    public void checkSeatAvailability() {
        checkSeatAvailability(new Scanner(System.in));
    }

    // View Train Details (not in the 7-option menu, kept for later use)
    public void viewTrainDetails(Scanner scanner) {
        Integer trainNumber = readTrainNumber(scanner);
        if (trainNumber == null) {
            return;
        }

        Train train = trainManager.findTrainByNumber(trainNumber);
        if (train != null) {
            System.out.println("\n--- Train Details ---");
            displayTrainDetails(train);
        } else {
            System.out.println("Train not found.");
        }
    }

    public void viewTrainDetails() {
        viewTrainDetails(new Scanner(System.in));
    }

    // ------------------------------------------------------------
    // 3. Book Ticket
    // ------------------------------------------------------------
    public void bookTicket(Scanner scanner) {
        trainManager.displayAllTrains();

        Integer trainNumber = readTrainNumber(scanner);
        if (trainNumber == null) {
            return;
        }

        Train train = trainManager.findTrainByNumber(trainNumber);
        if (train == null) {
            System.out.println("Train not found.");
            return;
        }

        if (train.getAvailableSeats() == 0) {
            System.out.println("Sorry, this train is full.");
            return;
        }

        // Passenger module asks for the count and all details itself
        passengerManager.collectPassengers(scanner);
        ArrayList<Passenger> passengers = passengerManager.getPassengers();

        try {
            Booking booking = createBooking(trainNumber, passengers);

            System.out.println("\nBOOKING CONFIRMED!\n");
            bookingManager.displayBookingDetails(booking);
        } catch (IllegalArgumentException e) {
            System.out.println("Booking failed: " + e.getMessage());
        } catch (SQLException e) {
            System.err.println("Booking failed: could not save the booking to the database.");
        }
    }

    // ------------------------------------------------------------
    // 4. Cancel Ticket
    // ------------------------------------------------------------
    public void cancelTicket(Scanner scanner) {
        Long pnr = readPnr(scanner, "Enter PNR Number: ");
        if (pnr == null) {
            return;
        }

        Booking booking = bookingManager.findBooking(pnr);

        if (booking == null) {
            System.out.println("Booking not found!");
            return;
        }

        if (Booking.CANCELLED.equals(booking.getBookingStatus())) {
            System.out.println("This ticket is already cancelled.");
            return;
        }

        System.out.println("\nBooking Found!\n");
        for (Passenger p : booking.getPassengers()) {
            System.out.println("Passenger: " + p.getName());
        }
        System.out.println("Train: " + booking.getTrain().getTrainName());

        System.out.print("\nConfirm Cancellation? Y/N: ");
        String answer = scanner.nextLine().trim();

        if (answer.equalsIgnoreCase("Y")) {
            try {
                cancelTicket(pnr.longValue());
                System.out.println("\nTicket Cancelled Successfully!");
            } catch (IllegalStateException e) {
                System.out.println("Cancellation failed: " + e.getMessage());
            } catch (SQLException e) {
                System.err.println("Cancellation failed: could not save the cancellation to the database.");
            }
        } else if (answer.equalsIgnoreCase("N")) {
            System.out.println("Cancellation aborted.");
        } else {
            System.out.println("Invalid answer. Cancellation aborted.");
        }
    }

    // ------------------------------------------------------------
    // 5. Check PNR Status
    // ------------------------------------------------------------
    public void checkPnrStatus(Scanner scanner) {
        Long pnr = readPnr(scanner, "Enter PNR: ");
        if (pnr == null) {
            return;
        }

        Booking booking = bookingManager.findBooking(pnr);

        if (booking == null) {
            System.out.println("Booking not found!");
        } else {
            System.out.println("\nPNR Status: " + booking.getBookingStatus());
            Integer position = getWaitlistPosition(booking);
            if (position != null) {
                System.out.println("Waitlist position: " + position);
            }
        }
    }

    // ------------------------------------------------------------
    // 6. View All Bookings
    // ------------------------------------------------------------
    public void viewAllBookings() {
        bookingManager.displayAllBookings();
    }

    // ------------------------------------------------------------
    // Shared reservation operations
    // ------------------------------------------------------------

    public ArrayList<Train> getAllTrains() {
        return trainManager.getTrains();
    }

    public ArrayList<Train> searchTrains(String source, String destination) {
        return trainManager.searchTrains(source, destination);
    }

    public Train findTrainByNumber(int trainNumber) {
        return trainManager.findTrainByNumber(trainNumber);
    }

    public double calculateFare(int trainNumber, int passengerCount) {
        Train train = trainManager.findTrainByNumber(trainNumber);
        if (train == null) {
            throw new IllegalArgumentException("Train not found.");
        }
        return bookingManager.calculateTotalFare(train, passengerCount);
    }

    public PassengerManager getPassengerManager() {
        return passengerManager;
    }

    public Booking createBooking(int trainNumber, ArrayList<Passenger> passengers) throws SQLException {
        return createBooking(trainNumber, passengers, false);
    }

    public Booking createBooking(int trainNumber, ArrayList<Passenger> passengers, boolean allowWaitlist)
            throws SQLException {
        return createBooking(trainNumber, passengers, allowWaitlist, null);
    }

    synchronized Booking createBooking(int trainNumber, ArrayList<Passenger> passengers, boolean allowWaitlist,
                                       Long ownerAccountId) throws SQLException {
        Train train = trainManager.findTrainByNumber(trainNumber);
        if (train == null) {
            throw new IllegalArgumentException("Train not found.");
        }
        if (passengers == null || passengers.isEmpty()) {
            throw new IllegalArgumentException("At least one passenger is required.");
        }
        int previousSeats = train.getAvailableSeats();
        if (passengers.size() > train.getTotalSeats()) {
            throw new IllegalArgumentException("The passenger group exceeds this train's seat capacity.");
        }

        boolean hasQueue = countWaitlistedBookings(train) > 0;
        boolean waitlisted = hasQueue || passengers.size() > previousSeats;
        if (waitlisted && !allowWaitlist) {
            if (hasQueue) {
                throw new IllegalArgumentException("This train has a waitlist. Join the waitlist to request seats.");
            }
            if (previousSeats == 0) {
                throw new IllegalArgumentException("Sorry, this train is full.");
            }
            throw new IllegalArgumentException("Not enough seats! Only " + previousSeats + " seat(s) available.");
        }

        Booking booking = waitlisted ? bookingManager.createWaitlistedBooking(train, passengers)
                : bookingManager.createBooking(train, passengers);
        try {
            booking.setOwnerAccountId(ownerAccountId);
            dataStore.saveBooking(booking, previousSeats);
        } catch (SQLException | RuntimeException e) {
            bookingManager.getBookings().remove(booking);
            train.setAvailableSeats(previousSeats);
            throw e;
        }
        return booking;
    }

    public Booking findBookingByPnr(long pnr) {
        return bookingManager.findBooking(pnr);
    }

    synchronized Booking findBookingByPnr(long pnr, long accountId) {
        Booking booking = findBookingByPnr(pnr);
        return booking != null && isOwnedBy(booking, accountId) ? booking : null;
    }

    synchronized Booking claimBooking(long pnr, String phoneNumber, long accountId) throws SQLException {
        Booking booking = findBookingByPnr(pnr);
        if (booking == null || booking.isDemoBooking() || booking.getOwnerAccountId() != null
                || !dataStore.claimUnownedBooking(pnr, phoneNumber, accountId)) {
            return null;
        }
        booking.setOwnerAccountId(accountId);
        return booking;
    }

    synchronized ArrayList<Booking> getBookingsForAccount(long accountId) {
        ArrayList<Booking> ownedBookings = new ArrayList<>();
        for (Booking booking : getAllBookings()) {
            if (isOwnedBy(booking, accountId)) {
                ownedBookings.add(booking);
            }
        }
        return ownedBookings;
    }

    private boolean isOwnedBy(Booking booking, long accountId) {
        return !booking.isDemoBooking() && Long.valueOf(accountId).equals(booking.getOwnerAccountId());
    }

    int countWaitlistedBookings(Train train) {
        int count = 0;
        for (Booking booking : bookingManager.getBookings()) {
            if (isWaitingFor(booking, train)) {
                count++;
            }
        }
        return count;
    }

    Integer getWaitlistPosition(Booking booking) {
        if (!Booking.WAITLISTED.equals(booking.getBookingStatus())) {
            return null;
        }
        int position = 0;
        for (Booking queued : bookingManager.getBookings()) {
            if (isWaitingFor(queued, booking.getTrain())) {
                position++;
                if (queued == booking) {
                    return position;
                }
            }
        }
        return null;
    }

    private boolean isWaitingFor(Booking booking, Train train) {
        return Booking.WAITLISTED.equals(booking.getBookingStatus()) && booking.getTrain() == train;
    }

    public synchronized Booking cancelTicket(long pnr) throws SQLException {
        Booking booking = bookingManager.findBooking(pnr);
        if (booking == null) {
            throw new IllegalArgumentException("Booking not found!");
        }
        return cancelBooking(booking);
    }

    synchronized Booking cancelTicket(long pnr, long accountId) throws SQLException {
        Booking booking = findBookingByPnr(pnr, accountId);
        return booking == null ? null : cancelBooking(booking);
    }

    private Booking cancelBooking(Booking booking) throws SQLException {
        if (Booking.CANCELLED.equalsIgnoreCase(booking.getBookingStatus())) {
            throw new IllegalStateException("This ticket is already cancelled.");
        }
        Train train = booking.getTrain();
        int previousSeats = train.getAvailableSeats();
        String previousStatus = booking.getBookingStatus();
        if (Booking.CONFIRMED.equals(previousStatus) && !train.cancelSeats(booking.getPassengers().size())) {
            throw new IllegalStateException("Unable to restore seats for this booking.");
        }
        booking.setBookingStatus(Booking.CANCELLED);
        ArrayList<Booking> promoted = new ArrayList<>();
        try {
            promoteWaitlist(train, promoted);
            dataStore.saveCancellation(booking, previousStatus, previousSeats, promoted);
        } catch (SQLException | RuntimeException e) {
            booking.setBookingStatus(previousStatus);
            train.setAvailableSeats(previousSeats);
            for (Booking promotion : promoted) {
                promotion.setBookingStatus(Booking.WAITLISTED);
                promotion.setTotalFare(0);
            }
            throw e;
        }
        return booking;
    }

    private void promoteWaitlist(Train train, ArrayList<Booking> promoted) {
        for (Booking booking : bookingManager.getBookings()) {
            if (!isWaitingFor(booking, train)) {
                continue;
            }
            int seats = booking.getPassengers().size();
            if (!train.bookSeats(seats)) {
                // Keep the remaining seats for the first party until the whole group can travel.
                break;
            }
            promoted.add(booking);
            booking.setTotalFare(bookingManager.calculateTotalFare(train, seats));
            booking.setBookingStatus(Booking.CONFIRMED);
        }
    }

    long saveContactMessage(String name, String email, String subject, String message) throws SQLException {
        return dataStore.saveContactMessage(name, email, subject, message);
    }

    public ArrayList<Booking> getAllBookings() {
        return bookingManager.getBookings();
    }

    @Override
    public void close() throws SQLException {
        dataStore.close();
    }
}
