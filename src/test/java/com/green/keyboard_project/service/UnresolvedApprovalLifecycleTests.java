package com.green.keyboard_project.service;

import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.entity.Order;
import com.green.keyboard_project.entity.OrderItem;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.exceptions.ResourceConflictException;
import com.green.keyboard_project.repository.CategoryRepository;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.repository.orders.OrderItemRepository;
import com.green.keyboard_project.repository.orders.OrderRepository;
import com.green.keyboard_project.service.email.ResendEmailService;
import com.green.keyboard_project.service.payment.TossOrderConfirmClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.green.keyboard_project.entity.Order.OrderStatusType.CANCELLED;
import static com.green.keyboard_project.entity.Order.OrderStatusType.PENDING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.config.import=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "toss.payments.test.enabled=false",
        "keyboard-shop.seed-test-users=false"
})
class UnresolvedApprovalLifecycleTests {

    private static final int AMOUNT = 10_000;

    @Autowired OrderService service;
    @Autowired OrderRepository orders;
    @Autowired OrderItemRepository items;
    @Autowired ProductRepository products;
    @Autowired CategoryRepository categories;
    @Autowired UserRepository users;

    @MockitoBean TossOrderConfirmClient pg;
    @MockitoBean ResendEmailService mail;

    private final AtomicReference<Instant> currentInstant =
            new AtomicReference<>(Instant.parse("2026-12-09T00:00:00Z"));

    @BeforeEach
    void resetClock() {
        currentInstant.set(Instant.parse("2026-12-09T00:00:00Z"));
    }

    @AfterEach
    void restoreDefaultTracker() {
        service.clearUnresolvedApprovalsForTest();
        service.configureUnresolvedApprovalTracker(Clock.systemUTC(), Duration.ofHours(24), OrderService.MAX_UNRESOLVED_APPROVALS);
    }

    private void useTestClock(int maxEntries) {
        Clock mutableClock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return currentInstant.get();
            }
        };
        service.configureUnresolvedApprovalTracker(mutableClock, Duration.ofHours(24), maxEntries);
    }

    @Test
    void expiresUnresolvedApprovalOnlyAfterPgConfirmsNotPaid() {
        useTestClock(OrderService.MAX_UNRESOLVED_APPROVALS);
        Order expired = createPendingOrder(LocalDateTime.now().minusMinutes(31));
        String key = "key-" + expired.getOrderNumber();

        when(pg.confirmPayment(key, expired.getOrderNumber(), AMOUNT))
                .thenThrow(new TossOrderConfirmClient.UncertainApproval(false));
        when(pg.lookupCompletedPayment(key, expired.getOrderNumber(), AMOUNT))
                .thenThrow(new TossOrderConfirmClient.UncertainApproval(false));

        assertThatThrownBy(() -> service.completePayment(expired.getUser().getUserId(), expired.getOrderNumber(), key, AMOUNT))
                .isInstanceOf(ResourceConflictException.class);
        assertThat(service.unresolvedApprovalCount()).isEqualTo(1);

        // 24시간 지나도 PG가 NOT_PAID로 확인해 주기 전까지는 삭제하지 않으며, NOT_PAID 확인 시에만 정리된다
        when(pg.inspectPaymentStatus(key, expired.getOrderNumber(), AMOUNT))
                .thenReturn(TossOrderConfirmClient.LookupOutcome.NOT_PAID);

        currentInstant.set(currentInstant.get().plus(Duration.ofHours(25)));
        service.cancelExpiredPendingOrders();

        assertThat(orders.findById(expired.getOrderId())).isEmpty();
        assertThat(service.unresolvedApprovalCount()).isZero();
        verify(pg).inspectPaymentStatus(key, expired.getOrderNumber(), AMOUNT);
    }

    @ParameterizedTest
    @EnumSource(value = TossOrderConfirmClient.LookupOutcome.class, names = {"PAID", "UNCERTAIN"})
    void keepsProtectionAndBlocksCancellationAfterTtlWhenPgIsPaidOrStillUncertain(
            TossOrderConfirmClient.LookupOutcome outcome
    ) {
        useTestClock(OrderService.MAX_UNRESOLVED_APPROVALS);
        Order expired = createPendingOrder(LocalDateTime.now().minusMinutes(31));
        String key = "key-" + expired.getOrderNumber();
        service.recordUnresolvedApproval(expired.getOrderNumber(), key, false);

        when(pg.inspectPaymentStatus(key, expired.getOrderNumber(), AMOUNT)).thenReturn(outcome);

        currentInstant.set(currentInstant.get().plus(Duration.ofHours(25)));
        service.cancelExpiredPendingOrders();

        assertThat(orders.findById(expired.getOrderId())).isPresent();
        assertThat(service.unresolvedApprovalCount()).isEqualTo(1);
        assertThatThrownBy(() -> service.failPayment(expired.getUser().getUserId(), expired.getOrderNumber(), "USER_CANCEL", "취소"))
                .isInstanceOf(ResourceConflictException.class);
    }

    @Test
    void unlocksFailPaymentAfterTtlWhenPgConfirmsNotPaid() {
        useTestClock(OrderService.MAX_UNRESOLVED_APPROVALS);
        Order order = createPendingOrder(LocalDateTime.now());
        String key = "key-" + order.getOrderNumber();
        service.recordUnresolvedApproval(order.getOrderNumber(), key, true);

        when(pg.inspectPaymentStatus(key, order.getOrderNumber(), AMOUNT))
                .thenReturn(TossOrderConfirmClient.LookupOutcome.NOT_PAID);

        currentInstant.set(currentInstant.get().plus(Duration.ofHours(25)));
        service.failPayment(order.getUser().getUserId(), order.getOrderNumber(), "USER_CANCEL", "미결제 확인 후 취소");

        assertThat(orders.findById(order.getOrderId())).isEmpty();
        assertThat(service.unresolvedApprovalCount()).isZero();
    }

    @Test
    void prunesStaleEntryWhenOrderReachedTerminalState() {
        useTestClock(OrderService.MAX_UNRESOLVED_APPROVALS);
        Order order = createPendingOrder(LocalDateTime.now());
        service.recordUnresolvedApproval(order.getOrderNumber(), "key-" + order.getOrderNumber(), true);

        order.setOrderStatus(CANCELLED);
        orders.saveAndFlush(order);

        service.pruneUnresolvedApprovals();
        assertThat(service.unresolvedApprovalCount()).isZero();
    }

    @Test
    void doesNotEvictLiveUnresolvedApprovalsWhenCapacityIsReachedAndBlocksNewConfirmBeforePgCall() {
        useTestClock(2);
        Order first = createPendingOrder(LocalDateTime.now());
        Order second = createPendingOrder(LocalDateTime.now());
        Order third = createPendingOrder(LocalDateTime.now());

        service.recordUnresolvedApproval(first.getOrderNumber(), "key-" + first.getOrderNumber(), false);
        service.recordUnresolvedApproval(second.getOrderNumber(), "key-" + second.getOrderNumber(), false);
        assertThat(service.unresolvedApprovalCount()).isEqualTo(2);

        String thirdKey = "key-" + third.getOrderNumber();
        assertThatThrownBy(() -> service.completePayment(third.getUser().getUserId(), third.getOrderNumber(), thirdKey, AMOUNT))
                .isInstanceOf(ResourceConflictException.class);

        verify(pg, never()).confirmPayment(thirdKey, third.getOrderNumber(), AMOUNT);
        assertThat(service.unresolvedApprovalCount()).isEqualTo(2);
        assertThatThrownBy(() -> service.failPayment(first.getUser().getUserId(), first.getOrderNumber(), "USER_CANCEL", "취소"))
                .isInstanceOf(ResourceConflictException.class);
        assertThatThrownBy(() -> service.failPayment(second.getUser().getUserId(), second.getOrderNumber(), "USER_CANCEL", "취소"))
                .isInstanceOf(ResourceConflictException.class);
    }

    private Order createPendingOrder(LocalDateTime createdAt) {
        var category = new Category();
        category.setCategoryId("cat-" + UUID.randomUUID());
        category.setName("미확정 테스트 분류");
        var product = new Product();
        product.setCategory(categories.saveAndFlush(category));
        product.setName("미확정 테스트 상품");
        product.setActive(true);
        product.setStockQuantity(5);
        product.setBasePrice(AMOUNT);
        product.setCreatedAt(LocalDateTime.now());
        product.setUpdatedAt(product.getCreatedAt());
        product = products.saveAndFlush(product);

        var user = new User();
        user.setEmail("unres-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test");
        user.setName("미확정 테스트 회원");
        user.setPassword("unused");
        user.setRole(User.RoleType.USER);
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(user.getCreatedAt());
        user = users.saveAndFlush(user);

        var order = new Order();
        order.setOrderNumber("ORD-" + UUID.randomUUID().toString().substring(0, 22));
        order.setUser(user);
        order.setOrdererName(user.getName());
        order.setOrdererEmail(user.getEmail());
        order.setOrdererPhone("01000000000");
        order.setPostalCode("00000");
        order.setRoadAddress("테스트 주소");
        order.setDetailAddress("상세");
        order.setOrderStatus(PENDING);
        order.setTotalProductAmount(AMOUNT);
        order.setFinalPayAmount(AMOUNT);
        order.setCreatedAt(createdAt);
        order = orders.saveAndFlush(order);

        var item = new OrderItem();
        item.setOrder(order);
        item.setProduct(product);
        item.setQuantity(1);
        item.setProductNameSnapshot(product.getName());
        item.setOrderedPrice(AMOUNT);
        items.saveAndFlush(item);
        return order;
    }
}
