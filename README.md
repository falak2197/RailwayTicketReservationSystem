# Railway Ticket Reservation System

## Build and run

Use JDK 11 or newer and Maven 3.6.3 or newer. Run these commands in PowerShell from the project root.

```powershell
mvn package
java -jar target/railway-reservation.jar
```

Open [http://localhost:8080](http://localhost:8080). To use a different port, pass it after the JAR path, for example `java -jar target/railway-reservation.jar 8081`.

Run the console app using the same JAR.

```powershell
java -cp target/railway-reservation.jar Main
```

## Database

Both interfaces use the embedded H2 JDBC database at `data/railway.mv.db` by default. To choose a different location, set `RAILWAY_DB_PATH` to the base path, for example `$env:RAILWAY_DB_PATH = 'data/custom-railway'`. H2 adds the `.mv.db` extension. Stop the running app before opening the same database from another process.

On its first successful startup, a new database imports seat counts and bookings from `data/railway_data.json` and any inquiries from `data/contact_messages.json`. The import only reads those files. Bookings, cancellations, and contact submissions are saved to H2.

Startup adds the demo reservations once per database. The separate demo system account holds those seats to provide sample availability, including sold-out services.

Search accepts a city, station name, or station code. Seats and waitlists are tracked per sample train. When a cancellation frees enough seats for the first waitlisted group, the app confirms the whole group under its existing PNR.

## Accounts and bookings

Sign in or create an account to reserve seats, join a waitlist, or manage your tickets. **My Bookings** lists the signed-in account's reservations. Accounts are stored in H2, and signing in again is required after a server restart.

For a ticket booked before accounts were introduced, open **Claim an existing ticket** in **My Bookings**. Enter its 10-digit PNR and the phone number of a passenger on the ticket. A successful claim adds the ticket to your account.
