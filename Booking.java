// Booking.java
// Purpose: Represents one ticket booking (PNR, train, passengers, fare, status).

import java.util.ArrayList;

public class Booking {
//falak
    public static final String CONFIRMED = "CONFIRMED";
    public static final String WAITLISTED = "WAITLISTED";
    public static final String CANCELLED = "CANCELLED";

    private long pnrNumber;
    private Train train;
    private ArrayList<Passenger> passengers;
    private double totalFare;
    private String bookingStatus;
    private final boolean demoBooking;
    private Long ownerAccountId;

    public Booking(long pnrNumber, Train train, ArrayList<Passenger> passengers,
                   double totalFare, String bookingStatus) {
        this(pnrNumber, train, passengers, totalFare, bookingStatus, false);
    }

    public Booking(long pnrNumber, Train train, ArrayList<Passenger> passengers,
                   double totalFare, String bookingStatus, boolean demoBooking) {
        this(pnrNumber, train, passengers, totalFare, bookingStatus, demoBooking, null);
    }

    public Booking(long pnrNumber, Train train, ArrayList<Passenger> passengers,
                   double totalFare, String bookingStatus, boolean demoBooking, Long ownerAccountId) {
        this.pnrNumber = pnrNumber;
        this.train = train;
        this.passengers = passengers;
        this.totalFare = totalFare;
        this.bookingStatus = bookingStatus;
        this.demoBooking = demoBooking;
        this.ownerAccountId = ownerAccountId;
    }

    public long getPnrNumber() { return pnrNumber; }
    public Train getTrain() { return train; }
    public ArrayList<Passenger> getPassengers() { return passengers; }
    public double getTotalFare() { return totalFare; }
    public String getBookingStatus() { return bookingStatus; }
    public boolean isDemoBooking() { return demoBooking; }
    public Long getOwnerAccountId() { return ownerAccountId; }

    public void setBookingStatus(String bookingStatus) { this.bookingStatus = bookingStatus; }
    void setTotalFare(double totalFare) { this.totalFare = totalFare; }
    void setOwnerAccountId(Long ownerAccountId) { this.ownerAccountId = ownerAccountId; }
}
