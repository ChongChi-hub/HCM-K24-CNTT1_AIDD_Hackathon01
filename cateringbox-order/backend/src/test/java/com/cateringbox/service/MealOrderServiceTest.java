package com.cateringbox.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cateringbox.dto.CreateOrderRequest;
import com.cateringbox.dto.DailyReportResponse;
import com.cateringbox.exception.ApiException;
import com.cateringbox.model.MealOrder;
import com.cateringbox.model.MenuItem;
import com.cateringbox.model.OrderStatus;
import com.cateringbox.model.QuantityChangeLog;
import com.cateringbox.repository.MealOrderRepository;
import com.cateringbox.repository.MenuItemRepository;
import com.cateringbox.repository.QuantityChangeLogRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class MealOrderServiceTest {
  private static final LocalDate TODAY = LocalDate.of(2026, 12, 16);

  private MealOrderRepository mealOrderRepository;
  private MenuItemRepository menuItemRepository;
  private QuantityChangeLogRepository quantityChangeLogRepository;
  private MealOrderService service;

  @BeforeEach
  void setUp() {
    mealOrderRepository = mock(MealOrderRepository.class);
    menuItemRepository = mock(MenuItemRepository.class);
    quantityChangeLogRepository = mock(QuantityChangeLogRepository.class);
    service = new MealOrderService(
        mealOrderRepository, menuItemRepository, quantityChangeLogRepository, "2026-12-16");
  }

  private MenuItem menuItem(Long id, int unitPrice, int dailyLimit) {
    MenuItem item = new MenuItem();
    item.setId(id);
    item.setName("Item " + id);
    item.setUnitPrice(unitPrice);
    item.setDailyLimit(dailyLimit);
    return item;
  }

  private MealOrder order(Long id, MenuItem item, LocalDate date, int qty, OrderStatus status) {
    MealOrder o = new MealOrder();
    o.setId(id);
    o.setMenuItem(item);
    o.setCompanyName("Company " + id);
    o.setDeliveryDate(date);
    o.setQuantity(qty);
    o.setUnitPrice(item.getUnitPrice());
    o.setBaseAmount(qty * item.getUnitPrice());
    o.setStatus(status);
    return o;
  }

  // --- Section 4.1 tests ---

  @Test
  void createOrder_rejectsWithConflictWhenExceedingRemainingBoxes_andDoesNotMutateMenuItem() {
    MenuItem item = menuItem(4L, 40000, 30);
    LocalDate date = LocalDate.of(2026, 12, 19);
    MealOrder existing = order(4L, item, date, 25, OrderStatus.PENDING);

    when(menuItemRepository.findById(4L)).thenReturn(Optional.of(item));
    when(mealOrderRepository.findByMenuItemIdAndDeliveryDateAndStatusIn(
        4L, date, List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.DELIVERED)))
        .thenReturn(List.of(existing));

    CreateOrderRequest req = new CreateOrderRequest();
    req.setMenuItemId(4L);
    req.setCompanyName("Cong ty Moi");
    req.setDeliveryDate("2026-12-19");
    req.setQuantity(10);

    ApiException ex = assertThrows(ApiException.class, () -> service.createOrder(req));
    assertEquals(HttpStatus.CONFLICT, ex.getStatus());
    assertEquals(30, item.getDailyLimit());
    verify(mealOrderRepository, never()).save(any());
  }

  @Test
  void createOrder_allowsExactRemainingBoxes_ignoringCancelledOrders() {
    MenuItem item = menuItem(4L, 40000, 30);
    LocalDate date = LocalDate.of(2026, 12, 19);
    MealOrder holding = order(4L, item, date, 25, OrderStatus.PENDING);

    when(menuItemRepository.findById(4L)).thenReturn(Optional.of(item));
    when(mealOrderRepository.findByMenuItemIdAndDeliveryDateAndStatusIn(
        4L, date, List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.DELIVERED)))
        .thenReturn(List.of(holding));
    when(mealOrderRepository.save(any(MealOrder.class))).thenAnswer(inv -> {
      MealOrder saved = inv.getArgument(0);
      saved.setId(23L);
      return saved;
    });

    CreateOrderRequest req = new CreateOrderRequest();
    req.setMenuItemId(4L);
    req.setCompanyName("Cong ty Vua Du");
    req.setDeliveryDate("2026-12-19");
    req.setQuantity(5);

    MealOrder created = service.createOrder(req);
    assertEquals(23L, created.getId());
    assertEquals(5, created.getQuantity());
    assertEquals(200000, created.getBaseAmount());
    assertEquals(30, item.getDailyLimit());
  }

  @Test
  void listOrders_filtersByDateAndStatusTogether() {
    MenuItem item1 = menuItem(1L, 45000, 60);
    MenuItem item2 = menuItem(2L, 50000, 50);
    LocalDate targetDate = LocalDate.of(2026, 12, 18);
    MealOrder o5 = order(5L, item1, targetDate, 40, OrderStatus.PENDING);
    MealOrder o6 = order(6L, item1, targetDate, 15, OrderStatus.CONFIRMED);
    MealOrder o7 = order(7L, item1, targetDate, 20, OrderStatus.PENDING);
    MealOrder o8 = order(8L, item2, targetDate, 12, OrderStatus.CANCELLED);

    when(mealOrderRepository.findByDeliveryDateOrderByIdAsc(targetDate))
        .thenReturn(List.of(o5, o6, o7, o8));

    List<MealOrder> dateOnly = service.listOrders(null, "2026-12-18");
    assertEquals(List.of(5L, 6L, 7L, 8L), dateOnly.stream().map(MealOrder::getId).toList());

    List<MealOrder> dateAndStatus = service.listOrders("PENDING", "2026-12-18");
    assertEquals(List.of(5L, 7L), dateAndStatus.stream().map(MealOrder::getId).toList());
  }

  @Test
  void listOrders_rejectsInvalidDateWithBadRequest() {
    ApiException ex = assertThrows(ApiException.class, () -> service.listOrders(null, "2026-13-01"));
    assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
  }

  @Test
  void confirmOrder_allowsPendingOrderOnToday() {
    MenuItem item = menuItem(2L, 50000, 50);
    MealOrder pendingToday = order(2L, item, TODAY, 20, OrderStatus.PENDING);

    when(mealOrderRepository.findById(2L)).thenReturn(Optional.of(pendingToday));
    when(mealOrderRepository.save(any(MealOrder.class))).thenAnswer(inv -> inv.getArgument(0));

    MealOrder confirmed = service.confirmOrder(2L);
    assertEquals(OrderStatus.CONFIRMED, confirmed.getStatus());
  }

  @Test
  void confirmOrder_rejectsNonPendingPastDateAndMissingOrder() {
    MenuItem item = menuItem(1L, 45000, 60);
    MealOrder alreadyConfirmed = order(1L, item, TODAY, 30, OrderStatus.CONFIRMED);
    MealOrder pastPending = order(99L, item, TODAY.minusDays(1), 10, OrderStatus.PENDING);

    when(mealOrderRepository.findById(1L)).thenReturn(Optional.of(alreadyConfirmed));
    when(mealOrderRepository.findById(99L)).thenReturn(Optional.of(pastPending));
    when(mealOrderRepository.findById(999L)).thenReturn(Optional.empty());

    assertEquals(HttpStatus.CONFLICT,
        assertThrows(ApiException.class, () -> service.confirmOrder(1L)).getStatus());
    assertEquals(HttpStatus.CONFLICT,
        assertThrows(ApiException.class, () -> service.confirmOrder(99L)).getStatus());
    assertEquals(HttpStatus.NOT_FOUND,
        assertThrows(ApiException.class, () -> service.confirmOrder(999L)).getStatus());
  }

  // --- Section 4.2 tests ---

  @Test
  void calculateAddedFee_computesTieredPricesCorrectly() {
    assertEquals(450000, MealOrderService.calculateAddedFee(45000, 10));
    assertEquals(652500, MealOrderService.calculateAddedFee(45000, 15));
    assertEquals(649000, MealOrderService.calculateAddedFee(55000, 12));
  }

  @Test
  void changeQuantity_allowsExactRemainingBoxes_andPersistsLog() {
    MenuItem item1 = menuItem(1L, 45000, 60);
    LocalDate date = LocalDate.of(2026, 12, 18);
    MealOrder o5 = order(5L, item1, date, 40, OrderStatus.PENDING);
    MealOrder o6 = order(6L, item1, date, 15, OrderStatus.CONFIRMED);

    when(mealOrderRepository.findById(5L)).thenReturn(Optional.of(o5));
    when(mealOrderRepository.findByMenuItemIdAndDeliveryDateAndStatusIn(
        1L, date, List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.DELIVERED)))
        .thenReturn(List.of(o5, o6));
    when(mealOrderRepository.save(any(MealOrder.class))).thenAnswer(inv -> inv.getArgument(0));
    when(quantityChangeLogRepository.save(any(QuantityChangeLog.class)))
        .thenAnswer(inv -> inv.getArgument(0));
    QuantityChangeLog savedLog = new QuantityChangeLog();
    savedLog.setOrderId(5L);
    savedLog.setOldQuantity(40);
    savedLog.setNewQuantity(45);
    savedLog.setAddedBoxes(5);
    savedLog.setFee(225000);
    savedLog.setChangedDate(TODAY);
    when(quantityChangeLogRepository.findByOrderIdOrderByIdAsc(5L)).thenReturn(List.of(savedLog));

    Map<String, Object> res = service.changeQuantity(5L, 45);
    assertEquals(225000, res.get("fee"));
    MealOrder updated = (MealOrder) res.get("order");
    assertEquals(45, updated.getQuantity());
    assertEquals(1, updated.getModifyCount());
    assertEquals(225000, updated.getAddedAmount());
    assertEquals(60, item1.getDailyLimit());
    verify(quantityChangeLogRepository).save(any(QuantityChangeLog.class));
  }

  @Test
  void changeQuantity_usesOrderUnitPriceSnapshotAndRejectsExceedingRemaining() {
    MenuItem item = menuItem(5L, 99000, 40); // Current menu price changed; order keeps snapshot 48000
    LocalDate date = LocalDate.of(2026, 12, 22);
    MealOrder o17 = order(17L, item, date, 20, OrderStatus.PENDING);
    o17.setUnitPrice(48000);
    o17.setBaseAmount(960000);

    when(mealOrderRepository.findById(17L)).thenReturn(Optional.of(o17));
    when(mealOrderRepository.findByMenuItemIdAndDeliveryDateAndStatusIn(
        5L, date, List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.DELIVERED)))
        .thenReturn(List.of(o17));

    // Exceeds remaining (remaining is 20, trying to add 25 -> 45)
    ApiException ex = assertThrows(ApiException.class, () -> service.changeQuantity(17L, 45));
    assertEquals(HttpStatus.CONFLICT, ex.getStatus());
    assertEquals(20, o17.getQuantity());
    verify(mealOrderRepository, never()).save(any());

    // Valid 15-box increase uses unitPrice snapshot 48000: 10*48000 + 5*43200 = 696000
    when(mealOrderRepository.save(any(MealOrder.class))).thenAnswer(inv -> inv.getArgument(0));
    when(quantityChangeLogRepository.findByOrderIdOrderByIdAsc(17L)).thenReturn(List.of());
    Map<String, Object> res = service.changeQuantity(17L, 35);
    assertEquals(696000, res.get("fee"));
  }

  @Test
  void changeQuantity_rejectsInvalidInputsStatusDatesCutoffAndMaxCount() {
    MenuItem item = menuItem(3L, 55000, 40);
    MealOrder delivered = order(11L, item, LocalDate.of(2026, 12, 14), 25, OrderStatus.DELIVERED);
    MealOrder onToday = order(2L, item, TODAY, 20, OrderStatus.PENDING);
    MealOrder tomorrowCutoff = order(3L, item, TODAY.plusDays(1), 25, OrderStatus.CONFIRMED);
    MealOrder maxModified = order(9L, item, LocalDate.of(2026, 12, 20), 18, OrderStatus.PENDING);
    maxModified.setModifyCount(2);
    MealOrder validFuture = order(10L, item, LocalDate.of(2026, 12, 21), 20, OrderStatus.CONFIRMED);

    when(mealOrderRepository.findById(999L)).thenReturn(Optional.empty());
    when(mealOrderRepository.findById(11L)).thenReturn(Optional.of(delivered));
    when(mealOrderRepository.findById(2L)).thenReturn(Optional.of(onToday));
    when(mealOrderRepository.findById(3L)).thenReturn(Optional.of(tomorrowCutoff));
    when(mealOrderRepository.findById(9L)).thenReturn(Optional.of(maxModified));
    when(mealOrderRepository.findById(10L)).thenReturn(Optional.of(validFuture));

    assertEquals(HttpStatus.NOT_FOUND,
        assertThrows(ApiException.class, () -> service.changeQuantity(999L, 30)).getStatus());
    assertEquals(HttpStatus.CONFLICT,
        assertThrows(ApiException.class, () -> service.changeQuantity(11L, 30)).getStatus());
    assertEquals(HttpStatus.CONFLICT,
        assertThrows(ApiException.class, () -> service.changeQuantity(2L, 25)).getStatus());
    // Self-decided cutoff rule for TODAY + 1
    assertEquals(HttpStatus.CONFLICT,
        assertThrows(ApiException.class, () -> service.changeQuantity(3L, 30)).getStatus());
    assertEquals(HttpStatus.CONFLICT,
        assertThrows(ApiException.class, () -> service.changeQuantity(9L, 20)).getStatus());

    // 400 checks on valid future order
    assertEquals(HttpStatus.BAD_REQUEST,
        assertThrows(ApiException.class, () -> service.changeQuantity(10L, null)).getStatus());
    assertEquals(HttpStatus.BAD_REQUEST,
        assertThrows(ApiException.class, () -> service.changeQuantity(10L, 20)).getStatus());
    assertEquals(HttpStatus.BAD_REQUEST,
        assertThrows(ApiException.class, () -> service.changeQuantity(10L, 51)).getStatus());
  }

  // --- Section 4.3 tests ---

  @Test
  void calculateServiceFee_vatAndFillRate_handleRoundingAndCapsCorrectly() {
    // 1,350,000 -> 5% = 67,500 -> ceil 68,000; VAT 8% * 1,418,000 = 113,440 -> 113,000
    assertEquals(68000, MealOrderService.calculateServiceFee(1350000, 0));
    assertEquals(113000, MealOrderService.calculateVatAmount(1350000, 68000));

    // 1,224,000 -> 5% = 61,200 -> ceil 62,000 (not 61,000)
    assertEquals(62000, MealOrderService.calculateServiceFee(1224000, 0));

    // 1,200,000 -> exact 60,000; VAT 8% * 1,260,000 = 100,800 -> 101,000
    assertEquals(60000, MealOrderService.calculateServiceFee(1200000, 0));
    assertEquals(101000, MealOrderService.calculateVatAmount(1200000, 60000));

    // Cap 150,000 and 29 min vs 30 min threshold
    assertEquals(150000, MealOrderService.calculateServiceFee(3200000, 29));
    assertEquals(0, MealOrderService.calculateServiceFee(3200000, 30));

    // VAT half-up exact 500 boundary: taxable = 1,256,250 -> 8% = 100,500 -> 101,000
    assertEquals(101000, MealOrderService.calculateVatAmount(1256250, 0));

    // Fill rate rounding: 90/240 = 37.5 -> 38; 100/250 = 40
    assertEquals(38, MealOrderService.calculateFillRatePercent(90, 240));
    assertEquals(40, MealOrderService.calculateFillRatePercent(100, 250));
    assertEquals(0, MealOrderService.calculateFillRatePercent(0, 0));
  }

  @Test
  void deliverOrder_updatesAmountsStatusDeliveredDate_andBlocksSubsequentModifyOrConfirm() {
    MenuItem item = menuItem(1L, 45000, 60);
    MealOrder o1 = order(1L, item, TODAY, 30, OrderStatus.CONFIRMED);
    when(mealOrderRepository.findById(1L)).thenReturn(Optional.of(o1));
    when(mealOrderRepository.save(any(MealOrder.class))).thenAnswer(inv -> inv.getArgument(0));

    MealOrder delivered = service.deliverOrder(1L, null);
    assertEquals(OrderStatus.DELIVERED, delivered.getStatus());
    assertEquals(0, delivered.getLateMinutes());
    assertEquals(68000, delivered.getServiceFee());
    assertEquals(113000, delivered.getVatAmount());
    assertEquals(1531000, delivered.getTotalAmount());
    assertEquals(TODAY, delivered.getDeliveredDate());

    // After DELIVERED, confirm and changeQuantity must return 409
    assertEquals(HttpStatus.CONFLICT,
        assertThrows(ApiException.class, () -> service.confirmOrder(1L)).getStatus());
    assertEquals(HttpStatus.CONFLICT,
        assertThrows(ApiException.class, () -> service.changeQuantity(1L, 35)).getStatus());
  }

  @Test
  void deliverOrder_rejectsInvalidLateMinutesWrongStatusWrongDateAndMissing() {
    MenuItem item = menuItem(2L, 50000, 50);
    MealOrder pendingToday = order(2L, item, TODAY, 20, OrderStatus.PENDING);
    MealOrder confirmedFuture = order(3L, item, TODAY.plusDays(1), 25, OrderStatus.CONFIRMED);
    MealOrder confirmedToday = order(20L, item, TODAY, 20, OrderStatus.CONFIRMED);

    when(mealOrderRepository.findById(999L)).thenReturn(Optional.empty());
    when(mealOrderRepository.findById(2L)).thenReturn(Optional.of(pendingToday));
    when(mealOrderRepository.findById(3L)).thenReturn(Optional.of(confirmedFuture));
    when(mealOrderRepository.findById(20L)).thenReturn(Optional.of(confirmedToday));

    assertEquals(HttpStatus.NOT_FOUND,
        assertThrows(ApiException.class, () -> service.deliverOrder(999L, 0)).getStatus());
    assertEquals(HttpStatus.BAD_REQUEST,
        assertThrows(ApiException.class, () -> service.deliverOrder(20L, -1)).getStatus());
    assertEquals(HttpStatus.CONFLICT,
        assertThrows(ApiException.class, () -> service.deliverOrder(2L, 0)).getStatus());
    assertEquals(HttpStatus.CONFLICT,
        assertThrows(ApiException.class, () -> service.deliverOrder(3L, 0)).getStatus());
  }

  @Test
  void getDailyReport_computesTotalsDynamicallyAndValidatesDate() {
    MenuItem m1 = menuItem(1L, 45000, 60);
    MenuItem m2 = menuItem(2L, 50000, 50);
    MenuItem m3 = menuItem(3L, 55000, 40);
    MenuItem m4 = menuItem(4L, 40000, 30);
    MenuItem m5 = menuItem(5L, 48000, 40);
    MenuItem m6 = menuItem(6L, 52000, 30);
    LocalDate d15 = LocalDate.of(2026, 12, 15);

    MealOrder o12 = order(12L, m1, d15, 35, OrderStatus.DELIVERED);
    o12.setTotalAmount(1786000);
    MealOrder o13 = order(13L, m2, d15, 28, OrderStatus.DELIVERED);
    o13.setTotalAmount(1512000);
    MealOrder o14 = order(14L, m3, d15, 22, OrderStatus.DELIVERED);
    o14.setTotalAmount(1360000);
    MealOrder o16 = order(16L, m4, d15, 15, OrderStatus.DELIVERED);
    o16.setTotalAmount(680000);

    when(menuItemRepository.findAllByOrderByIdAsc()).thenReturn(List.of(m1, m2, m3, m4, m5, m6));
    when(mealOrderRepository.findByDeliveryDateAndStatus(d15, OrderStatus.DELIVERED))
        .thenReturn(List.of(o12, o13, o14, o16));

    DailyReportResponse report = service.getDailyReport("2026-12-15");
    assertEquals("2026-12-15", report.getDate());
    assertEquals(4, report.getDeliveredOrdersCount());
    assertEquals(100, report.getDeliveredQuantity());
    assertEquals(250, report.getTotalDailyLimit());
    assertEquals(40, report.getFillRatePercent());
    assertEquals(5338000L, report.getTotalRevenue());

    assertEquals(HttpStatus.BAD_REQUEST,
        assertThrows(ApiException.class, () -> service.getDailyReport(null)).getStatus());
    assertEquals(HttpStatus.BAD_REQUEST,
        assertThrows(ApiException.class, () -> service.getDailyReport("2026-13-01")).getStatus());
  }
}
