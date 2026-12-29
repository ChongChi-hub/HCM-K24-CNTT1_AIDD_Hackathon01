# CateringBox Order Management — Specification (`SPEC.md`)

## 1. System Baseline & Domain Rules
- **System Date (`TODAY`):** `cateringbox.today` from `.env` (default/fixed `2026-12-16`).
- **Order Statuses:** `PENDING`, `CONFIRMED`, `DELIVERED`, `CANCELLED`.
- **Quota-Holding Statuses:** `PENDING`, `CONFIRMED`, `DELIVERED`. (`CANCELLED` orders do NOT hold daily quota).
- **Remaining Quota Formula:**
  `remainingBoxes(menuItem, deliveryDate) = menuItem.dailyLimit - SUM(quantity of orders with menuItem.id, deliveryDate, status IN [PENDING, CONFIRMED, DELIVERED])`.
  Must never become negative.
- **Price Snapshot:** `order.unitPrice` is copied from `menuItem.unitPrice` at order creation time. `order.baseAmount = initialQuantity * unitPrice`. All monetary values are integer VND.

---

## 2. Out of Scope (Phạm vi không làm)
- Do **not** modify `CATERINGBOX_TODAY=2026-12-16`, `database/init.sql`, or `sample-agent.diff`.
- Do **not** add authentication/authorization, user accounts, or role management.
- Do **not** add CRUD endpoints for `menu_items`, order cancellation/deletion endpoints, or quantity reduction (only quantity increases are in scope).
- Do **not** add pagination, CSV/PDF export, or multi-day date-range reports (only single-date report `date=YYYY-MM-DD`).
- Do **not** change existing `GET /api/menu-items`, `GET /api/health`, or break existing `GET /api/orders` / `POST /api/orders` fields and behavior.

---

## 3. Feature 4.1 — Create Order Quota Check, Date Filter & Confirm Order

### 3.1 Fix `POST /api/orders` (Remaining Quota Enforcement)
- Preserve existing validations (`companyName` non-blank → `400`, `menuItemId` required → `400` / exists → `404`, `deliveryDate` strict `YYYY-MM-DD` & `> TODAY` → `400`, `quantity` integer `>= 5` → `400`).
- **Strict integer check:** If `quantity` in JSON is fractional (e.g. `10.5`) or non-numeric, return `400`.
- **New rule:** Compute `remainingBoxes(menuItem, deliveryDate)` inside a `@Transactional` boundary.
  - If `quantity > remainingBoxes`: return `409 Conflict` `{"error": "Not enough remaining boxes for this menu item on the selected date"}`.
  - If `quantity == remainingBoxes`: allow creation (`201 Created`).

### 3.2 Filter Orders by Delivery Date (`GET /api/orders`)
- Query parameters: `status` (optional), `date` (optional, strict `YYYY-MM-DD`).
- Validation:
  - Invalid `status` → `400`.
  - Non-empty `date` failing `YYYY-MM-DD` or calendar validation (e.g. `2026-13-01`, `2026-02-29`) → `400`.
- Behavior:
  - Filter orders matching `status` (if provided) **and** `deliveryDate == date` (if provided).
  - Both parameters MUST work independently or together, always sorted by `id ASC`.

### 3.3 Confirm Order (`POST /api/orders/{id}/confirm`)
- **Validation & precedence:**
  1. Find order by `id`; missing → `404`.
  2. `order.status == PENDING`; otherwise (`CONFIRMED`, `DELIVERED`, `CANCELLED`) → `409`.
  3. `!order.deliveryDate.isBefore(TODAY)` (`deliveryDate >= TODAY`); if `deliveryDate < TODAY` → `409`. Orders with `deliveryDate == TODAY` CAN be confirmed.
- **Result:** Update `status = CONFIRMED`, save, return `200 OK` with `{"order": <MealOrder>}`.

### 3.4 React UI (Section 4.1)
- Add a delivery date filter (`<input type="date">`) next to the status filter (plus a quick clear button) so both filters apply together.
- Add a **Xác nhận** button on `PENDING` order rows (when `deliveryDate >= today` or showing clear API error if triggered).

---

## 4. Feature 4.2 — Quantity Increase, Tiered Fee & History

### 4.1 Database Schema (`quantity_change_logs`)
Mapped by JPA `@Entity` (`QuantityChangeLog`), auto-created by Hibernate `ddl-auto=update`:
- `id` (`BIGINT AUTO_INCREMENT PRIMARY KEY`)
- `order_id` (`BIGINT NOT NULL`, FK/indexed to `meal_orders.id`)
- `old_quantity` (`INT NOT NULL`)
- `new_quantity` (`INT NOT NULL`)
- `added_boxes` (`INT NOT NULL`)
- `fee` (`INT NOT NULL`)
- `changed_date` (`DATE NOT NULL`)

### 4.2 Endpoints
- **`POST /api/orders/{id}/quantity`**
  - Request body: `{"newQuantity": <integer>}`.
  - **Validation & precedence:**
    1. Order exists? No → `404`.
    2. `order.status` is `PENDING` or `CONFIRMED`? No (`DELIVERED` / `CANCELLED`) → `409`.
    3. Request body valid and `newQuantity` is a non-null strict integer (reject `null`, strings, or floats like `12.5`)? No → `400`.
    4. `newQuantity > order.quantity` and `(newQuantity - order.quantity) <= 30`? No → `400`.
    5. `order.deliveryDate.isAfter(TODAY)`? If `deliveryDate <= TODAY` → `409`.
    6. **Self-decided cutoff rule (Section 5):** `order.deliveryDate.isAfter(TODAY.plusDays(1))`? If `deliveryDate == TODAY + 1` → `409`.
    7. `order.modifyCount < 2`? If `modifyCount >= 2` → `409`.
    8. `addedBoxes <= remainingBoxes(order.menuItem, order.deliveryDate)`? If `addedBoxes > remainingBoxes` → `409` (order remains unchanged).
  - **Fee Calculation (per modification, using `order.unitPrice`):**
    - `fullBoxes = min(addedBoxes, 10)` → `fullBoxes * unitPrice`
    - `discountedBoxes = max(addedBoxes - 10, 0)` → `(discountedBoxes * unitPrice * 9L + 5L) / 10L` (90% per box from the 11th added box)
    - `fee = Math.toIntExact(fullBoxes * (long) unitPrice + discountedFee)`
  - **State Update (`@Transactional`):**
    - `order.quantity = newQuantity`
    - `order.modifyCount += 1`
    - `order.addedAmount += fee`
    - Persist new `QuantityChangeLog(orderId, oldQuantity, newQuantity, addedBoxes, fee, TODAY)`
  - **Response (`200 OK`):**
    `{"order": <MealOrder>, "fee": <int>, "history": [<QuantityChangeLog>, ...]}` (ordered by `id ASC`).
- **`GET /api/orders/{id}`**
  - Order missing → `404`.
  - Returns `200 OK`: `{"order": <MealOrder>, "history": [<QuantityChangeLog>, ...]}` ordered by `id ASC`.

### 4.3 React UI (Section 4.2)
- Add **Tăng suất** action button on eligible orders (`PENDING` / `CONFIRMED`), allowing entry of `newQuantity`, showing fee breakdown on success and clear error banners on failure.
- Add **Lịch sử** button/panel per order fetching `GET /api/orders/{id}` so users can inspect every modification (old qty, new qty, added boxes, fee, date) even after page reload.

---

## 5. Feature 4.3 — Self-Decided Rule, Delivery Billing & Daily Report

### 5.1 Quy tắc tự quyết — Tăng suất cho đơn giao ngày mai (`TODAY + 1`, đã qua giờ chốt bếp)
- **Câu hỏi:** Đề bài chưa quy định xử lý thế nào khi khách hàng yêu cầu **tăng số suất** cho đơn có ngày giao là ngày mai (`deliveryDate == TODAY + 1`), thời điểm hệ thống coi là đã qua giờ chốt bếp (15:00 ngày hôm trước). Hệ thống có cho phép tăng suất hay không; nếu cho phép thì kèm điều kiện hay phụ phí gì?
- **Quyết định:** **Không cho phép tăng số suất** đối với đơn có ngày giao là ngày mai (`deliveryDate == TODAY + 1`, đã qua giờ chốt bếp). Mọi yêu cầu tăng suất khi `deliveryDate <= TODAY + 1` đều bị từ chối với mã **`409 Conflict`** và thông báo lỗi: `"Kitchen cutoff has passed for tomorrow's delivery; quantity cannot be increased"`. (Lưu ý: việc tạo đơn mới và xác nhận đơn giao ngày mai vẫn thực hiện bình thường theo mục 4.1 như quy ước nền mục 3).
- **Lý do:**
  1. Phản ánh đúng quy trình bếp ăn công nghiệp: sau 15:00 ngày hôm trước, bếp đã chốt số lượng để nhập nguyên liệu và sơ chế cho ngày hôm sau, không thể nhận điều chỉnh tăng suất trên đơn cũ.
  2. Bảo toàn công thức tính phí tăng suất ở mục 4.2 (100% / 90%) không phát sinh phụ phí biến thể gây nhập nhằng.
  3. Ranh giới kiểm thử đơn giản, dứt khoát và kiểm chứng trực tiếp được trên dữ liệu mẫu.
- **Ca kiểm (Test Case):**
  - Với `TODAY = 2026-12-16`, đơn `#3` trong `init.sql` (`Bun bo Hue`, giao `2026-12-17` = `TODAY + 1`, `CONFIRMED`, `quantity = 25`, món còn `15` suất) gửi `POST /api/orders/3/quantity` với body `{"newQuantity": 30}`.
  - **Kết quả kỳ vọng:** HTTP `409 Conflict` `{"error": "Kitchen cutoff has passed for tomorrow's delivery; quantity cannot be increased"}`; đơn `#3` giữ nguyên `quantity = 25`, `modifyCount = 0`, `addedAmount = 0`; bảng `quantity_change_logs` không có bản ghi mới cho đơn `#3`. Trong khi đó đơn `#4` (`2026-12-19` > `TODAY + 1`) tăng từ `25` lên `30` thành công (`200 OK`, `fee = 200000`).

### 5.2 Deliver Order (`POST /api/orders/{id}/deliver`)
- Request body (optional): `{"lateMinutes": <integer >= 0>}`. If omitted or `lateMinutes == null`, default to `0`.
- **Validation & precedence:**
  1. Order exists? No → `404`.
  2. Request body valid JSON and `lateMinutes` (if provided non-null) is a strict integer `>= 0` (reject negative, string, or float like `5.5`)? No → `400`.
  3. `order.status == CONFIRMED`? No (`PENDING`, `DELIVERED`, `CANCELLED`) → `409`.
  4. `order.deliveryDate.equals(TODAY)`? No → `409`.
- **Fee & Tax Calculations (exact `long` integer math):**
  - `provisional = (long) order.baseAmount + order.addedAmount`
  - `serviceFee`:
    - If `lateMinutes >= 30`: `0`
    - Else (`0 <= lateMinutes <= 29`): `min(150_000L, ((5L * provisional + 99_999L) / 100_000L) * 1_000L)`
  - `vatAmount = ((8L * (provisional + serviceFee) + 50_000L) / 100_000L) * 1_000L`
  - `totalAmount = provisional + serviceFee + vatAmount`
- **State Update:**
  - Set `lateMinutes`, `serviceFee`, `vatAmount`, `totalAmount`, `status = DELIVERED`, `deliveredDate = TODAY`.
  - Return `200 OK`: `{"order": <MealOrder>}`.
- After `DELIVERED`, calling confirm or changeQuantity on that order returns `409`.

### 5.3 Daily Report (`GET /api/reports/daily?date=YYYY-MM-DD`)
- Query param `date` is **required** and must pass `parseStrictDate` (`null`, blank, invalid format, or invalid calendar date → `400`).
- Query all `DELIVERED` orders where `deliveryDate == date`.
- Compute:
  - `date`: requested `YYYY-MM-DD` string
  - `deliveredOrdersCount`: count of matching `DELIVERED` orders (`int`)
  - `deliveredQuantity`: sum of `quantity` of matching `DELIVERED` orders (`int`)
  - `totalDailyLimit`: sum of `dailyLimit` across all `menu_items` in DB (`int`, computed dynamically)
  - `fillRatePercent`: `(deliveredQuantity * 200L + totalDailyLimit) / (2L * totalDailyLimit)` (`0` if `totalDailyLimit == 0`) (`int`)
  - `totalRevenue`: sum of `totalAmount` of matching `DELIVERED` orders (`long`/`int`)
- Return `200 OK` JSON with the fields above.

### 5.4 React UI (Section 4.3)
- Add **Giao đơn** action on `CONFIRMED` orders (allowing entry of `lateMinutes`, default `0`) and display `Phí DV`, `VAT`, `Tổng tiền`, and `Ngày giao thực tế` in the order table.
- Add a **Báo cáo theo ngày giao** panel with a `<input type="date">` picker (default `2026-12-15` or `today`) displaying delivered order count, delivered boxes, fill rate (`%`), and revenue (`VND`).

---

## 6. Edge-Case Checklist
1. Creating order with `quantity == remainingBoxes` → `201`; creating second order for `1` more box → `409`.
2. `CANCELLED` orders on the same item & date do NOT reduce `remainingBoxes`.
3. `GET /api/orders?date=2026-12-18&status=PENDING` combines both filters; invalid date `2026-13-01` → `400`.
4. Confirming `PENDING` order on `TODAY` (`2026-12-16`) succeeds; confirming past order (`< TODAY`) or non-`PENDING` order → `409`.
5. Quantity increase: `1..10` boxes (all 100%), `11..30` boxes (10 at 100% + rest at 90%), `> 30` boxes (`400`), `<= current` (`400`), `deliveryDate == TODAY` (`409`), `deliveryDate == TODAY + 1` (`409`), 3rd modification (`409`), `> remainingBoxes` (`409`, unchanged).
6. Deliver: `lateMinutes = 29` charges service fee, `lateMinutes = 30` waives service fee (`0`); service fee caps at `150,000`; `5%` ceil (e.g. `61,200 -> 62,000`); `8%` VAT half-up (`440 -> 0`, `500 -> 1,000`).
7. Daily report: `2026-12-15` ignores `CANCELLED` order `#15`, returns `4` orders, `100` boxes, `40%`, `5,338,000 VND`; `90 / 240` rounds `37.5 -> 38%`; empty valid day returns all `0`; missing/invalid date → `400`.
