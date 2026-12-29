# Project Rules & Agent Conventions (`cateringbox-order`)

These conventions govern all design, code, test, and Git changes in this repository. Every rule below is concrete and verifiable.

## 1. Tech Stack & Environment Rules
- **Backend:** Java 17 (`JAVA_HOME` pointing to JDK 17 when running Gradle 8.10.2 wrapper), Spring Boot 3.3.5, Spring Data JPA, MySQL 8 (`cateringbox_db`), port `8080`.
- **Frontend:** React 18 + Vite 5, port `5173`, proxying `/api` to `http://localhost:8080`.
- **System Date:** `TODAY` MUST always be read from `cateringbox.today` (`CATERINGBOX_TODAY` in `cateringbox-order/.env`, value `2026-12-16`). Never use `LocalDate.now()` in business logic, and never modify `CATERINGBOX_TODAY=2026-12-16`.
- **Verification check:** `GET /api/health` returns `{"ok":true,"today":"2026-12-16"}`.

## 2. Naming & Code Hygiene
- All new files, classes, methods, fields, DTOs, database tables, and columns MUST use meaningful English names in standard camelCase (Java/JS/JSON) or snake_case (SQL).
- Keep methods focused and cohesive; avoid duplicating quota/rounding logic across endpoints.
- **No hardcoding sample data:** Never hardcode menu item IDs, company names, prices, dates, or total `dailyLimit` (`250`). Always query current database rows (`menu_items`, `meal_orders`) dynamically so the app passes on any grading dataset.
- **Do not mutate JPA-managed `MenuItem` entities** when calculating remaining boxes (never call `menuItem.setDailyLimit(...)` inside quota checks).

## 3. Immutable Starter Files & Schema Compatibility
- **DO NOT modify** `sample-agent.diff`.
- **DO NOT modify** `cateringbox-order/database/init.sql`.
- Any new database table (e.g. `quantity_change_logs`) MUST be defined as a JPA `@Entity` so `spring.jpa.hibernate.ddl-auto=update` creates it automatically whenever the backend starts after an `init.sql` reset or grading database import.

## 4. API Contract, Validation & Error Handling
- All error responses MUST return JSON `{"error": "<clear message>"}` via `ApiException` / `GlobalExceptionHandler`.
- Status code conventions:
  - `400 Bad Request`: missing/blank required parameters, malformed JSON, non-integer numeric inputs (including floats like `10.5` for integer fields), out-of-range numbers (`< 0`, `<= oldQuantity`, `> +30`), or invalid date format/calendar date (`YYYY-MM-DD`).
  - `404 Not Found`: referenced `menuItemId` or `orderId` does not exist.
  - `409 Conflict`: business rule or state transition violation (quota exceeded, invalid status transition, date boundary/cutoff rule, max modify count reached).
- Preserve backward compatibility for existing endpoints:
  - `GET /api/menu-items` returns `{"menuItems": [...]}` ordered by `id ASC`.
  - `GET /api/orders` returns `{"orders": [...]}` ordered by `id ASC`.
  - `POST /api/orders` returns `201 Created` with `{"order": ...}` and continues rejecting `quantity < 5` with `400`.

## 5. Exact Integer Arithmetic (VND & Percentages)
- Never use floating-point arithmetic (`double`/`float`) for VND amounts, percentages, or rounding.
- Use exact `long` integer math (and `Math.toIntExact` where converting to `int`):
  - **Added-box fee:** first `10` added boxes at `100%` of `order.unitPrice`; boxes `11..N` at `90%` (`(unitPrice * 9L + 5L) / 10L` or exact `(discountedBoxes * unitPrice * 9L + 5L) / 10L`).
  - **Service fee:** `0` if `lateMinutes >= 30`; otherwise `min(150_000, ceil(5% * provisional / 1000) * 1000)` via `((5L * provisional + 99_999L) / 100_000L) * 1_000L`.
  - **VAT:** `8% * (provisional + serviceFee)` rounded to nearest `1,000` (`>= 500` rounds up) via `((8L * taxable + 50_000L) / 100_000L) * 1_000L`.
  - **Report fill rate (%):** `(deliveredQuantity * 200L + totalDailyLimit) / (2L * totalDailyLimit)` (`0` if `totalDailyLimit == 0`).

## 6. Verification & Git Security Rules
- Every incremental step MUST be verified by automated tests (`./gradlew test`), `curl` calls against MySQL-backed API, and/or UI checks (`npm run build` and browser console check).
- Never commit `.env`, `backend/build/`, `backend/.gradle/`, `frontend/node_modules/`, `frontend/dist/`, or `.DS_Store`.
- Verify `git status` is clean before every commit and push incremental commits matching project milestones.
