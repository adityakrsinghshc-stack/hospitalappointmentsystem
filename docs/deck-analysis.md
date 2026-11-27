# Slide-by-slide analysis

The implementation uses all 13 slides of *Hospital_Appointment_System_Concise_Updated.pptx* as its requirements source. The review covers the speaker notes and both embedded charts.

| Slide | What the slide establishes | Application coverage |
| --- | --- | --- |
| 1. Smart Hospital Appointment System | Combine booking with routine-visit no-show prediction, obstetric emergency scheduling, and Spring AI explanations. | One role-aware web dashboard and a Spring Boot REST backend. |
| 2. The problem we solve | Avoid empty slots and help staff focus follow-up on visits at risk. Compare predictions with outcomes. | Slot inventory, waitlist offers, risk bands, attendance, and predicted versus actual analytics. |
| 3. Tech stack and user roles | Spring Boot 3, Maven, Spring Security, JWT, JPA/Hibernate, MySQL, Spring Scheduler, Bootstrap, and Chart.js. Admin, receptionist, and doctor have distinct roles. | The specified stack, with H2 as a zero-setup demo option. Doctor access is scoped to the linked doctor's records. |
| 4. System architecture | REST controllers behind JWT, service layer for bookings and prediction, MySQL storage, SMTP email, and Spring AI. | JPA entities and transactions, application services, scheduled jobs, JavaMail, Thymeleaf templates, and an optional Spring AI model. |
| 5. Core features | Maintain records and availability, prevent collisions, reschedule and cancel, offer released slots, mark attendance, and record an audit trail. | Patient, doctor, and department management. Slot locking and a database uniqueness constraint protect active bookings. Appointment filters and pagination expose the resulting state. |
| 6. Rule-based risk engine | Factor caps of 40, 25, 15, 10, and 10. Buckets at 30 and 60. Scores are configurable and explainable. | Configurable point caps, bounded scores, and factor explanations. The deck gives caps. Lead time, weekday, and age transformations use documented heuristics in the code. |
| 7. ML prediction and Spring AI | Snapshot features, train pure-Java logistic regression on an 80/20 split, expose precision and recall, and use rules below the sample threshold. The LLM only writes text. | Booking-time snapshots, a 200-label minimum, a chronological held-out set, model metrics and weights, and explanations based on non-identifying inputs. Synthetic observations make the pipeline available in demo mode. |
| 8. Emergency care for pregnant women | Maintain an obstetric on-call roster, reserve one in four slots, check coverage hourly, and route overflow to the on-call doctor. | Roster management and gap checks, protected emergency capacity, and overflow records. A gap with no assigned doctor is surfaced to staff. |
| 9. Reminders and end-to-end workflow | Tomorrow's appointments are processed at 9 AM. Email has HTML and text, secure links, and no medical details. Replies update risk or release capacity. | JavaMail and Thymeleaf, expiring single-use response links, risk recalculation, waitlist handoff, and a local demo outbox. |
| 10. Analytics dashboard and roadmap | Today by risk, no-show rates by doctor, department, and weekday, trends, predictions versus outcomes, and model metrics. The presentation's chart is illustrative. | Real queries against the selected database drive the dashboard. The demo data is synthetic. Integration tests are included. The roadmap lists SMS, report exports, patient self-service, Docker Compose, and Swagger. |
| 11. Database design | Patients, appointments, doctors, departments, slots, shifts, users, and audit logs. | Each concept has a corresponding entity. Waitlist entries and reminder link hashes have their own records. |
| 12. Implementation, requirements and testing | Show login, booking, risk/analytics, and test the positive and denied login paths, slot conflict, cancellation, scoring, and reminder delivery. | See the source test suite and the running app screenshots in `docs/screenshots`. |
| 13. Conclusion, references and team | Summarizes the project and asks presenters to supply team names and exact references. | Technical references and run instructions are in the README. |

## Database mapping

| Concept | Table | Key links |
| --- | --- | --- |
| Staff user | `staff_users` | Doctor accounts carry a doctor record ID. |
| Patient | `patients` | One patient can have many visits and waitlist items. |
| Doctor | `doctors` | Each doctor belongs to a department. |
| Department | `departments` | Groups doctors and analytics. |
| Availability slot | `appointment_slots` | A doctor owns a time interval and reservation flag. |
| Appointment | `appointments` | Links a patient and doctor. An overflow visit has no slot. |
| On-call shift | `on_call_shifts` | Applies a doctor assignment to a time interval. |
| Waitlist | `waitlist_entries` | Links a patient, doctor, and offered slot when applicable. |
| Audit event | `audit_log` | Records the actor and appointment action. |
| Reminder response | `reminder_links` | Stores a hashed token linked to the appointment and an expiry. |
