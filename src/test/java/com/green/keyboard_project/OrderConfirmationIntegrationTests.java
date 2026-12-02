package com.green.keyboard_project;

import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.entity.Order;
import com.green.keyboard_project.entity.OrderDelivery;
import com.green.keyboard_project.entity.OrderItem;
import com.green.keyboard_project.entity.Payment;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.entity.Refund;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.repository.CategoryRepository;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.RefundRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.repository.orders.OrderDeliveryRepository;
import com.green.keyboard_project.repository.orders.OrderItemRepository;
import com.green.keyboard_project.repository.orders.OrderRepository;
import com.green.keyboard_project.repository.payment.PaymentRepository;
import com.green.keyboard_project.security.AuthCookieFactory;
import com.green.keyboard_project.security.JwtTokenProvider;
import com.green.keyboard_project.exceptions.InvalidStateException;
import com.green.keyboard_project.exceptions.PaymentConfirmationException;
import com.green.keyboard_project.service.OrderService;
import com.green.keyboard_project.service.email.ResendEmailService;
import com.green.keyboard_project.service.payment.OrderCancellationStore;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:order_confirm_test;MODE=MySQL;DB_CLOSE_DELAY=-1;NON_KEYWORDS=VALUE",
        "spring.config.import="
})
class OrderConfirmationIntegrationTests {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 12, 0);

    @Autowired WebApplicationContext context;
    @Autowired JwtTokenProvider jwt;
    @Autowired UserRepository users;
    @Autowired CategoryRepository categories;
    @Autowired ProductRepository products;
    @Autowired OrderRepository orders;
    @Autowired OrderItemRepository orderItems;
    @Autowired OrderDeliveryRepository deliveries;
    @Autowired PaymentRepository payments;
    @Autowired RefundRepository refunds;
    @Autowired OrderService orderService;
    @Autowired OrderCancellationStore cancellationStore;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean ResendEmailService mail;

    private MockMvc mvc;
    private Category category;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class)).defaultRequest(CsrfTestSupport.withCsrf())
                .build();
        category = categories.findAll().stream().findFirst().orElseGet(() -> {
            Category c = new Category();
            c.setCategoryId("housing");
            c.setName("하우징");
            c.setDisplayOrder(1);
            return categories.saveAndFlush(c);
        });
    }

    @Test
    void receiptConfirmLeavesOrderStatusOrderedUntilExplicitConfirmAndThenBlocksReturns() throws Exception {
        OrderFixture f = createPaidOrderFixture(OrderDelivery.DeliveryStatusType.SHIPPING, null);
        Cookie ownerCookie = authCookie(f.owner());

        // 1단계: 수령 확인 호출 -> 배송만 DELIVERED로 바뀌고 주문 상태는 ORDERED 그대로 유지
        mvc.perform(post("/api/orders/me/{orderNumber}/receipt", f.orderNumber()).cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        Order afterReceipt = orders.findByOrderNumber(f.orderNumber()).orElseThrow();
        OrderDelivery delivered = deliveries.findByOrder_OrderId(afterReceipt.getOrderId()).orElseThrow();
        assertThat(afterReceipt.getOrderStatus()).isEqualTo(Order.OrderStatusType.ORDERED);
        assertThat(delivered.getDeliveryStatus()).isEqualTo(OrderDelivery.DeliveryStatusType.DELIVERED);
        assertThat(delivered.getReceiptConfirmedAt()).isNotNull();

        // 수령 확인 직후에는 아직 반품 신청 가능 상태
        mvc.perform(get("/api/payments/orders/{orderNumber}/refund/request", f.orderNumber()).cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availableType").value("RETURN"));

        // 2단계: 구매 확정 호출 -> CONFIRMED 전이 및 반품 신청 차단
        mvc.perform(post("/api/orders/me/{orderNumber}/confirm", f.orderNumber()).cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        Order afterConfirm = orders.findByOrderNumber(f.orderNumber()).orElseThrow();
        assertThat(afterConfirm.getOrderStatus()).isEqualTo(Order.OrderStatusType.CONFIRMED);

        mvc.perform(get("/api/payments/orders/{orderNumber}/refund/request", f.orderNumber()).cookie(ownerCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availableType").doesNotExist());

        mvc.perform(post("/api/payments/orders/{orderNumber}/refund/request", f.orderNumber())
                        .cookie(ownerCookie)
                        .header("Origin", "http://localhost:3000")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"RETURN\",\"reason\":\"구매 확정 후 반품 시도\",\"returnReason\":\"CHANGE_OF_MIND\"}"))
                .andExpect(status().isConflict());

        mvc.perform(post("/api/payments/orders/{orderNumber}/refund/request", f.orderNumber())
                        .cookie(ownerCookie)
                        .header("Origin", "http://localhost:3000")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"CANCELLATION\",\"reason\":\"구매 확정 후 취소 시도\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.code").value("INVALID_PAYMENT_STATE"));
    }

    @Test
    void waitingReturnRereadsOrderAfterPurchaseConfirmationCommits() throws Exception {
        OrderFixture f = createPaidOrderFixture(OrderDelivery.DeliveryStatusType.DELIVERED, NOW);
        assertSecondTransitionLoses(
                () -> orderService.confirmMyOrder(f.owner().getUserId(), f.orderNumber()),
                () -> requestReturn(f), PaymentConfirmationException.class);

        assertThat(orders.findByOrderNumber(f.orderNumber()).orElseThrow().getOrderStatus())
                .isEqualTo(Order.OrderStatusType.CONFIRMED);
        assertThat(refunds.findByPayment_PaymentIdOrderByRequestedAtDesc(f.payment().getPaymentId())).isEmpty();
    }

    @Test
    void waitingPurchaseConfirmationSeesCommittedReturnRequest() throws Exception {
        OrderFixture f = createPaidOrderFixture(OrderDelivery.DeliveryStatusType.DELIVERED, NOW);
        assertSecondTransitionLoses(
                () -> requestReturn(f),
                () -> orderService.confirmMyOrder(f.owner().getUserId(), f.orderNumber()), InvalidStateException.class);

        assertThat(orders.findByOrderNumber(f.orderNumber()).orElseThrow().getOrderStatus())
                .isEqualTo(Order.OrderStatusType.ORDERED);
        assertThat(refunds.findByPayment_PaymentIdOrderByRequestedAtDesc(f.payment().getPaymentId()))
                .extracting(Refund::getStatus).containsExactly(Refund.RefundStatusType.PENDING_APPROVAL);
    }

    private void requestReturn(OrderFixture f) {
        cancellationStore.requestWorkflow(f.orderNumber(), f.owner().getUserId(),
                new OrderCancellationStore.WorkflowRequest(
                        Refund.RequestType.RETURN, "테스트 반품", Refund.ReturnReasonType.CHANGE_OF_MIND,
                        orderItems.findByOrder(f.payment().getOrder()).stream()
                                .map(item -> new OrderCancellationStore.Selection(item.getOrderItemId(), item.getQuantity())).toList()));
    }

    private void assertSecondTransitionLoses(Runnable first, Runnable second, Class<? extends Throwable> error)
            throws Exception {
        var transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var applied = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var winner = pool.submit(() -> transaction.executeWithoutResult(status -> {
                first.run();
                applied.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("commit barrier timed out");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }));
            try {
                assertThat(applied.await(5, TimeUnit.SECONDS)).isTrue();
                var loser = pool.submit(second);
                try {
                    assertThrows(TimeoutException.class, () -> loser.get(150, TimeUnit.MILLISECONDS));
                } finally {
                    release.countDown();
                }
                winner.get(5, TimeUnit.SECONDS);
                assertThatThrownBy(() -> loser.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(error);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void confirmRejectsUnauthenticatedOtherMemberUnreceivedAndAlreadyConfirmed() throws Exception {
        OrderFixture unreceived = createPaidOrderFixture(OrderDelivery.DeliveryStatusType.DELIVERED, null);
        User otherUser = createUser();

        mvc.perform(post("/api/orders/me/{orderNumber}/confirm", unreceived.orderNumber()))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/payments/complete/recover"))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/orders/me/{orderNumber}/confirm", unreceived.orderNumber()).cookie(authCookie(otherUser)))
                .andExpect(status().isNotFound());

        mvc.perform(post("/api/orders/me/{orderNumber}/confirm", unreceived.orderNumber()).cookie(authCookie(unreceived.owner())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        // 수령 확인 후 첫 구매 확정은 성공, 두 번째 재요청은 400 거부
        OrderFixture confirmed = createPaidOrderFixture(OrderDelivery.DeliveryStatusType.DELIVERED, NOW);
        Cookie ownerCookie = authCookie(confirmed.owner());
        mvc.perform(post("/api/orders/me/{orderNumber}/confirm", confirmed.orderNumber()).cookie(ownerCookie))
                .andExpect(status().isOk());
        mvc.perform(post("/api/orders/me/{orderNumber}/confirm", confirmed.orderNumber()).cookie(ownerCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void confirmBlocksActiveOrCompletedRefunds() throws Exception {
        for (Refund.RefundStatusType blockingStatus : new Refund.RefundStatusType[] {
                Refund.RefundStatusType.PENDING_APPROVAL,
                Refund.RefundStatusType.REQUESTED,
                Refund.RefundStatusType.AWAITING_RETURN,
                Refund.RefundStatusType.COMPLETED
        }) {
            OrderFixture f = createPaidOrderFixture(OrderDelivery.DeliveryStatusType.DELIVERED, NOW);
            saveRefund(f.payment(), blockingStatus);

            mvc.perform(post("/api/orders/me/{orderNumber}/confirm", f.orderNumber()).cookie(authCookie(f.owner())))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.success").value(false));

            assertThat(orders.findByOrderNumber(f.orderNumber()).orElseThrow().getOrderStatus())
                    .isEqualTo(Order.OrderStatusType.ORDERED);
        }
    }

    @Test
    void confirmAllowsWithdrawnOrRejectedRefunds() throws Exception {
        for (Refund.RefundStatusType terminalStatus : new Refund.RefundStatusType[] {
                Refund.RefundStatusType.WITHDRAWN,
                Refund.RefundStatusType.REJECTED
        }) {
            OrderFixture f = createPaidOrderFixture(OrderDelivery.DeliveryStatusType.DELIVERED, NOW);
            saveRefund(f.payment(), terminalStatus);

            mvc.perform(post("/api/orders/me/{orderNumber}/confirm", f.orderNumber()).cookie(authCookie(f.owner())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));

            assertThat(orders.findByOrderNumber(f.orderNumber()).orElseThrow().getOrderStatus())
                    .isEqualTo(Order.OrderStatusType.CONFIRMED);
        }
    }

    private OrderFixture createPaidOrderFixture(OrderDelivery.DeliveryStatusType deliveryStatus, LocalDateTime receiptConfirmedAt) {
        User owner = createUser();
        Product product = new Product();
        product.setCategory(category);
        product.setName("테스트 하우징 " + UUID.randomUUID().toString().substring(0, 6));
        product.setDescription("구매 확정 통합 테스트 상품");
        product.setBasePrice(10000);
        product.setStockQuantity(5);
        product.setActive(true);
        product.setDeleted(false);
        product.setCreatedAt(NOW);
        product.setUpdatedAt(NOW);
        product = products.saveAndFlush(product);

        Order order = new Order();
        order.setOrderNumber("ORD-" + UUID.randomUUID().toString().substring(0, 12));
        order.setUser(owner);
        order.setOrdererName(owner.getName());
        order.setOrdererPhone("01012345678");
        order.setOrdererEmail(owner.getEmail());
        order.setPostalCode("04524");
        order.setRoadAddress("서울 세종대로");
        order.setDetailAddress("101호");
        order.setOrderStatus(Order.OrderStatusType.ORDERED);
        order.setTotalProductAmount(10000);
        order.setFinalPayAmount(10000);
        order.setOrderedAt(NOW);
        order.setCreatedAt(NOW);
        order = orders.saveAndFlush(order);

        OrderItem item = new OrderItem();
        item.setOrder(order);
        item.setProduct(product);
        item.setProductNameSnapshot(product.getName());
        item.setOrderedPrice(10000);
        item.setQuantity(1);
        orderItems.saveAndFlush(item);

        Payment payment = new Payment();
        payment.setOrder(order);
        payment.setPaymentMethod(Payment.PaymentMethodType.CARD);
        payment.setPgProvider("TOSS");
        payment.setPgTid("toss-key-" + order.getOrderNumber());
        payment.setPaymentStatus(Payment.PaymentStatusType.PAID);
        payment.setPaidAmount(10000);
        payment.setPaidAt(NOW);
        payment = payments.saveAndFlush(payment);

        OrderDelivery delivery = new OrderDelivery();
        delivery.setOrder(order);
        delivery.setDeliveryStatus(deliveryStatus);
        delivery.setShippedAt(NOW.minusDays(1));
        delivery.setDeliveredAt(deliveryStatus == OrderDelivery.DeliveryStatusType.DELIVERED ? NOW : null);
        delivery.setReceiptConfirmedAt(receiptConfirmedAt);
        deliveries.saveAndFlush(delivery);

        return new OrderFixture(owner, order.getOrderNumber(), payment);
    }

    private User createUser() {
        User user = new User();
        user.setEmail("confirm-" + UUID.randomUUID().toString().substring(0, 10) + "@example.com");
        user.setPassword("unused-password-hash");
        user.setName("구매확정테스터");
        user.setPhoneNumber("01012345678");
        user.setRole(User.RoleType.USER);
        user.setCreatedAt(NOW);
        user.setUpdatedAt(NOW);
        return users.saveAndFlush(user);
    }

    private void saveRefund(Payment payment, Refund.RefundStatusType status) {
        Refund refund = new Refund();
        refund.setPayment(payment);
        refund.setRequestType(Refund.RequestType.RETURN);
        refund.setReturnReasonType(Refund.ReturnReasonType.CHANGE_OF_MIND);
        refund.setAmount(10000);
        refund.setReason("테스트 반품");
        refund.setStatus(status);
        refund.setRequestedAt(NOW);
        refunds.saveAndFlush(refund);
    }

    private Cookie authCookie(User user) {
        return new Cookie(AuthCookieFactory.ACCESS_COOKIE, jwt.createAccessToken(user.getUserId(), user.getRole()));
    }

    private record OrderFixture(User owner, String orderNumber, Payment payment) {}
}
