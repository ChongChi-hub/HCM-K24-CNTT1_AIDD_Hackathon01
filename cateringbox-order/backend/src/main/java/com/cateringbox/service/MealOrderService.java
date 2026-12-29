package com.cateringbox.service;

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
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MealOrderService {
  public static final int MIN_ORDER_QUANTITY = 5;
  public static final int MAX_MODIFY_COUNT = 2;
  public static final int MAX_ADDED_BOXES = 30;
  public static final int FULL_PRICE_ADDED_BOXES = 10;
  public static final int LATE_SERVICE_FEE_WAIVER_MINUTES = 30;
  public static final long MAX_SERVICE_FEE = 150_000L;
  private static final List<OrderStatus> HOLDING_STATUSES =
      List.of(OrderStatus.PENDING, OrderStatus.CONFIRMED, OrderStatus.DELIVERED);

  private final MealOrderRepository mealOrderRepository;
  private final MenuItemRepository menuItemRepository;
  private final QuantityChangeLogRepository quantityChangeLogRepository;
  private final String configuredToday;

  public MealOrderService(
      MealOrderRepository mealOrderRepository,
      MenuItemRepository menuItemRepository,
      QuantityChangeLogRepository quantityChangeLogRepository,
      @Value("${cateringbox.today:2026-12-16}") String configuredToday) {
    this.mealOrderRepository = mealOrderRepository;
    this.menuItemRepository = menuItemRepository;
    this.quantityChangeLogRepository = quantityChangeLogRepository;
    this.configuredToday = configuredToday;
  }

  public LocalDate getToday() {
    return LocalDate.parse(configuredToday);
  }

  public LocalDate parseStrictDate(String rawDate, String fieldName) {
    if (rawDate == null || !rawDate.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
      throw new ApiException(HttpStatus.BAD_REQUEST, fieldName + " must be a valid YYYY-MM-DD date");
    }
    try {
      return LocalDate.parse(rawDate);
    } catch (DateTimeParseException ex) {
      throw new ApiException(HttpStatus.BAD_REQUEST, fieldName + " is not a valid calendar date");
    }
  }

  public List<MenuItem> listMenuItems() {
    return menuItemRepository.findAllByOrderByIdAsc();
  }

  public List<MealOrder> listOrders(String statusFilter) {
    return listOrders(statusFilter, null);
  }

  public List<MealOrder> listOrders(String statusFilter, String dateFilter) {
    OrderStatus status = null;
    if (statusFilter != null && !statusFilter.isEmpty()) {
      try {
        status = OrderStatus.valueOf(statusFilter);
      } catch (IllegalArgumentException ex) {
        throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid status filter");
      }
    }

    LocalDate deliveryDate = null;
    if (dateFilter != null && !dateFilter.isEmpty()) {
      deliveryDate = parseStrictDate(dateFilter, "date");
    }

    List<MealOrder> orders = deliveryDate != null
        ? mealOrderRepository.findByDeliveryDateOrderByIdAsc(deliveryDate)
        : mealOrderRepository.findAllByOrderByIdAsc();

    if (status != null) {
      final OrderStatus targetStatus = status;
      orders = orders.stream().filter(o -> o.getStatus() == targetStatus).toList();
    }
    return orders;
  }

  private MealOrder findOrder(Long orderId) {
    return mealOrderRepository.findById(orderId)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Order not found"));
  }

  /** Calculates remaining boxes for a menu item on a delivery date without mutating the entity. */
  private int remainingBoxes(MenuItem menuItem, LocalDate deliveryDate) {
    int usedBoxes = mealOrderRepository
        .findByMenuItemIdAndDeliveryDateAndStatusIn(menuItem.getId(), deliveryDate, HOLDING_STATUSES)
        .stream()
        .mapToInt(MealOrder::getQuantity)
        .sum();
    return Math.max(0, menuItem.getDailyLimit() - usedBoxes);
  }

  @Transactional
  public MealOrder createOrder(CreateOrderRequest request) {
    if (request == null || request.getCompanyName() == null || request.getCompanyName().isBlank()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "companyName is required");
    }
    if (request.getMenuItemId() == null) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "menuItemId is required");
    }
    MenuItem menuItem = menuItemRepository.findById(request.getMenuItemId())
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Menu item not found"));
    LocalDate deliveryDate = parseStrictDate(request.getDeliveryDate(), "deliveryDate");
    if (!deliveryDate.isAfter(getToday())) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "deliveryDate must be after today");
    }
    Integer quantity = request.getQuantity();
    if (quantity == null || quantity < MIN_ORDER_QUANTITY) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "quantity must be a whole number >= 5");
    }
    if (quantity > remainingBoxes(menuItem, deliveryDate)) {
      throw new ApiException(HttpStatus.CONFLICT, "Not enough remaining boxes for this menu item on that day");
    }

    MealOrder order = new MealOrder();
    order.setMenuItem(menuItem);
    order.setCompanyName(request.getCompanyName().trim());
    order.setDeliveryDate(deliveryDate);
    order.setQuantity(quantity);
    order.setUnitPrice(menuItem.getUnitPrice());
    order.setBaseAmount(quantity * menuItem.getUnitPrice());
    order.setStatus(OrderStatus.PENDING);
    return mealOrderRepository.save(order);
  }

  /** Added boxes 1-10 cost 100% of unitPrice; boxes from the 11th cost 90% of unitPrice. */
  public static int calculateAddedFee(int unitPrice, int addedBoxes) {
    if (addedBoxes <= 0) {
      return 0;
    }
    long fullBoxes = Math.min(addedBoxes, FULL_PRICE_ADDED_BOXES);
    long discountedBoxes = Math.max(addedBoxes - FULL_PRICE_ADDED_BOXES, 0);
    long fullAmount = fullBoxes * unitPrice;
    long discountedAmount = (discountedBoxes * unitPrice * 9L + 5L) / 10L;
    return Math.toIntExact(fullAmount + discountedAmount);
  }

  @Transactional(readOnly = true)
  public Map<String, Object> getOrderDetail(Long orderId) {
    MealOrder order = findOrder(orderId);
    List<QuantityChangeLog> history = quantityChangeLogRepository.findByOrderIdOrderByIdAsc(orderId);
    return Map.of("order", order, "history", history);
  }

  @Transactional
  public MealOrder confirmOrder(Long orderId) {
    MealOrder order = findOrder(orderId);
    if (order.getStatus() != OrderStatus.PENDING) {
      throw new ApiException(HttpStatus.CONFLICT, "Only PENDING orders can be confirmed");
    }
    if (order.getDeliveryDate().isBefore(getToday())) {
      throw new ApiException(HttpStatus.CONFLICT, "Cannot confirm an order whose delivery date has passed");
    }
    order.setStatus(OrderStatus.CONFIRMED);
    return mealOrderRepository.save(order);
  }

  @Transactional
  public Map<String, Object> changeQuantity(Long orderId, Integer newQuantity) {
    MealOrder order = findOrder(orderId);
    if (order.getStatus() != OrderStatus.PENDING && order.getStatus() != OrderStatus.CONFIRMED) {
      throw new ApiException(HttpStatus.CONFLICT, "Only PENDING or CONFIRMED orders can increase quantity");
    }
    if (newQuantity == null) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "newQuantity is required");
    }
    int oldQuantity = order.getQuantity();
    if (newQuantity <= oldQuantity) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "newQuantity must be greater than the current quantity");
    }
    int addedBoxes = newQuantity - oldQuantity;
    if (addedBoxes > MAX_ADDED_BOXES) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Each increase can add at most 30 boxes");
    }
    LocalDate today = getToday();
    if (!order.getDeliveryDate().isAfter(today)) {
      throw new ApiException(HttpStatus.CONFLICT, "Cannot increase quantity on or after the delivery date");
    }
    // Self-decided Section 4.3 rule: block increases after kitchen cutoff (TODAY + 1).
    if (!order.getDeliveryDate().isAfter(today.plusDays(1))) {
      throw new ApiException(
          HttpStatus.CONFLICT,
          "Kitchen cutoff has passed for tomorrow's delivery; quantity cannot be increased");
    }
    if (order.getModifyCount() >= MAX_MODIFY_COUNT) {
      throw new ApiException(HttpStatus.CONFLICT, "Maximum quantity increase count (2) reached");
    }
    if (addedBoxes > remainingBoxes(order.getMenuItem(), order.getDeliveryDate())) {
      throw new ApiException(HttpStatus.CONFLICT, "Not enough remaining boxes for this menu item on that day");
    }

    int fee = calculateAddedFee(order.getUnitPrice(), addedBoxes);
    order.setQuantity(newQuantity);
    order.setModifyCount(order.getModifyCount() + 1);
    order.setAddedAmount(order.getAddedAmount() + fee);
    MealOrder saved = mealOrderRepository.save(order);

    QuantityChangeLog log = new QuantityChangeLog();
    log.setOrderId(orderId);
    log.setOldQuantity(oldQuantity);
    log.setNewQuantity(newQuantity);
    log.setAddedBoxes(addedBoxes);
    log.setFee(fee);
    log.setChangedDate(today);
    quantityChangeLogRepository.save(log);

    List<QuantityChangeLog> history = quantityChangeLogRepository.findByOrderIdOrderByIdAsc(orderId);
    return Map.of("order", saved, "fee", fee, "history", history);
  }

  /** Service fee = 5% of provisional rounded up to 1,000, max 150,000, or 0 if late >= 30 mins. */
  public static int calculateServiceFee(int provisionalAmount, int lateMinutes) {
    if (lateMinutes >= LATE_SERVICE_FEE_WAIVER_MINUTES) {
      return 0;
    }
    long thousands = (5L * provisionalAmount + 99_999L) / 100_000L;
    return Math.toIntExact(Math.min(MAX_SERVICE_FEE, thousands * 1_000L));
  }

  /** VAT = 8% * (provisional + serviceFee), rounded to nearest 1,000 with >= 500 rounded up. */
  public static int calculateVatAmount(int provisionalAmount, int serviceFee) {
    long taxable = (long) provisionalAmount + serviceFee;
    long thousands = (8L * taxable + 50_000L) / 100_000L;
    return Math.toIntExact(thousands * 1_000L);
  }

  /** Fill rate (%) = round_half_up(deliveredQuantity * 100 / totalDailyLimit). */
  public static int calculateFillRatePercent(int deliveredQuantity, int totalDailyLimit) {
    if (totalDailyLimit <= 0) {
      return 0;
    }
    return Math.toIntExact((deliveredQuantity * 200L + totalDailyLimit) / (2L * totalDailyLimit));
  }

  @Transactional
  public MealOrder deliverOrder(Long orderId, Integer lateMinutes) {
    MealOrder order = findOrder(orderId);
    int effectiveLateMinutes = lateMinutes != null ? lateMinutes : 0;
    if (effectiveLateMinutes < 0) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "lateMinutes must be a whole number >= 0");
    }
    if (order.getStatus() != OrderStatus.CONFIRMED) {
      throw new ApiException(HttpStatus.CONFLICT, "Only CONFIRMED orders can be delivered");
    }
    LocalDate today = getToday();
    if (!order.getDeliveryDate().equals(today)) {
      throw new ApiException(HttpStatus.CONFLICT, "Orders can only be delivered on their exact delivery date");
    }

    int provisional = Math.toIntExact((long) order.getBaseAmount() + order.getAddedAmount());
    int serviceFee = calculateServiceFee(provisional, effectiveLateMinutes);
    int vatAmount = calculateVatAmount(provisional, serviceFee);
    int totalAmount = Math.toIntExact((long) provisional + serviceFee + vatAmount);

    order.setLateMinutes(effectiveLateMinutes);
    order.setServiceFee(serviceFee);
    order.setVatAmount(vatAmount);
    order.setTotalAmount(totalAmount);
    order.setStatus(OrderStatus.DELIVERED);
    order.setDeliveredDate(today);
    return mealOrderRepository.save(order);
  }

  @Transactional(readOnly = true)
  public DailyReportResponse getDailyReport(String rawDate) {
    LocalDate date = parseStrictDate(rawDate, "date");
    List<MealOrder> deliveredOrders =
        mealOrderRepository.findByDeliveryDateAndStatus(date, OrderStatus.DELIVERED);
    int deliveredOrdersCount = deliveredOrders.size();
    int deliveredQuantity = deliveredOrders.stream().mapToInt(MealOrder::getQuantity).sum();
    long totalRevenue = deliveredOrders.stream().mapToLong(MealOrder::getTotalAmount).sum();
    int totalDailyLimit =
        menuItemRepository.findAllByOrderByIdAsc().stream().mapToInt(MenuItem::getDailyLimit).sum();
    int fillRatePercent = calculateFillRatePercent(deliveredQuantity, totalDailyLimit);
    return new DailyReportResponse(
        date.toString(),
        deliveredOrdersCount,
        deliveredQuantity,
        totalDailyLimit,
        fillRatePercent,
        totalRevenue);
  }
}
