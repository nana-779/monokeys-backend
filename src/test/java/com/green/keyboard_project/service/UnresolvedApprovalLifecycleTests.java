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
        service.configureUnresolvedApprovalTracker(
                Clock.fixed(currentInstant.get().plus(Duration.ofDays(365)), ZoneOffset.UTC),
                Duration.ofHours(24)
        );
        service.pruneUnresolvedApprovals();
        service.configureUnresolvedApprovalTracker(Clock.systemUTC(), Duration.ofHours(24));
    }

    private void useTestClock() {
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
        service.configureUnresolvedApprovalTracker(mutableClock, Duration.ofHours(24));
    }

    @Test
    void expiresAbandonedUnresolvedApprovalAfterTtlAndUnlocksOrder() {
        useTestClock();
        Order expired = createExpiredPendingOrder();
        String key = "key-" + expired.getOrderNumber();

        when(pg.confirmPayment(key, expired.getOrderNumber(), AMOUNT))
                .thenThrow(new TossOrderConfirmClient.UncertainApproval(false));
        when(pg.lookupCompletedPayment(key, expired.getOrderNumber(), AMOUNT))
                .thenThrow(new TossOrderConfirmClient.UncertainApproval(false));

        assertThatThrownBy(() -> service.completePayment(expired.getUser().getUserId(), expired.getOrderNumber(), key, AMOUNT))
                .isInstanceOf(ResourceConflictException.class);
        assertThat(service.unresolvedApprovalCount()).isPositive();

        // TTL(24시간) 이내에는 기존 보호 정책 유지
        service.cancelExpiredPendingOrders();
        assertThat(orders.findById(expired.getOrderId())).isPresent();
        assertThatThrownBy(() -> service.failPayment(expired.getUser().getUserId(), expired.getOrderNumber(), "USER_CANCEL", "취소"))
                .isInstanceOf(ResourceConflictException.class);

        // 24시간이 지나면 메모리에서 정리되고 방치된 만료 주문도 잠금이 풀려 정리된다
        currentInstant.set(currentInstant.get().plus(Duration.ofHours(25)));
        service.cancelExpiredPendingOrders();

        assertThat(orders.findById(expired.getOrderId())).isEmpty();
        assertThat(service.unresolvedApprovalCount()).isZero();
    }

    @Test
    void unlocksFailPaymentAfterTtlExpires() {
        useTestClock();
        Order order = createPendingOrder(LocalDateTime.now());
        service.recordUnresolvedApproval(order.getOrderNumber(), "key-" + order.getOrderNumber(), true);

        currentInstant.set(currentInstant.get().plus(Duration.ofHours(25)));
        service.failPayment(order.getUser().getUserId(), order.getOrderNumber(), "USER_CANCEL", "시간 만료 후 취소");

        assertThat(orders.findById(order.getOrderId())).isEmpty();
    }

    @Test
    void prunesStaleEntryWhenOrderReachedTerminalState() {
        useTestClock();
        Order order = createPendingOrder(LocalDateTime.now());
        service.recordUnresolvedApproval(order.getOrderNumber(), "key-" + order.getOrderNumber(), true);

        order.setOrderStatus(CANCELLED);
        orders.saveAndFlush(order);

        service.pruneUnresolvedApprovals();
        assertThat(service.unresolvedApprovalCount()).isZero();
    }

    @Test
    void capsUnresolvedApprovalsAtMaximumSize() {
        useTestClock();
        int extra = 20;
        for (int i = 0; i < OrderService.MAX_UNRESOLVED_APPROVALS + extra; i++) {
            currentInstant.set(currentInstant.get().plusSeconds(1));
            service.recordUnresolvedApproval("ORD-CAP-" + i, "key-" + i, false);
        }
        assertThat(service.unresolvedApprovalCount()).isEqualTo(OrderService.MAX_UNRESOLVED_APPROVALS);
    }

    private Order createExpiredPendingOrder() {
        return createPendingOrder(LocalDateTime.now().minusMinutes(31));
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
