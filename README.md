# Hospital Appointment prediction

Staff can manage appointments, see no-show risk, send reminders, and route urgent obstetric visits to the on-call doctor. Patients and staff each have their own profile. The app serves its dashboard and REST API from the same Spring Boot process.

## Department and account workflows

- Administrators and receptionists can add departments from **Departments** or while adding a doctor. Department editing and deactivation remain administrator-only.
- New doctors and patients receive a generated temporary password when staff create their records. The account is saved with a password hash and requires a personal password at first sign-in. Share temporary credentials privately.
- Admin analytics includes appointment status, daily volume, doctor and department workload, waitlist requests and emergency counts for the selected date range.
- The demo includes six additional major departments. Existing PostgreSQL installations can optionally run `scripts/seed-major-departments.sql` against the application schema. The script preserves existing entries and can be rerun.

Live patient records, account passwords and deployment secrets are not included in this repository.

## Run the demo

Use **Java 17–25**. Open a terminal in the folder containing the delivered JAR and start the application.

```powershell
java -jar hospital-appointment-system.jar
```

Open [http://localhost:8080](http://localhost:8080). The default demo creates an in-memory H2 database with synthetic visits, patients, and staff accounts. Stopping the app resets its data. For a demo that persists across restarts, set `DEMO_DATABASE_URL` to `jdbc:h2:file:./data/hospital;MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE`.

| Sign-in | Email | Password |
| --- | --- | --- |
| Admin | `admin@hospital.demo` | `DemoPass123!` |
| Receptionist (Riya Das) | `reception@hospital.demo` | `DemoPass123!` |
| Receptionist (Aditya) | `aditya@hospital.demo` | `DemoPass123!` |
| Doctor | `doctor@hospital.demo` | `DemoPass123!` |
| Patient | `patient1@example.test` | `DemoPass123!` |

To build from source, install Maven 3.6.3 or later and run the following commands from this project directory.

```powershell
mvn clean verify
java -jar target/hospital-appointment-system-1.0.0.jar
```

## Deploy the demo on Render

The Dockerfile runs the full Spring Boot application as a Render Web Service. The included Blueprint selects the Free plan and uses the synthetic H2 database and demo outbox.

1. Push the contents of this project directory to the root of a repository connected to your Render account.
2. In Render, select **New → Blueprint**, choose the repository, and review the **Free** Web Service named `aarogya-sadan-hospital`.
3. Deploy the Blueprint. When the service is live, open the `onrender.com` URL shown in Render. The app automatically uses that address in demo reminder links.

Visitors share the synthetic demo data while the service is running. Render's Free service sleeps when idle, and the in-memory database resets when the process restarts. For persistent records, configure the MySQL profile below with your own database.

To run the same image locally, build it from the project directory and start it on port 10000.

```powershell
docker build -t aarogya-sadan-hospital .
docker run --rm --memory=512m -p 127.0.0.1:10000:10000 -e APP_BASE_URL=http://localhost:10000 aarogya-sadan-hospital
```

- [Render Blueprint reference](https://render.com/docs/blueprint-spec)
- [Deploy for Free](https://render.com/docs/free)

## Try the workflows

1. Sign in as the receptionist and open a patient record to see visit and no-show counts.
2. Open **Appointments**, book a free future slot, and open the appointment details to see the risk explanation and audit log. Reschedule it, cancel it, or record attendance from the same area.
3. Add a patient to a doctor's waitlist, then cancel a future booking for that doctor. The freed slot is offered to the first eligible waiting patient. Staff can accept or decline the offer in **Waitlist**.
4. Open **Emergency** to check the obstetric roster and register an emergency visit. The app uses a reserved slot when one is available within the configured window and records overflow against the on-call doctor otherwise.
5. Sign in as the admin to view the trends, retrain the model, run tomorrow's reminder job, and inspect demo messages. Follow a message link to confirm or cancel the appointment, then reopen the appointment to see the result.
6. Sign in as the doctor to view Dr. Ananya Rao's schedule and risk explanations.

The hospital clock defaults to `Asia/Kolkata`. The demo schedules run relative to the date on which the database was seeded. A fresh database gives you a current set of sample slots and on-call shifts.

## Profiles and shifts

- **Patients** open **My profile** to see their contact details and appointments. The Patient demo option signs in as the first synthetic patient. The other synthetic patient accounts use their own `patientN@example.test` email and the same demo password.
- **Doctors** use **My profile** for their specialty, department and assigned shifts. **My schedule** shows their availability, on-call shifts, assigned patients and appointment times for the selected date. Other demo doctors sign in as `rohan@hospital.demo`, `mira@hospital.demo`, `neha@hospital.demo`, or `vikram@hospital.demo`.
- **Admins and receptionists** use **My profile** to see their own work shifts. Admins can use **Add staff shift** to assign a work shift to a staff account.

## Private member logins

Start the application with the `private` profile for a single local server, or use the MySQL profile below. Keep `APP_SEED_DEMO=false` and use a separate database for private accounts.

On the first launch, supply your administrator email and a unique administrator password of at least 12 characters. The application hashes the password when it creates the first admin. Set the JWT signing secret to a random value of at least 32 bytes and keep it private. The `private` profile stores records across restarts in `./data/private-hospital.mv.db`. Set `HOSPITAL_DATA_PATH` to keep the database under a different file path.

```powershell
$env:SPRING_PROFILES_ACTIVE = "private"
$env:APP_SEED_DEMO = "false"
$env:APP_BOOTSTRAP_EMAIL = Read-Host "Administrator email"
$env:APP_BOOTSTRAP_PASSWORD = Read-Host "Choose administrator password" -MaskInput
$env:APP_JWT_SECRET = Read-Host "JWT signing secret" -MaskInput
$env:APP_BASE_URL = "http://localhost:8080"
java -jar hospital-appointment-system.jar
```

Set `APP_ACCOUNT_SETUP_DELIVERY=staff-link` to issue private setup links from the dashboard. Email delivery is the default and uses the SMTP settings in **Email and Spring AI**. For an online deployment, set `APP_BASE_URL` to the site's HTTPS URL so new members can reach the activation page.

1. On **Patients**, an admin or receptionist can issue a setup invitation for the patient record.
2. On **Doctors**, an admin can issue a setup invitation for the doctor record.
3. On **Receptionists**, an admin can invite each receptionist by name and email.
4. With staff links, verify the recipient's identity and share the link privately. Each person opens their single-use setup link, chooses their own password, and signs in with their own email. They can open **My profile** or, as a doctor, **My schedule**.

A staff link expires after 30 minutes by default. `APP_ACCOUNT_STAFF_LINK_LIFETIME` accepts a duration such as `PT20M`. Generating a fresh invitation replaces the previous link. Staff verify the member's identity when handing over a link. Private mode accepts unique account emails and the password each recipient sets during activation. The browser-only Sites preview uses synthetic accounts for demonstration.

## Run with MySQL

Run the following SQL as a MySQL 8 administrator to create the database and application account.

```sql
CREATE DATABASE hospital_appointments CHARACTER SET utf8mb4;
CREATE USER 'hospital_app'@'localhost' IDENTIFIED BY 'replace-with-a-strong-db-password';
GRANT ALL PRIVILEGES ON hospital_appointments.* TO 'hospital_app'@'localhost';
```

Set the environment variables in your shell before launching the JAR. Hibernate creates the tables on first run. The first launch creates the bootstrap admin in an empty database.

```powershell
$env:SPRING_PROFILES_ACTIVE = "mysql"
$env:DB_URL = "jdbc:mysql://localhost:3306/hospital_appointments"
$env:DB_USERNAME = "hospital_app"
$env:DB_PASSWORD = "your-database-password"
$env:APP_SEED_DEMO = "false"
$env:APP_JWT_SECRET = "your-random-secret-of-at-least-32-UTF8-bytes"
$env:APP_BOOTSTRAP_EMAIL = "admin@example.org"
$env:APP_BOOTSTRAP_PASSWORD = "your-unique-admin-password"
java -jar hospital-appointment-system.jar
```

Use your own administrator credentials and a unique JWT secret. For synthetic MySQL demonstrations, set `APP_SEED_DEMO=true` before starting against an empty database. That option installs the public demo credentials. Keep that database for demonstrations.

Use the private invitation workflow to add member accounts to the MySQL deployment. Direct password setup remains available in the synthetic demo.

## Email and Spring AI

| Integration | Setup |
| --- | --- |
| Demo outbox | Default `APP_MAIL_MODE=demo`. Inspect messages from the staff dashboard. |
| SMTP | Set `APP_MAIL_MODE=smtp`, `SMTP_HOST`, `SMTP_PORT`, and `APP_MAIL_FROM`. Set `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_AUTH=true`, and `SMTP_STARTTLS=true` where your provider requires them. Set `APP_BASE_URL` to the reachable app URL so recipients can open their response links. |
| Coverage alerts | Inspect upcoming gaps in the admin roster. Set `APP_COVERAGE_RECIPIENT` to send the hourly gap check to an operator address. |
| Spring AI | Set `APP_AI_ENABLED=true`, `SPRING_AI_MODEL_CHAT=openai`, and `OPENAI_API_KEY`. Optionally set `OPENAI_MODEL`. The AI receives a compact numeric risk profile and drafts text. The rule engine or Java model supplies the risk score. The default configuration uses local templates. |

Spring Scheduler runs reminders at 9 AM for eligible visits the next day. Scheduled jobs also retrain the model, check on-call coverage, and auto-mark overdue routine visits. Response links expire and require a form submission. Email bodies contain the appointment time and generic scheduling text.

## Risk and emergency behavior

| Factor | Maximum rule points |
| --- | ---: |
| Prior no-show rate | 40 |
| Lead time | 25 |
| Reminder pending | 15 |
| Weekday | 10 |
| Age | 10 |

Scores of 0–30, 31–60, and 61–100 map to Low, Medium, and High. Feature snapshots record the state at booking or rescheduling. The Java logistic regression trains once it has at least 200 labeled routine visits and enough class diversity. It holds out the most recent 20% by appointment date and exposes precision, recall, accuracy, and coefficients. The seed data demonstrates the pipeline. Assessing performance for a specific hospital requires representative local data.

The emergency path reserves every fourth slot for each obstetric doctor by default. The on-call doctor receives an overflow appointment whenever eligible reserved capacity is unavailable. Emergency visits remain outside the reminder and risk workflows. The roster and overflow record support scheduling. For urgent symptoms such as labor or heavy bleeding, follow the emergency department or emergency services instructions shown in the app.

See the [slide-by-slide analysis](docs/deck-analysis.md) for the requirements used and the implementation decisions.

## Verification and screenshots

Automated tests cover account provisioning, profile and doctor schedule privacy, staff shifts, risk scoring, concurrent booking and rescheduling, waitlist offers, emergency reservations and overflow, auto no-show exclusions, and reminder replies. Run them with `mvn verify`.

The browser walkthrough used each of the three staff roles. MySQL 8 and SMTP were exercised with a local database and mail capture server. A mock OpenAI-compatible API verified Spring AI's request contents and template fallback.

- [Appointment dashboard](docs/screenshots/01-dashboard.png)
- [Appointment booking](docs/screenshots/02-appointment-booking.png)
- [No-show analytics](docs/screenshots/03-analytics.png)

## Technology references

- [Spring Boot 3.5](https://docs.spring.io/spring-boot/3.5/index.html)
- [Spring Security](https://docs.spring.io/spring-security/reference/)
- [Spring Data JPA](https://docs.spring.io/spring-data/jpa/reference/)
- [Spring AI](https://docs.spring.io/spring-ai/reference/)
- [MySQL 8.0](https://dev.mysql.com/doc/refman/8.0/en/)
- [Bootstrap 5.3](https://getbootstrap.com/docs/5.3/getting-started/introduction/)
- [Chart.js](https://www.chartjs.org/docs/latest/)
