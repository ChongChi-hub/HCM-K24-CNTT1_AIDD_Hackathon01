# Implementation Plan (`PLAN.md`)

**Goal:** Fix quota validation on order creation, implement Sections 4.1–4.3 across MySQL, Spring Boot 3, and React + Vite, verify all edge cases against real runs, critique `sample-agent.diff`, and submit clean Git history + `submission.md`.

**References:**
- Rules: [docs/PROJECT_RULES.md](./PROJECT_RULES.md)
- Spec: [docs/SPEC.md](./SPEC.md)

---

## Step 0: Baseline Environment & Git Commit #1 (Completed)
- Git initialized at repository root (`starter-kit 2/`), remote added, untouched starter-kit committed as Commit #1 and pushed to `main`.
- `.env` configured with local MySQL credentials (`CATERINGBOX_TODAY=2026-12-16` unchanged), `database/init.sql` imported, JDK 17 compilation + `npm run build` + `GET /api/health` verified.

---

## Step 1: Preparation Documents (`PROJECT_RULES.md`, `SPEC.md`, `PLAN.md`)
- **Deliverables:** `docs/PROJECT_RULES.md`, `docs/SPEC.md`, `docs/PLAN.md`.
- **Verification:** Confirm `SPEC.md` covers Out-of-Scope, all Section 4.1–4.3 edge cases, and all 4 required parts of the Section 4.3 self-decided cutoff rule; commit & push (Commit #2).

---

## Step 2: Section 4.1 — Quota Check, Date+Status Filter & Confirm Order
### Backend
- **Files:**
  - Create: `backend/src/main/java/com/cateringbox/util/StrictIntegerDeserializer.java` (or request field validation helper) to reject fractional JSON numbers (e.g. `10.5`) with `400`.
  - Modify: `backend/src/main/java/com/cateringbox/repository/MealOrderRepository.java` (add `findByMenuItemIdAndDeliveryDateAndStatusIn`, `findByDeliveryDateOrderByIdAsc`).
  - Modify: `backend/src/main/java/com/cateringbox/service/MealOrderService.java` (add `remainingBoxes` without mutating `MenuItem`, `@Transactional` quota check in `createOrder`, combined `status` + `date` filter in `listOrders`, `confirmOrder(Long id)`).
  - Modify: `backend/src/main/java/com/cateringbox/controller/MealOrderController.java` (add `date` param on `GET /api/orders`, add `POST /api/orders/{id}/confirm`).
  - Create: `backend/src/test/java/com/cateringbox/service/MealOrderServiceTest.java` (unit/integration tests for 4.1).
- **Verification:**
  - Run `JAVA_HOME=$(/usr/libexec/java_home -v 17) ./gradlew test --no-daemon` → PASS.
  - Run `curl` tests against running Backend + MySQL: `POST /api/orders` exceeding vs matching remaining boxes (`409` vs `201`), `GET /api/orders?date=2026-12-18&status=PENDING`, `GET /api/orders?date=2026-13-01` (`400`), `POST /api/orders/{id}/confirm` (`200` on `PENDING`, `409` on past/non-PENDING, `404` on missing).

### Frontend
- **Files:**
  - Modify: `frontend/src/api/ordersApi.js` (pass `date` param to `fetchOrders`, add `confirmOrder(id)`).
  - Modify: `frontend/src/App.jsx` (add date filter input + clear control, add `Xác nhận` button on `PENDING` rows).
- **Verification:**
  - Run `npm run build` → PASS with 0 errors.
  - Commit & push (Commit #3).

---

## Step 3: Section 4.2 — Increase Quantity, Tiered Fees, Cutoff & History
### Backend & MySQL
- **Files:**
  - Create: `backend/src/main/java/com/cateringbox/model/QuantityChangeLog.java` (`@Entity` mapped to `quantity_change_logs`).
  - Create: `backend/src/main/java/com/cateringbox/repository/QuantityChangeLogRepository.java` (`findByOrderIdOrderByIdAsc`).
  - Create: `backend/src/main/java/com/cateringbox/dto/ChangeQuantityRequest.java`.
  - Modify: `backend/src/main/java/com/cateringbox/service/MealOrderService.java` (add `calculateAddedFee`, `changeQuantity(Long id, Integer newQuantity)` enforcing status, strict int, `> oldQuantity`, `<= +30`, `> TODAY`, cutoff `> TODAY+1`, `modifyCount < 2`, `<= remainingBoxes`; add `getOrderDetail(Long id)`).
  - Modify: `backend/src/main/java/com/cateringbox/controller/MealOrderController.java` (add `GET /api/orders/{id}` and `POST /api/orders/{id}/quantity`).
  - Update: `backend/src/test/java/com/cateringbox/service/MealOrderServiceTest.java` (tests for 1–10 boxes, 11+ boxes, exact remaining, exceed remaining unchanged, 3rd modify `409`, `CANCELLED` doesn't hold quota, `TODAY` & `TODAY+1` cutoff `409`, invalid `newQuantity` `400`).
- **Verification:**
  - Run `./gradlew test` → PASS.
  - Verify `quantity_change_logs` table exists in `cateringbox_db` and persists rows after backend restart.
  - Run `curl` tests for all success and failure cases.

### Frontend
- **Files:**
  - Modify: `frontend/src/api/ordersApi.js` (add `fetchOrderDetail(id)`, `changeOrderQuantity(id, newQuantity)`).
  - Modify: `frontend/src/App.jsx` & `frontend/src/styles.css` (add `Tăng suất` modal/inline panel and `Lịch sử` drawer/row expansion showing persisted logs).
- **Verification:**
  - Run `npm run build` → PASS; verify page reload preserves history in browser.
  - Commit & push (Commit #4).

---

## Step 4: Section 4.3 — Deliver Order, Service Fee, VAT, Daily Report & Full UI
### Backend
- **Files:**
  - Create: `backend/src/main/java/com/cateringbox/dto/DeliverOrderRequest.java`.
  - Create: `backend/src/main/java/com/cateringbox/dto/DailyReportResponse.java`.
  - Modify: `backend/src/main/java/com/cateringbox/repository/MealOrderRepository.java` (add `findByDeliveryDateAndStatus`).
  - Modify: `backend/src/main/java/com/cateringbox/service/MealOrderService.java` (add exact integer calculators for `serviceFee`, `vatAmount`, `fillRatePercent`, `deliverOrder(Long id, Integer lateMinutes)`, `getDailyReport(String date)`).
  - Modify: `backend/src/main/java/com/cateringbox/controller/MealOrderController.java` (add `POST /api/orders/{id}/deliver`).
  - Create: `backend/src/main/java/com/cateringbox/controller/ReportController.java` (add `GET /api/reports/daily`).
  - Update: `backend/src/test/java/com/cateringbox/service/MealOrderServiceTest.java` (test `29` vs `30` lateMinutes, `150,000` cap, ceil/half-up boundaries, post-DELIVERED `409` on confirm/quantity, `2026-12-15` report `40%`/`5,338,000`, `90/240 -> 38%`, invalid date `400`).
- **Verification:**
  - Run `./gradlew test` → PASS.
  - Run `curl` tests against `init.sql` data (`deliver` on `TODAY` order `#1`, late `30` on `#20` after confirm, report `2026-12-15` & `2026-12-16` & invalid date).

### Frontend
- **Files:**
  - Modify: `frontend/src/api/ordersApi.js` (add `deliverOrder(id, lateMinutes)`, `fetchDailyReport(date)`).
  - Modify: `frontend/src/App.jsx` & `frontend/src/styles.css` (add `Giao đơn` action with `lateMinutes` input, display `Phí DV`, `VAT`, `Tổng tiền`, `Ngày giao thực tế`, and add `Báo cáo theo ngày giao` section).
- **Verification:**
  - Run `npm run build` → PASS.
  - Start Backend + Frontend cleanly, run full interactive browser verification of 4.1–4.3 + page reload + zero console errors.
  - Commit & push (Commit #5).

---

## Step 5: Critique `sample-agent.diff`, Reset DB & Record Real Evidence
- Analyze the 3 bugs in `sample-agent.diff` and fill Section 5 of `submission.md`.
- Stop Backend, reset MySQL with original `cateringbox-order/database/init.sql`, restart Backend via `./gradlew bootRun`, and execute every real test case (success + error for 4.1, 4.2, 4.3, plus self-decided cutoff case) recording exact commands and actual outputs into `submission.md`.
- Run final `npm run build`, `git log --oneline`, `git diff --stat <first-commit> HEAD`, `git status`, paste into `submission.md`.
- Verify `sample-agent.diff` and `database/init.sql` have zero diff (`git diff 3e75b92 -- sample-agent.diff cateringbox-order/database/init.sql`).
- Commit & push (Commit #6) and verify remote status cleanly.
