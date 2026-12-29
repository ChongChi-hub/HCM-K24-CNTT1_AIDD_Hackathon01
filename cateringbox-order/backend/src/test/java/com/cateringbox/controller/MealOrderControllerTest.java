package com.cateringbox.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cateringbox.exception.ApiException;
import com.cateringbox.exception.GlobalExceptionHandler;
import com.cateringbox.model.MealOrder;
import com.cateringbox.model.OrderStatus;
import com.cateringbox.service.MealOrderService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(MealOrderController.class)
@Import(GlobalExceptionHandler.class)
class MealOrderControllerTest {
  @Autowired
  private MockMvc mockMvc;

  @MockBean
  private MealOrderService mealOrderService;

  @Test
  void getOrders_passesStatusAndDateParams() throws Exception {
    MealOrder o = new MealOrder();
    o.setId(5L);
    o.setStatus(OrderStatus.PENDING);
    when(mealOrderService.listOrders("PENDING", "2026-12-18")).thenReturn(List.of(o));

    mockMvc.perform(get("/api/orders").param("status", "PENDING").param("date", "2026-12-18"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.orders[0].id").value(5));
  }

  @Test
  void postConfirm_returnsConfirmedOrderOrErrorJson() throws Exception {
    MealOrder confirmed = new MealOrder();
    confirmed.setId(2L);
    confirmed.setStatus(OrderStatus.CONFIRMED);
    when(mealOrderService.confirmOrder(2L)).thenReturn(confirmed);
    when(mealOrderService.confirmOrder(999L))
        .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "Order not found"));

    mockMvc.perform(post("/api/orders/2/confirm"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.order.status").value("CONFIRMED"));

    mockMvc.perform(post("/api/orders/999/confirm"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.error").value("Order not found"));
  }

  @Test
  void postOrders_rejectsFractionalQuantityWithBadRequest() throws Exception {
    mockMvc.perform(post("/api/orders")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"menuItemId\":1,\"companyName\":\"ABC\",\"deliveryDate\":\"2026-12-20\",\"quantity\":10.5}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").exists());
  }

  @Test
  void postQuantity_rejectsFractionalNewQuantityWithBadRequest() throws Exception {
    mockMvc.perform(post("/api/orders/5/quantity")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"newQuantity\":45.5}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error").exists());
  }
}
