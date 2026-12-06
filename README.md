# CampSkil — Campus Placement Portal

Full-stack Spring Boot 3.2.5 (Java 17) application for managing on-campus placement drives, student academic credentials & PDFs, ATS CV generation, interview preparation (`PrepGuide AI`), TPO operations, and Admin/Super Admin workflows.

## Local Development (VS Code)
1. Copy `src/main/resources/application.properties.example` to `src/main/resources/application.properties` (gitignored).
2. Configure Gmail SMTP credentials (`spring.mail.username`, `spring.mail.password`, `spring.mail.from`) and optional `campskil.ai.api-key` for Gemini PrepGuide AI.
3. Open `CampSkilApplication.java` and launch with **Run CampSkil** (or `mvn spring-boot:run`).
4. Open `http://localhost:8080/`.

Local dev runs against H2 in-memory storage by default and seeds demo accounts when `campskil.seed-demo=true`.

## Production Deployment (Render / Railway / Docker)
1. Push your repository to GitHub (never commit `application.properties`).
2. Deploy using the included `Dockerfile` (`render.yaml` is pre-configured for Render).
3. Configure environment variables on your host:
   - `SPRING_PROFILES_ACTIVE=prod` (disables demo data seeding and H2 web console)
   - `DB_URL`, `DB_DRIVER`, `HIBERNATE_DIALECT`, `DB_USERNAME`, `DB_PASSWORD` (MySQL 8+ or persistent volume H2)
   - `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_FROM` (Gmail App Password for OTP emails)
   - `OWNER_PASSWORD` (hashed with BCrypt at startup for the primary owner account)
   - `GEMINI_API_KEY` (optional, enables live Gemini replies in `prep-guide.html`)

## Portals & Key Endpoints
- `/` (`index.html`) — Landing page
- `/login.html` — Sign-in, Student/TPO registration, Google Sign-In, Email OTP
- `/dashboard.html`, `/campus-drives.html`, `/credentials.html`, `/cv-builder.html`, `/prep-guide.html` — Student portal
- `/tpo-dashboard.html` — Training & Placement Officer portal
- `/admin-dashboard.html` — Admin & Super Admin portal
- `/api/health` — Service health check
