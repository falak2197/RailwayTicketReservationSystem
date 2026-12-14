// TrainManager.java
// Purpose: Stores and manages the list of trains (in an ArrayList).

import java.time.LocalTime;
import java.util.ArrayList;

public class TrainManager {

    private ArrayList<Train> trains = new ArrayList<>();

    // Timetable and fares for the demo catalog.
    public TrainManager() {
        trains.add(new Train(12001, "Shatabdi Express", "Delhi", "Chandigarh", 100, 100, 750.0,
                LocalTime.of(6, 45), LocalTime.of(10, 5), "New Delhi", "NDLS", "Chandigarh", "CDG"));
        trains.add(new Train(12002, "Rajdhani Express", "Delhi", "Mumbai", 200, 200, 2200.0,
                LocalTime.of(16, 55), LocalTime.of(8, 35), "New Delhi", "NDLS", "Mumbai Central", "MMCT"));
        trains.add(new Train(12003, "Duronto Express", "Mumbai", "Kolkata", 150, 150, 1800.0,
                LocalTime.of(19, 10), LocalTime.of(18, 35),
                "Chhatrapati Shivaji Maharaj Terminus", "CSMT", "Howrah Junction", "HWH"));
        trains.add(new Train(12004, "Himalayan Express", "Delhi", "Chandigarh", 160, 160, 560.0,
                LocalTime.of(8, 20), LocalTime.of(12, 10), "Delhi Junction", "DLI", "Chandigarh", "CDG"));
        trains.add(new Train(12005, "Capital Intercity", "Delhi", "Chandigarh", 180, 180, 420.0,
                LocalTime.of(11, 15), LocalTime.of(15, 35), "Anand Vihar Terminal", "ANVT", "Chandigarh", "CDG"));
        trains.add(new Train(12006, "Tricity Express", "Delhi", "Chandigarh", 140, 140, 640.0,
                LocalTime.of(15, 0), LocalTime.of(18, 25), "Hazrat Nizamuddin", "NZM", "Chandigarh", "CDG"));
        trains.add(new Train(12007, "North Star Express", "Delhi", "Chandigarh", 120, 120, 890.0,
                LocalTime.of(18, 40), LocalTime.of(21, 45), "New Delhi", "NDLS", "Chandigarh", "CDG"));
        trains.add(new Train(12008, "Chandigarh Shatabdi", "Chandigarh", "Delhi", 100, 100, 760.0,
                LocalTime.of(7, 10), LocalTime.of(10, 30), "Chandigarh", "CDG", "New Delhi", "NDLS"));
        trains.add(new Train(12009, "Tricity Intercity", "Chandigarh", "Delhi", 170, 170, 460.0,
                LocalTime.of(13, 25), LocalTime.of(17, 35), "Chandigarh", "CDG", "Delhi Junction", "DLI"));
        trains.add(new Train(12010, "Capital Evening Express", "Chandigarh", "Delhi", 150, 150, 670.0,
                LocalTime.of(18, 5), LocalTime.of(21, 35), "Chandigarh", "CDG", "Hazrat Nizamuddin", "NZM"));
        trains.add(new Train(12011, "Western Link Express", "Delhi", "Mumbai", 200, 200, 1450.0,
                LocalTime.of(9, 5), LocalTime.of(0, 50), "Hazrat Nizamuddin", "NZM", "Bandra Terminus", "BDTS"));
        trains.add(new Train(12012, "Eastbound Mail", "Mumbai", "Kolkata", 180, 180, 1320.0,
                LocalTime.of(8, 10), LocalTime.of(7, 50), "Lokmanya Tilak Terminus", "LTT", "Sealdah", "SDAH"));
    }

    // Prints all trains in the list
    public void displayAllTrains() {
        if (trains.isEmpty()) {
            System.out.println("No trains available.");
            return;
        }
        for (Train train : trains) {
            System.out.println(train.getTrainNumber() + " | " + train.getTrainName()
                    + " | " + train.getSourceStation() + " -> " + train.getDestinationStation()
                    + " | Seats: " + train.getAvailableSeats() + "/" + train.getTotalSeats()
                    + " | Fare: " + train.getFarePerSeat());
        }
    }

    // Searches by city, station name or station code in each direction.
    public ArrayList<Train> searchTrains(String source, String destination) {
        ArrayList<Train> matchingTrains = new ArrayList<>();

        // Handle null and blank inputs safely
        if (source == null || destination == null) {
            return matchingTrains;
        }

        String trimmedSource = source.trim();
        String trimmedDestination = destination.trim();

        if (trimmedSource.isEmpty() || trimmedDestination.isEmpty()) {
            return matchingTrains;
        }

        for (Train train : trains) {
            if (matchesStation(trimmedSource, train.getSource(), train.getSourceStation(), train.getSourceStationCode())
                    && matchesStation(trimmedDestination, train.getDestination(), train.getDestinationStation(),
                            train.getDestinationStationCode())) {
                matchingTrains.add(train);
            }
        }
        return matchingTrains;
    }

    private boolean matchesStation(String query, String city, String station, String code) {
        return (city != null && query.equalsIgnoreCase(city.trim()))
                || query.equalsIgnoreCase(station)
                || query.equalsIgnoreCase(code)
                || (code != null && !code.isBlank() && query.equalsIgnoreCase(station + " (" + code + ")"));
    }

    // Finds and returns a train by its train number; returns null if not found
    public Train findTrainByNumber(int trainNumber) {
        for (Train train : trains) {
            if (train.getTrainNumber() == trainNumber) {
                return train;
            }
        }
        return null;
    }

    // Adds a new train to the list after validating all fields and checking for duplicates
    public boolean addTrain(Train train) {
        // Reject null train object
        if (train == null) {
            return false;
        }

        // Validate train number (must be positive)
        if (train.getTrainNumber() <= 0) {
            return false;
        }

        // Prevent duplicate train numbers
        if (findTrainByNumber(train.getTrainNumber()) != null) {
            return false;
        }

        // Validate train name (cannot be null or blank)
        if (train.getTrainName() == null || train.getTrainName().trim().isEmpty()) {
            return false;
        }

        // Validate source (cannot be null or blank)
        if (train.getSource() == null || train.getSource().trim().isEmpty()) {
            return false;
        }

        // Validate destination (cannot be null or blank)
        if (train.getDestination() == null || train.getDestination().trim().isEmpty()) {
            return false;
        }

        // Validate total seats (must be greater than 0)
        if (train.getTotalSeats() <= 0) {
            return false;
        }

        // Validate available seats (must be non-negative and not exceed total seats)
        if (train.getAvailableSeats() < 0 || train.getAvailableSeats() > train.getTotalSeats()) {
            return false;
        }

        // Validate fare per seat (must be greater than 0)
        if (train.getFarePerSeat() <= 0) {
            return false;
        }

        // All validations passed; add train to the list
        trains.add(train);
        return true;
    }

    // Returns the underlying train list for compatibility with other modules
    public ArrayList<Train> getTrains() {
        return trains;
    }
}
