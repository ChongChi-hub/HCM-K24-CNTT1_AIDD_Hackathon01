package com.cateringbox.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cateringbox.dto.CreateOrderRequest;
import com.cateringbox.exception.ApiException;
import com.cateringbox.model.MealOrder;
import com.cateringbox.model.MenuItem;
import com.cateringbox.model.OrderStatus;
import com.cateringbox.repository.MealOrderRepository;
import com.cateringbox.repository.MenuItemRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class MealOrderServiceTest {
  private static final LocalDate TODAY = LocalDate.of(2026, 12, 16);

  private MealOrderRepository mealOrderRepository;
  private MenuItemRepository menuItemRepository;
  private MealOrderService service;

  @BeforeEach
  void setUp() {
    mealOrderRepository = mock(MealOrderRepository.class);
    menuItemRepository = mock(MenuItemRepository.class);
    service = new MealOrderService(mealOrderRepository, menuItemRepository, "2026-12-16");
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
}
