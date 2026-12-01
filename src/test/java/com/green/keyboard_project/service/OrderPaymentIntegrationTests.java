package com.green.keyboard_project.service;

import com.green.keyboard_project.dto.order.OrderResponse;
import com.green.keyboard_project.entity.*;
import com.green.keyboard_project.exceptions.InvalidStateException;
import com.green.keyboard_project.exceptions.PaymentLockFailure;
import com.green.keyboard_project.exceptions.ResourceConflictException;
import com.green.keyboard_project.exceptions.ResourceNotFoundException;
import com.green.keyboard_project.repository.*;
import com.green.keyboard_project.repository.cart.CartItemRepository;
import com.green.keyboard_project.repository.orders.OrderDeliveryRepository;
import com.green.keyboard_project.repository.orders.OrderItemRepository;
import com.green.keyboard_project.repository.orders.OrderRepository;
import com.green.keyboard_project.repository.payment.PaymentRepository;
import com.green.keyboard_project.service.payment.TossOrderConfirmClient;
import com.green.keyboard_project.service.payment.OrderCancellationStore;
import com.green.keyboard_project.service.payment.TossCancellationGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static com.green.keyboard_project.entity.Order.OrderStatusType.*;
import static com.green.keyboard_project.entity.Payment.PaymentMethodType.*;
import static com.green.keyboard_project.service.payment.TossOrderConfirmClient.ApprovalStatus.*;
import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "spring.config.import=", "spring.jpa.hibernate.ddl-auto=create-drop",
        "toss.payments.test.enabled=false", "keyboard-shop.seed-test-users=false",
        "spring.datasource.hikari.maximum-pool-size=16"
})
class OrderPaymentIntegrationTests {
    private static final String MYSQL_URL = "jdbc:mysql://127.0.0.1:33368/monokeys_stage1_test?allowPublicKeyRetrieval=true&sslMode=DISABLED";
    private static final String H2_URL = "jdbc:h2:mem:monokeys_stage1;MODE=MySQL;DB_CLOSE_DELAY=-1;NON_KEYWORDS=VALUE";
    private static final String MYSQL_PASSWORD = System.getenv("MONOKEYS_STAGE1_MYSQL_PASSWORD");
    private static final String STOCK_SHORTAGE = "상품의 재고가 부족합니다.";
    private static final int AMOUNT = 1000;
    private static final TossOrderConfirmClient.Approval CARD_DONE = new TossOrderConfirmClient.Approval(CARD, DONE);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        // 외부 DB URL은 받지 않습니다. MySQL 검증 시 루프백 전용 계정만 사용합니다.
        if (MYSQL_PASSWORD != null) {
            registry.add("spring.datasource.url", () -> MYSQL_URL);
            registry.add("spring.datasource.username", () -> "stage1");
            registry.add("spring.datasource.password", () -> MYSQL_PASSWORD);
            registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
            registry.add("spring.datasource.hikari.connection-init-sql", () -> "SET SESSION innodb_lock_wait_timeout = 2");
        } else {
            registry.add("spring.datasource.url", () -> H2_URL);
            registry.add("spring.datasource.username", () -> "sa");
            registry.add("spring.datasource.password", () -> "");
            registry.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        }
    }

    @Autowired DataSource dataSource;
    @Autowired OrderService service;
    @Autowired OrderRepository orders;
    @Autowired ProductRepository products;
    @Autowired OrderItemRepository items;
    @Autowired PaymentRepository payments;
    @Autowired CartItemRepository cart;
    @Autowired OrderDeliveryRepository deliveries;
    @Autowired UserRepository users;
    @Autowired CategoryRepository categories;
    @Autowired ManualBuildRepository manualBuilds;
    @Autowired ManualBuildItemRepository manualParts;
    @Autowired AutoBuildRepository autoBuilds;
    @Autowired AutoBuildItemRepository autoParts;
    @Autowired PlatformTransactionManager transactions;
    @Autowired RefundRepository refunds;
    @Autowired OrderCancellationStore cancellations;
    @MockitoBean TossOrderConfirmClient pg;

    @BeforeEach
    void verifyIsolation() throws SQLException {
        try (var connection = dataSource.getConnection()) {
            String url = connection.getMetaData().getURL();
            if (MYSQL_PASSWORD != null) {
                assertThat(url).startsWith("jdbc:mysql://127.0.0.1:33368/monokeys_stage1_test");
                assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("MySQL");
            } else {
                assertThat(url).startsWith("jdbc:h2:mem:monokeys_stage1");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 10})
    void onlyFirstLockHolderCanBuyLastUnit(int customers) throws Exception {
        Product product = product(1);
        List<Order> attempts = new ArrayList<>();
        for (int i = 0; i < customers; i++) attempts.add(orderFor(product));
        var approval = new BlockingApproval();
        when(pg.confirmPayment(anyString(), anyString(), eq(AMOUNT))).thenAnswer(invocation -> approval.await(CARD_DONE));

        try (var pool = Executors.newFixedThreadPool(customers)) {
            var first = pool.submit(() -> complete(attempts.getFirst()));
            List<Future<String>> others = new ArrayList<>();
            try {
                await(approval.entered);
                assertThat(stock(product)).isEqualTo(1);
                var started = new CountDownLatch(customers - 1);
                for (Order order : attempts.subList(1, customers)) {
                    others.add(pool.submit(() -> {
                        started.countDown();
                        try {
                            return complete(order).getOrderStatus();
                        } catch (InvalidStateException failure) {
                            return failure.getMessage();
                        }
                    }));
                }
                await(started);
                assertThrows(TimeoutException.class, () -> others.getFirst().get(150, TimeUnit.MILLISECONDS));
            } finally {
                approval.release.countDown();
            }
            assertThat(first.get(10, TimeUnit.SECONDS).getOrderStatus()).isEqualTo("ORDERED");
            for (var other : others) assertThat(other.get(10, TimeUnit.SECONDS)).isEqualTo(STOCK_SHORTAGE);
        }

        assertThat(stock(product)).isZero();
        assertThat(savedOrder(attempts.getFirst()).getOrderStatus()).isEqualTo(ORDERED);
        assertThat(cartItems(attempts.getFirst())).isEmpty();
        for (Order order : attempts.subList(1, customers)) {
            assertThat(savedOrder(order).getOrderStatus()).isEqualTo(FAILED);
            assertThat(payments.findByOrder_OrderId(order.getOrderId())).isEmpty();
            assertThat(cartItems(order)).hasSize(1);
        }
        verify(pg).confirmPayment(key(attempts.getFirst()), attempts.getFirst().getOrderNumber(), AMOUNT);
        verifyNoMoreInteractions(pg);
    }

    @Test
    void nextCustomerCanPayAfterFirstPgDecline() throws Exception {
        Product product = product(1);
        Order first = orderFor(product);
        Order second = orderFor(product);
        var approval = new BlockingApproval();
        when(pg.confirmPayment(eq(key(first)), anyString(), eq(AMOUNT))).thenAnswer(invocation -> {
            approval.await(null);
            throw new TossOrderConfirmClient.DeclinedApproval();
        });
        when(pg.confirmPayment(eq(key(second)), anyString(), eq(AMOUNT))).thenReturn(CARD_DONE);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var declined = pool.submit(() -> complete(first));
            Future<OrderResponse> paid;
            try {
                await(approval.entered);
                paid = pool.submit(() -> complete(second));
                assertThrows(TimeoutException.class, () -> paid.get(150, TimeUnit.MILLISECONDS));
            } finally {
                approval.release.countDown();
            }
            assertThatThrownBy(() -> declined.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(InvalidStateException.class);
            assertThat(paid.get(10, TimeUnit.SECONDS).getOrderStatus()).isEqualTo("ORDERED");
        }
        assertThat(savedOrder(first).getOrderStatus()).isEqualTo(FAILED);
        assertThat(payments.findByOrder_OrderId(first.getOrderId())).isEmpty();
        assertThat(cartItems(first)).hasSize(1);
        assertThat(stock(product)).isZero();
    }

    @Test
    void serializesConcurrentReplaysAndChecksStoredKeyAndAmount() throws Exception {
        Product product = product(3);
        Order order = orderFor(product);
        var approval = new BlockingApproval();
        when(pg.confirmPayment(anyString(), anyString(), anyInt())).thenAnswer(invocation -> approval.await(CARD_DONE));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> complete(order));
            Future<OrderResponse> repeated;
            try {
                await(approval.entered);
                repeated = pool.submit(() -> complete(order));
                assertThrows(TimeoutException.class, () -> repeated.get(150, TimeUnit.MILLISECONDS));
            } finally {
                approval.release.countDown();
            }
            assertThat(first.get(10, TimeUnit.SECONDS).getOrderStatus()).isEqualTo("ORDERED");
            assertThat(repeated.get(10, TimeUnit.SECONDS).getOrderStatus()).isEqualTo("ORDERED");
        }
        assertThatThrownBy(() -> service.completePayment(userId(order), order.getOrderNumber(), "different", AMOUNT))
                .isInstanceOf(InvalidStateException.class);
        assertThatThrownBy(() -> service.completePayment(userId(order), order.getOrderNumber(), key(order), AMOUNT + 1))
                .isInstanceOf(InvalidStateException.class);
        assertThat(stock(product)).isEqualTo(2);
        verify(pg).confirmPayment(key(order), order.getOrderNumber(), AMOUNT);
        verifyNoMoreInteractions(pg);
    }

    @Test
    void cancellationWaitsForApprovalAndLeavesPaidOrderIntact() throws Exception {
        Order order = orderFor(product(1));
        var approval = new BlockingApproval();
        when(pg.confirmPayment(anyString(), anyString(), anyInt())).thenAnswer(invocation -> approval.await(CARD_DONE));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var paid = pool.submit(() -> complete(order));
            Future<?> cancelled;
            try {
                await(approval.entered);
                cancelled = pool.submit(() -> service.failPayment(userId(order), order.getOrderNumber(), "USER_CANCEL", "fixture"));
                assertThrows(TimeoutException.class, () -> cancelled.get(150, TimeUnit.MILLISECONDS));
            } finally {
                approval.release.countDown();
            }
            paid.get(10, TimeUnit.SECONDS);
            cancelled.get(10, TimeUnit.SECONDS);
        }
        assertThat(savedOrder(order).getOrderStatus()).isEqualTo(ORDERED);
        assertThat(payments.findByOrder_OrderId(order.getOrderId())).isPresent();
    }

    @Test
    void approvalAfterCancellationNeverCallsPg() {
        Product product = product(1);
        Order order = orderFor(product);
        service.failPayment(userId(order), order.getOrderNumber(), "USER_CANCEL", "fixture");
        assertThat(orders.findById(order.getOrderId())).isEmpty();
        assertThat(items.findByOrder(order)).isEmpty();
        assertThatThrownBy(() -> complete(order)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(stock(product)).isEqualTo(1);
        assertThat(cartItems(order)).hasSize(1);
        verifyNoInteractions(pg);
    }

    @Test
    void failureCodeKeepsAnUnpaidOrderAndDoesNotChangeStock() {
        Product product = product(1);
        Order order = orderFor(product);
        service.failPayment(userId(order), order.getOrderNumber(), "CONFIRM_FAILED", "browser timeout");
        assertThat(savedOrder(order).getOrderStatus()).isEqualTo(PENDING);

        service.failPayment(userId(order), order.getOrderNumber(), "PAY_PROCESS_ABORTED", "fixture");

        assertThat(savedOrder(order).getOrderStatus()).isEqualTo(FAILED);
        assertThat(items.findByOrder(order)).hasSize(1);
        assertThat(stock(product)).isEqualTo(1);
        assertThat(cartItems(order)).hasSize(1);
        verifyNoInteractions(pg);
    }

    @Test
    void aggregatesRegularManualAndAutomaticBuildNeedsBeforeCallingPg() {
        Product shared = product(5);
        Product second = product(2);
        Order order = orderFor(shared);
        addBuilds(order, shared, second);
        when(pg.confirmPayment(anyString(), anyString(), anyInt())).thenReturn(CARD_DONE);

        assertThat(complete(order).getOrderStatus()).isEqualTo("ORDERED");
        assertThat(stock(shared)).isZero(); // regular 1 + manual 2 + automatic 2
        assertThat(stock(second)).isZero();

        Product shortStock = product(4);
        Order shortOrder = orderFor(shortStock);
        addBuilds(shortOrder, shortStock, product(2));
        assertThatThrownBy(() -> complete(shortOrder)).hasMessage(STOCK_SHORTAGE);
        assertThat(savedOrder(shortOrder).getOrderStatus()).isEqualTo(FAILED);
        assertThat(stock(shortStock)).isEqualTo(4);
        assertThat(cartItems(shortOrder)).hasSize(1);
        verify(pg).confirmPayment(key(order), order.getOrderNumber(), AMOUNT);
        verifyNoMoreInteractions(pg);
    }

    @Test
    void regularPurchaseAndBuildPurchaseCompeteForTheSameStock() throws Exception {
        Product shared = product(4);
        Product other = product(3);
        Order regular = orderFor(shared);
        Order build = orderFor(other);
        addBuilds(build, shared, other);
        var approval = new BlockingApproval();
        when(pg.confirmPayment(anyString(), anyString(), anyInt())).thenAnswer(invocation -> approval.await(CARD_DONE));

        try (var pool = Executors.newFixedThreadPool(2)) {
            var paid = pool.submit(() -> complete(regular));
            Future<OrderResponse> waiting;
            try {
                await(approval.entered);
                waiting = pool.submit(() -> complete(build));
                assertThrows(TimeoutException.class, () -> waiting.get(150, TimeUnit.MILLISECONDS));
            } finally {
                approval.release.countDown();
            }
            assertThat(paid.get(10, TimeUnit.SECONDS).getOrderStatus()).isEqualTo("ORDERED");
            assertThatThrownBy(() -> waiting.get(10, TimeUnit.SECONDS))
                    .cause().isInstanceOf(InvalidStateException.class).hasMessage(STOCK_SHORTAGE);
        }
        assertThat(savedOrder(build).getOrderStatus()).isEqualTo(FAILED);
        assertThat(stock(shared)).isEqualTo(3);
        assertThat(stock(other)).isEqualTo(3);
        assertThat(cartItems(build)).hasSize(1);
        verify(pg).confirmPayment(key(regular), regular.getOrderNumber(), AMOUNT);
        verifyNoMoreInteractions(pg);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void doesNotOfferInactiveOrSoftDeletedProductsToPg(boolean deleted) {
        Product product = product(1);
        Order order = orderFor(product);
        product.setActive(deleted);
        product.setDeleted(deleted);
        products.saveAndFlush(product);
        assertThatThrownBy(() -> complete(order)).hasMessage("판매 중인 상품이 아닙니다.");
        assertThat(stock(product)).isEqualTo(1);
        assertThat(cartItems(order)).hasSize(1);
        verifyNoInteractions(pg);
    }

    @Test
    void issuedVirtualAccountReservesStockButCannotShipOrApproveAgain() {
        Product product = product(2);
        Order order = orderFor(product);
        when(pg.confirmPayment(anyString(), anyString(), anyInt())).thenReturn(
                new TossOrderConfirmClient.Approval(VIRTUAL_ACCOUNT, WAITING_FOR_DEPOSIT));

        assertThatThrownBy(() -> complete(order)).hasMessageContaining("입금 대기 중입니다.");
        assertThatThrownBy(() -> complete(order)).hasMessageContaining("입금 대기 중입니다.");
        assertThatThrownBy(() -> service.failPayment(userId(order), order.getOrderNumber(), "USER_CANCEL", "fixture"))
                .hasMessageContaining("결제 기록이 있는 주문입니다.");

        Payment payment = payments.findByOrder_OrderId(order.getOrderId()).orElseThrow();
        assertThat(payment.getPaymentMethod()).isEqualTo(VIRTUAL_ACCOUNT);
        assertThat(payment.getPaymentStatus()).isEqualTo(Payment.PaymentStatusType.READY);
        assertThat(payment.getPgTid()).isEqualTo(key(order));
        assertThat(payment.getPaidAt()).isNull();
        assertThat(payment.getPaidAmount()).isZero();
        assertThat(savedOrder(order).getOrderStatus()).isEqualTo(PENDING);
        assertThat(deliveries.findByOrder_OrderId(order.getOrderId())).isEmpty();
        assertThat(cartItems(order)).hasSize(1);
        assertThat(stock(product)).isEqualTo(1);
        verify(pg).confirmPayment(key(order), order.getOrderNumber(), AMOUNT);
        verifyNoMoreInteractions(pg);
    }

    @Test
    void uncertainPgResultDoesNotChangeStockOrLocalRecords() {
        Product product = product(2);
        Order order = orderFor(product);
        when(pg.confirmPayment(anyString(), anyString(), anyInt()))
                .thenThrow(new TossOrderConfirmClient.UncertainApproval(false));
        when(pg.lookupCompletedPayment(key(order), order.getOrderNumber(), AMOUNT))
                .thenThrow(new TossOrderConfirmClient.UncertainApproval(false));
        assertThatThrownBy(() -> complete(order)).isInstanceOf(ResourceConflictException.class);
        assertThat(savedOrder(order).getOrderStatus()).isEqualTo(PENDING);
        assertThat(stock(product)).isEqualTo(2);
        assertThat(cartItems(order)).hasSize(1);
        assertThat(payments.findByOrder_OrderId(order.getOrderId())).isEmpty();
        verify(pg).confirmPayment(key(order), order.getOrderNumber(), AMOUNT);
        verify(pg).lookupCompletedPayment(key(order), order.getOrderNumber(), AMOUNT);
        verifyNoMoreInteractions(pg);
    }

    @Test
    void failureAtCommitRollsBackLocalWritesWithoutCallingPgAgain() {
        Product product = product(2);
        Order order = orderFor(product);
        when(pg.confirmPayment(anyString(), anyString(), anyInt())).thenReturn(CARD_DONE);
        var transaction = new TransactionTemplate(transactions);

        assertThatThrownBy(() -> transaction.executeWithoutResult(ignored -> {
            complete(order);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    throw new IllegalStateException("simulated commit failure");
                }
            });
        })).hasMessage("simulated commit failure");

        assertThat(stock(product)).isEqualTo(2);
        assertThat(savedOrder(order).getOrderStatus()).isEqualTo(PENDING);
        assertThat(payments.findByOrder_OrderId(order.getOrderId())).isEmpty();
        assertThat(deliveries.findByOrder_OrderId(order.getOrderId())).isEmpty();
        assertThat(cartItems(order)).hasSize(1);
        verify(pg).confirmPayment(key(order), order.getOrderNumber(), AMOUNT);
        verifyNoMoreInteractions(pg);
    }

    @Test
    void confirmedCancellationRestoresSharedStockOnceEvenWhenCompletionRaces() throws Exception {
        Product shared = product(5);
        Product second = product(2);
        Order order = orderFor(shared);
        addBuilds(order, shared, second);
        when(pg.confirmPayment(anyString(), anyString(), anyInt())).thenReturn(CARD_DONE);
        complete(order);
        Refund request = cancellationRequest(order);
        assertThat(stock(shared)).isZero();

        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            Callable<Void> finish = () -> {
                await(start);
                completeCancellation(request);
                return null;
            };
            var first = pool.submit(finish);
            var secondCompletion = pool.submit(finish);
            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            secondCompletion.get(10, TimeUnit.SECONDS);
        }
        assertThat(stock(shared)).isEqualTo(5);
        assertThat(stock(second)).isEqualTo(2);
        assertThat(savedOrder(order).getOrderStatus()).isEqualTo(CANCELLED);
    }

    @Test
    void failedStockRestoreCanBeCompletedOnceUsingSameConfirmedCancellation() {
        Product product = product(1);
        Order order = orderFor(product);
        when(pg.confirmPayment(anyString(), anyString(), anyInt())).thenReturn(CARD_DONE);
        complete(order);
        Refund request = cancellationRequest(order);
        OrderItem line = items.findByOrder(order).getFirst();
        line.setQuantity(0);
        items.saveAndFlush(line);

        assertThatThrownBy(() -> completeCancellation(request)).isInstanceOf(InvalidStateException.class);
        assertThat(refunds.findById(request.getRefundId()).orElseThrow().getStatus()).isEqualTo(Refund.RefundStatusType.REQUESTED);
        assertThat(savedOrder(order).getOrderStatus()).isEqualTo(ORDERED);
        assertThat(stock(product)).isZero();
        line.setQuantity(1);
        items.saveAndFlush(line);
        completeCancellation(request);
        completeCancellation(request);
        assertThat(stock(product)).isEqualTo(1);
    }

    @Test
    void approvalAndRefundSerializeOnSharedProduct() throws Exception {
        Product product = product(2);
        Order original = orderFor(product);
        Order next = orderFor(product);
        when(pg.confirmPayment(eq(key(original)), anyString(), anyInt())).thenReturn(CARD_DONE);
        complete(original);
        Refund request = cancellationRequest(original);
        var approval = new BlockingApproval();
        when(pg.confirmPayment(eq(key(next)), anyString(), anyInt())).thenAnswer(invocation -> approval.await(CARD_DONE));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var paying = pool.submit(() -> complete(next));
            Future<?> restoring;
            try {
                await(approval.entered);
                restoring = pool.submit(() -> completeCancellation(request));
                assertThrows(TimeoutException.class, () -> restoring.get(150, TimeUnit.MILLISECONDS));
            } finally {
                approval.release.countDown();
            }
            paying.get(10, TimeUnit.SECONDS);
            restoring.get(10, TimeUnit.SECONDS);
        }
        assertThat(stock(product)).isEqualTo(1);
        assertThat(savedOrder(original).getOrderStatus()).isEqualTo(CANCELLED);
        assertThat(savedOrder(next).getOrderStatus()).isEqualTo(ORDERED);
    }

    @Test
    void uncertainApprovalIsRecoveredByLookupWithoutReapproval() {
        Product product = product(2);
        Order order = orderFor(product);
        when(pg.confirmPayment(key(order), order.getOrderNumber(), AMOUNT))
                .thenThrow(new TossOrderConfirmClient.UncertainApproval(false));
        when(pg.lookupCompletedPayment(key(order), order.getOrderNumber(), AMOUNT)).thenReturn(CARD_DONE);
        assertThat(complete(order).getOrderStatus()).isEqualTo("ORDERED");
        assertThat(complete(order).getOrderStatus()).isEqualTo("ORDERED");
        assertThat(stock(product)).isEqualTo(1);
        verify(pg).confirmPayment(key(order), order.getOrderNumber(), AMOUNT);
        verify(pg).lookupCompletedPayment(key(order), order.getOrderNumber(), AMOUNT);
        verifyNoMoreInteractions(pg);
    }

    @Test
    void unresolvedLookupBlocksCancellationAndNextRequestUsesOnlyLookup() {
        Product product = product(1);
        Order order = orderFor(product);
        when(pg.confirmPayment(key(order), order.getOrderNumber(), AMOUNT))
                .thenThrow(new TossOrderConfirmClient.UncertainApproval(false));
        when(pg.lookupCompletedPayment(key(order), order.getOrderNumber(), AMOUNT))
                .thenThrow(new TossOrderConfirmClient.UncertainApproval(false)).thenReturn(CARD_DONE);
        assertThatThrownBy(() -> complete(order)).isInstanceOf(ResourceConflictException.class);
        assertThatThrownBy(() -> service.failPayment(userId(order), order.getOrderNumber(), "USER_CANCEL", "fixture"))
                .isInstanceOf(ResourceConflictException.class);
        assertThat(stock(product)).isEqualTo(1);
        assertThat(complete(order).getOrderStatus()).isEqualTo("ORDERED");
        verify(pg).confirmPayment(key(order), order.getOrderNumber(), AMOUNT);
        verify(pg, times(2)).lookupCompletedPayment(key(order), order.getOrderNumber(), AMOUNT);
    }

    @Test
    void lookupOnlyWithInsufficientStockLeavesOrderForReview() {
        Product product = product(0);
        Order order = orderFor(product);
        when(pg.lookupCompletedPayment(key(order), order.getOrderNumber(), AMOUNT)).thenReturn(CARD_DONE);
        assertThatThrownBy(() -> service.recoverPayment(userId(order), order.getOrderNumber(), key(order), AMOUNT))
                .isInstanceOf(ResourceConflictException.class).hasMessageContaining("관리자");
        assertThat(savedOrder(order).getOrderStatus()).isEqualTo(PENDING);
        assertThat(payments.findByOrder_OrderId(order.getOrderId())).isEmpty();
        verify(pg, never()).confirmPayment(anyString(), anyString(), anyInt());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void approvalCommitFailureAttemptsOnlyLookupRecovery(boolean lookupSucceeds) {
        Product product = product(1);
        Order order = orderFor(product);
        when(pg.confirmPayment(anyString(), anyString(), anyInt())).thenAnswer(invocation -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    throw new org.springframework.dao.PessimisticLockingFailureException("simulated deadlock");
                }
            });
            return CARD_DONE;
        });
        var lookup = when(pg.lookupCompletedPayment(key(order), order.getOrderNumber(), AMOUNT));
        if (lookupSucceeds) {
            lookup.thenReturn(CARD_DONE);
            assertThat(complete(order).getOrderStatus()).isEqualTo("ORDERED");
            assertThat(stock(product)).isZero();
        } else {
            lookup.thenThrow(new TossOrderConfirmClient.UncertainApproval(false));
            assertThatThrownBy(() -> complete(order)).isInstanceOf(ResourceConflictException.class)
                    .hasMessageContaining("관리자");
            assertThat(stock(product)).isEqualTo(1);
            assertThat(savedOrder(order).getOrderStatus()).isEqualTo(PENDING);
        }
        verify(pg).confirmPayment(key(order), order.getOrderNumber(), AMOUNT);
        verify(pg).lookupCompletedPayment(key(order), order.getOrderNumber(), AMOUNT);
        verifyNoMoreInteractions(pg);
    }

    @Test
    void confirmedDeclineLeavesFailedOrderAndDoesNotBlockPendingOrderExpiry() {
        Product product = product(2);
        Order declined = expire(orderFor(product));
        Order unpaid = expire(orderFor(product));
        when(pg.confirmPayment(key(declined), declined.getOrderNumber(), AMOUNT))
                .thenThrow(new TossOrderConfirmClient.DeclinedApproval());

        assertThatThrownBy(() -> complete(declined)).isInstanceOf(InvalidStateException.class)
                .hasMessage("토스 결제 승인이 거절되었습니다.");
        assertThatThrownBy(() -> complete(declined)).isInstanceOf(InvalidStateException.class)
                .hasMessage("이미 결제에 실패한 주문입니다.");

        service.cancelExpiredPendingOrders();

        assertThat(savedOrder(declined).getOrderStatus()).isEqualTo(FAILED);
        assertThat(orders.findById(unpaid.getOrderId())).isEmpty();
        assertThat(payments.findByOrder_OrderId(declined.getOrderId())).isEmpty();
        assertThat(cartItems(declined)).hasSize(1);
        assertThat(stock(product)).isEqualTo(2);
        verify(pg).confirmPayment(key(declined), declined.getOrderNumber(), AMOUNT);
        verifyNoMoreInteractions(pg);
    }

    @Test
    void automaticCancellationOnlyDeletesExpiredUnpaidOrdersAndCanRunTwice() {
        Product product = product(3);
        Order expired = expire(orderFor(product));
        Order recent = orderFor(product);
        Order paid = expire(orderFor(product));
        when(pg.confirmPayment(key(paid), paid.getOrderNumber(), AMOUNT)).thenReturn(CARD_DONE);
        complete(paid);
        clearInvocations(pg);

        service.cancelExpiredPendingOrders();
        service.cancelExpiredPendingOrders();

        assertThat(orders.findById(expired.getOrderId())).isEmpty();
        assertThat(items.findByOrder(expired)).isEmpty();
        assertThat(savedOrder(recent).getOrderStatus()).isEqualTo(PENDING);
        assertThat(savedOrder(paid).getOrderStatus()).isEqualTo(ORDERED);
        assertThat(payments.findByOrder_OrderId(paid.getOrderId())).isPresent();
        assertThat(cartItems(expired)).hasSize(1);
        assertThat(stock(product)).isEqualTo(2);
        verifyNoInteractions(pg);
    }

    @Test
    void automaticCancellationLeavesIssuedVirtualAccountsAndUnresolvedApprovalsPending() {
        Product product = product(3);
        Order issued = expire(orderFor(product));
        Order unresolved = expire(orderFor(product));
        when(pg.confirmPayment(key(issued), issued.getOrderNumber(), AMOUNT)).thenReturn(
                new TossOrderConfirmClient.Approval(VIRTUAL_ACCOUNT, WAITING_FOR_DEPOSIT));
        when(pg.confirmPayment(key(unresolved), unresolved.getOrderNumber(), AMOUNT))
                .thenThrow(new TossOrderConfirmClient.UncertainApproval(false));
        when(pg.lookupCompletedPayment(key(unresolved), unresolved.getOrderNumber(), AMOUNT))
                .thenThrow(new TossOrderConfirmClient.UncertainApproval(false));
        assertThatThrownBy(() -> complete(issued)).hasMessageContaining("입금 대기");
        assertThatThrownBy(() -> complete(unresolved)).isInstanceOf(ResourceConflictException.class);
        clearInvocations(pg);

        service.cancelExpiredPendingOrders();

        assertThat(savedOrder(issued).getOrderStatus()).isEqualTo(PENDING);
        assertThat(payments.findByOrder_OrderId(issued.getOrderId()).orElseThrow().getPaymentStatus())
                .isEqualTo(Payment.PaymentStatusType.READY);
        assertThat(savedOrder(unresolved).getOrderStatus()).isEqualTo(PENDING);
        assertThat(payments.findByOrder_OrderId(unresolved.getOrderId())).isEmpty();
        assertThat(stock(product)).isEqualTo(2);
        verifyNoInteractions(pg);
    }

    @Test
    void automaticCancellationWaitsForApprovalAndRechecksLatestOrderState() throws Exception {
        Product product = product(1);
        Order order = expire(orderFor(product));
        var approval = new BlockingApproval();
        when(pg.confirmPayment(key(order), order.getOrderNumber(), AMOUNT))
                .thenAnswer(invocation -> approval.await(CARD_DONE));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var paying = pool.submit(() -> complete(order));
            Future<?> sweeping;
            try {
                await(approval.entered);
                sweeping = pool.submit(service::cancelExpiredPendingOrders);
                assertThrows(TimeoutException.class, () -> sweeping.get(150, TimeUnit.MILLISECONDS));
            } finally {
                approval.release.countDown();
            }
            paying.get(10, TimeUnit.SECONDS);
            sweeping.get(10, TimeUnit.SECONDS);
        }
        assertThat(savedOrder(order).getOrderStatus()).isEqualTo(ORDERED);
        assertThat(stock(product)).isZero();
        verify(pg).confirmPayment(key(order), order.getOrderNumber(), AMOUNT);
        verifyNoMoreInteractions(pg);
    }

    @Test
    void automaticCancellationSkipsTimedOutOrderAndCommitsNextCandidate() throws Exception {
        Product product = product(1);
        Order blocked = expire(orderFor(product));
        Order next = expire(orderFor(product));
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var holder = pool.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                orders.findByOrderIdForUpdate(blocked.getOrderId()).orElseThrow();
                locked.countDown();
                try {
                    await(release);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
            }));
            try {
                await(locked);
                service.cancelExpiredPendingOrders();
                assertThat(savedOrder(blocked).getOrderStatus()).isEqualTo(PENDING);
                assertThat(orders.findById(next.getOrderId())).isEmpty();
            } finally {
                release.countDown();
            }
            holder.get(10, TimeUnit.SECONDS);
        }
        service.cancelExpiredPendingOrders();
        assertThat(orders.findById(blocked.getOrderId())).isEmpty();
        assertThat(stock(product)).isEqualTo(1);
        verifyNoInteractions(pg);
    }

    private Order expire(Order order) {
        order.setCreatedAt(LocalDateTime.now().minusMinutes(31));
        return orders.saveAndFlush(order);
    }

    @Test
    void productLockTimeoutIsRetryableAndDoesNotCallPgOrCancelOrder() throws Exception {
        Product product = product(1);
        Order order = orderFor(product);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var holder = pool.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                products.findByProductIdForUpdate(product.getProductId()).orElseThrow();
                locked.countDown();
                try {
                    await(release);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
            }));
            try {
                await(locked);
                assertThatThrownBy(() -> complete(order)).isInstanceOf(ResourceConflictException.class)
                        .hasMessage(PaymentLockFailure.RETRY_MESSAGE);
            } finally {
                release.countDown();
            }
            holder.get(10, TimeUnit.SECONDS);
        }
        assertThat(savedOrder(order).getOrderStatus()).isEqualTo(PENDING);
        assertThat(stock(product)).isEqualTo(1);
        verifyNoInteractions(pg);
    }

    private Refund cancellationRequest(Order order) {
        var request = new Refund();
        request.setPayment(payments.findByOrder_OrderId(order.getOrderId()).orElseThrow());
        request.setRequestType(Refund.RequestType.CANCELLATION);
        request.setStatus(Refund.RefundStatusType.REQUESTED);
        request.setAmount(AMOUNT);
        request.setReason("fixture");
        request.setRequestedAt(LocalDateTime.now());
        return refunds.saveAndFlush(request);
    }

    private void completeCancellation(Refund request) {
        cancellations.complete(request.getPayment().getPaymentId(), request.getRefundId(),
                new TossCancellationGateway.Cancellation("txn-" + request.getRefundId(), "fixture", AMOUNT,
                        OffsetDateTime.now(), "DONE"));
    }

    private OrderResponse complete(Order order) {
        return service.completePayment(userId(order), order.getOrderNumber(), key(order), AMOUNT);
    }

    private static int userId(Order order) { return order.getUser().getUserId(); }
    private static String key(Order order) { return "fixture-" + order.getOrderNumber(); }
    private Order savedOrder(Order order) { return orders.findById(order.getOrderId()).orElseThrow(); }
    private int stock(Product product) { return products.findById(product.getProductId()).orElseThrow().getStockQuantity(); }
    private List<CartItem> cartItems(Order order) { return cart.findByUser_UserId(userId(order)); }

    private Product product(int stock) {
        var category = new Category();
        category.setCategoryId("stage1-" + UUID.randomUUID());
        category.setName("승인 테스트 분류");
        var product = new Product();
        product.setCategory(categories.saveAndFlush(category));
        product.setName("승인 테스트 상품");
        product.setActive(true);
        product.setStockQuantity(stock);
        product.setBasePrice(AMOUNT);
        product.setCreatedAt(LocalDateTime.now());
        product.setUpdatedAt(product.getCreatedAt());
        return products.saveAndFlush(product);
    }

    private Order orderFor(Product product) {
        var user = new User();
        user.setEmail(UUID.randomUUID() + "@example.test");
        user.setName("승인 테스트 회원");
        user.setPassword("unused-fixture");
        user.setRole(User.RoleType.USER);
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(user.getCreatedAt());
        var owner = users.saveAndFlush(user);

        var order = new Order();
        order.setOrderNumber("ORD-" + UUID.randomUUID().toString().substring(0, 22));
        order.setUser(owner);
        order.setOrdererName(owner.getName());
        order.setOrdererEmail(owner.getEmail());
        order.setOrdererPhone("01000000000");
        order.setPostalCode("00000");
        order.setRoadAddress("테스트 주소");
        order.setDetailAddress("테스트 상세");
        order.setOrderStatus(PENDING);
        order.setTotalProductAmount(AMOUNT);
        order.setFinalPayAmount(AMOUNT);
        order.setCreatedAt(LocalDateTime.now());
        order = orders.saveAndFlush(order);

        var item = orderItem(order, 1);
        item.setProduct(product);
        items.saveAndFlush(item);

        var cartItem = new CartItem();
        cartItem.setUser(owner);
        cartItem.setProduct(product);
        cartItem.setQuantity(1);
        cartItem.setCreatedAt(LocalDateTime.now());
        cartItem.setUpdatedAt(cartItem.getCreatedAt());
        cart.saveAndFlush(cartItem);
        return order;
    }

    private void addBuilds(Order order, Product shared, Product second) {
        var manual = new ManualBuild();
        manual.setBuildName("수동 테스트");
        manual.setCreatedAt(LocalDateTime.now());
        manual = manualBuilds.saveAndFlush(manual);
        for (Product product : List.of(second, shared)) {
            var manualPart = new ManualBuildItem();
            manualPart.setManualBuild(manual);
            manualPart.setProduct(product);
            manualParts.saveAndFlush(manualPart);
        }
        var manualItem = orderItem(order, 2);
        manualItem.setManualBuild(manual);
        items.saveAndFlush(manualItem);

        var automatic = new AutoBuild();
        automatic.setBuildName("자동 테스트");
        automatic.setSurveyLayout("TEST");
        automatic.setSurveyConnectivity("TEST");
        automatic.setSurveySound("TEST");
        automatic.setSurveyKeycap("TEST");
        automatic.setCreatedAt(LocalDateTime.now());
        automatic = autoBuilds.saveAndFlush(automatic);
        var autoPart = new AutoBuildItem();
        autoPart.setAutoBuild(automatic);
        autoPart.setProduct(shared);
        autoParts.saveAndFlush(autoPart);
        var autoItem = orderItem(order, 2);
        autoItem.setAutoBuild(automatic);
        items.saveAndFlush(autoItem);
    }

    private static OrderItem orderItem(Order order, int quantity) {
        var item = new OrderItem();
        item.setOrder(order);
        item.setQuantity(quantity);
        item.setProductNameSnapshot("승인 테스트 상품");
        item.setOrderedPrice(AMOUNT);
        return item;
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    }

    private static final class BlockingApproval {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        TossOrderConfirmClient.Approval await(TossOrderConfirmClient.Approval result) throws InterruptedException {
            entered.countDown();
            OrderPaymentIntegrationTests.await(release);
            return result;
        }
    }
}
