// Train.java
// Purpose: Represents a single train and its details (data holder class).

import java.time.LocalTime;
import java.time.temporal.ChronoUnit;

public class Train {

    private int trainNumber;
    private String trainName;
    private String source;
    private String destination;
    private final String sourceStation;
    private final String sourceStationCode;
    private final String destinationStation;
    private final String destinationStationCode;
    private int totalSeats;
    private int availableSeats;
    private double farePerSeat;
    private final LocalTime departureTime;
    private final LocalTime arrivalTime;

    public Train(int trainNumber, String trainName, String source, String destination,
                 int totalSeats, int availableSeats, double farePerSeat) {
        this(trainNumber, trainName, source, destination, totalSeats, availableSeats, farePerSeat, null, null);
    }

    public Train(int trainNumber, String trainName, String source, String destination,
                 int totalSeats, int availableSeats, double farePerSeat,
                 LocalTime departureTime, LocalTime arrivalTime) {
        this(trainNumber, trainName, source, destination, totalSeats, availableSeats, farePerSeat,
                departureTime, arrivalTime, null, null, null, null);
    }

    public Train(int trainNumber, String trainName, String source, String destination,
                 int totalSeats, int availableSeats, double farePerSeat,
                 LocalTime departureTime, LocalTime arrivalTime, String sourceStation, String sourceStationCode,
                 String destinationStation, String destinationStationCode) {
        this.trainNumber = trainNumber;
        this.trainName = trainName;
        this.source = source;
        this.destination = destination;
        this.sourceStation = sourceStation;
        this.sourceStationCode = sourceStationCode;
        this.destinationStation = destinationStation;
        this.destinationStationCode = destinationStationCode;
        this.totalSeats = totalSeats;
        this.availableSeats = availableSeats;
        this.farePerSeat = farePerSeat;
        this.departureTime = departureTime;
        this.arrivalTime = arrivalTime;
    }

    public int getTrainNumber() { return trainNumber; }
    public void setTrainNumber(int trainNumber) { this.trainNumber = trainNumber; }

    public String getTrainName() { return trainName; }
    public void setTrainName(String trainName) { this.trainName = trainName; }

    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }

    public String getDestination() { return destination; }
    public void setDestination(String destination) { this.destination = destination; }

    public String getSourceStation() { return sourceStation == null ? source : sourceStation; }
    public String getSourceStationCode() { return sourceStationCode; }
    public String getDestinationStation() { return destinationStation == null ? destination : destinationStation; }
    public String getDestinationStationCode() { return destinationStationCode; }

    public int getTotalSeats() { return totalSeats; }
    public void setTotalSeats(int totalSeats) { this.totalSeats = totalSeats; }

    public int getAvailableSeats() { return availableSeats; }
    public void setAvailableSeats(int availableSeats) { this.availableSeats = availableSeats; }

    public double getFarePerSeat() { return farePerSeat; }
    public void setFarePerSeat(double farePerSeat) { this.farePerSeat = farePerSeat; }

    public LocalTime getDepartureTime() { return departureTime; }

    public LocalTime getArrivalTime() { return arrivalTime; }

    public Integer getDurationMinutes() {
        if (departureTime == null || arrivalTime == null) {
            return null;
        }
        LocalTime departureMinute = departureTime.truncatedTo(ChronoUnit.MINUTES);
        LocalTime arrivalMinute = arrivalTime.truncatedTo(ChronoUnit.MINUTES);
        int minutesBetween = (int) ChronoUnit.MINUTES.between(departureMinute, arrivalMinute);
        return Math.floorMod(minutesBetween, 24 * 60);
    }

    /**
     * Books the requested number of seats if available.
     * Reduces availableSeats on success.
     *
     * @param seats number of seats to book (must be > 0)
     * @return true if booking succeeded, false otherwise
     */
    public boolean bookSeats(int seats) {
        if (seats <= 0) {
            return false;
        }
        if (seats <= availableSeats) {
            availableSeats -= seats;
            return true;
        }
        return false;
    }

    /**
     * Cancels the requested number of seats and restores them.
     * Increases availableSeats without exceeding totalSeats.
     *
     * @param seats number of seats to cancel (must be > 0)
     * @return true if cancellation succeeded, false otherwise
     */
    public boolean cancelSeats(int seats) {
        if (seats <= 0) {
            return false;
        }
        if (availableSeats + seats <= totalSeats) {
            availableSeats += seats;
            return true;
        }
        return false;
    }
}
