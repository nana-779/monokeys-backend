package com.green.keyboard_project.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.green.keyboard_project.dto.cart.CartOrderLine;
import com.green.keyboard_project.dto.order.MyOrderSummary;
import com.green.keyboard_project.dto.order.BuildPart;
import com.green.keyboard_project.dto.order.MyOrderDetail;
import com.green.keyboard_project.dto.order.OrderCreateRequest;
import com.green.keyboard_project.dto.order.OrderItemRequest;
import com.green.keyboard_project.dto.order.OrderItemResponse;
import com.green.keyboard_project.dto.order.OrderResponse;
import com.green.keyboard_project.entity.*;
import com.green.keyboard_project.exceptions.AuthorizationFailureException;
import com.green.keyboard_project.exceptions.InvalidStateException;
import com.green.keyboard_project.exceptions.PaymentLockFailure;
import com.green.keyboard_project.exceptions.ResourceConflictException;
import com.green.keyboard_project.exceptions.ResourceNotFoundException;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.repository.AutoBuildItemRepository;
import com.green.keyboard_project.repository.ManualBuildItemRepository;
import com.green.keyboard_project.repository.RefundRepository;
import com.green.keyboard_project.repository.orders.OrderDeliveryRepository;
import com.green.keyboard_project.repository.payment.PaymentRepository;
import com.green.keyboard_project.repository.cart.CartItemRepository;
import com.green.keyboard_project.repository.orders.OrderItemRepository;
import com.green.keyboard_project.repository.orders.OrderRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.service.payment.TossOrderConfirmClient;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.scheduling.annotation.Scheduled;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderService {
    private static final Set<String> UNCONFIRMED_FAILURE_CODES = Set.of(
            "CONFIRM_FAILED", "NETWORK_ERROR", "TIMEOUT", "PROVIDER_STATUS_UNHEALTHY",
            "FAILED_INTERNAL_SYSTEM_PROCESSING", "FAILED_PAYMENT_INTERNAL_SYSTEM_PROCESSING", "UNKNOWN");
    private static final String STOCK_SHORTAGE = "상품의 재고가 부족합니다.";
    private static final String AWAITING_DEPOSIT = "가상계좌가 발급되어 입금 대기 중입니다. 주문 내역을 확인해 주세요.";
    private static final String PAYMENT_REVIEW = "결제 결과를 확인하지 못했습니다. 다시 결제하지 말고 관리자에게 문의해 주세요.";
    private static final Duration DEFAULT_UNRESOLVED_APPROVAL_TTL = Duration.ofHours(24);
    private static final Duration UNRESOLVED_RECHECK_INTERVAL = Duration.ofMinutes(10);
    static final int MAX_UNRESOLVED_APPROVALS = 10_000;

    // 주문 입력 제약 상수
    private static final int MAX_ORDERER_NAME_LENGTH = 50;
    private static final int REQUIRED_PHONE_LENGTH = 11;
    private static final String REQUIRED_PHONE_PREFIX = "010";
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static final int MAX_POSTAL_CODE_LENGTH = 10;
    private static final int MAX_ADDRESS_LENGTH = 255;
    private static final int MAX_DELIVERY_MEMO_LENGTH = 255;
    private static final int DEFAULT_DELIVERY_FEE = 0;

    private final Map<String, PendingApproval> unresolvedApprovals = new ConcurrentHashMap<>();
    private volatile Clock clock = Clock.systemUTC();
    private volatile Duration unresolvedApprovalTtl = DEFAULT_UNRESOLVED_APPROVAL_TTL;
    private volatile int maxUnresolvedApprovals = MAX_UNRESOLVED_APPROVALS;

    private final OrderRepository orderRepository;         // 주문(Order) 데이터 접근 계층
    private final OrderItemRepository orderItemRepository; // 주문 상품(OrderItem) 데이터 접근 계층
    private final UserRepository userRepository;           // 주문자 회원(User) 조회용
    private final CartItemRepository cartItemRepository;    // 장바구니(Cart) 조회용
    private final PaymentRepository paymentRepository;     // 결제(Payment) 데이터 접근 계층
    private final RefundRepository refundRepository;       // 취소·반품(Refund) 이력 확인용
    private final TossOrderConfirmClient tossOrderConfirmClient; // 토스페이먼츠 서버 최종 승인 클라이언트
    private final OrderDeliveryRepository orderDeliveryRepository; // order_delivery에 접근
    private final EntityManager entityManager;             // 결제 잠금 후 최신 주문 상태 재조회용

    private final ManualBuildItemRepository manualBuildItemRepository;
    private final AutoBuildItemRepository autoBuildItemRepository;
    private final CartService cartService;
    private final PlatformTransactionManager transactionManager;
    private final CatalogCacheEvictor catalogCacheEvictor;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 주문 생성 (주문 및 주문 상품 일괄 저장)
     * - @Transactional: 중간에 예외 발생 시 모든 DB 작업을 롤백하여 데이터 정합성을 보장합니다.
     */
    @Transactional
    public OrderResponse createOrder(Integer userId, OrderCreateRequest request) {
        if (userId == null) {
            throw new UnauthenticatedException("주문을 진행하려면 로그인이 필요합니다.");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("등록된 회원 정보를 찾을 수 없습니다. (ID: " + userId + ")"));

        if (user.isDeleted()) {
            throw new InvalidStateException("탈퇴한 회원은 주문할 수 없습니다.");
        }
        if (request == null || request.getItems() == null || request.getItems().isEmpty()) {
            throw new InvalidStateException("주문 상품 목록이 비어 있습니다.");
        }

        ValidatedOrderDelivery deliveryInfo = ValidatedOrderDelivery.from(request);

        // [4] 고유 주문번호 생성 (형식: ORD-yyMMddHHmmss-UUID6자리, DB 컬럼 32자 준수)
        String timePart = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyMMddHHmmss"));
        String uuidPart = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        String orderNumber = "ORD-" + timePart + "-" + uuidPart;

        // [5] 장바구니 기반 주문 상품 검증 및 엔티티 생성
        List<Integer> cartItemIds = request.getItems().stream()
                .map(OrderItemRequest::getCartItemId)
                .filter(Objects::nonNull)
                .toList();

        if (cartItemIds.isEmpty()) {
            throw new InvalidStateException("주문할 장바구니 상품 정보가 올바르지 않습니다.");
        }

        List<OrderItem> itemsToSave = new ArrayList<>();
        int totalProductAmount = 0;

        // CartService의 고도화된 검증 활용 (단품 재고 + 키보드 빌드 부품 재고 일괄 검증)
        List<CartOrderLine> resolvedLines =
                cartService.resolveCartItemsForOrder(user.getUserId(), cartItemIds);
        for (CartOrderLine line : resolvedLines) {
            totalProductAmount += line.unitPrice() * line.quantity();
            OrderItem orderItem = new OrderItem();
            orderItem.setProduct(line.product());
            orderItem.setManualBuild(line.manualBuild());
            orderItem.setAutoBuild(line.autoBuild());

            // 빌드 설정이 나중에 바뀌어도 주문 당시 조립 신청 여부와 공임을 확인할 수 있도록 복사합니다.
            if (line.manualBuild() != null && line.manualBuild().isIncludeAssembly()) {
                orderItem.setAssemblyFee(line.manualBuild().getAssemblyFee());
            } else if (line.autoBuild() != null && line.autoBuild().isIncludeAssembly()) {
                orderItem.setAssemblyFee(line.autoBuild().getAssemblyFee());
            }
            orderItem.setCustomDesignData(line.customDesignData());
            orderItem.setProductNameSnapshot(line.itemNameSnapshot());
            orderItem.setOrderedPrice(line.unitPrice());
            orderItem.setQuantity(line.quantity());
            itemsToSave.add(orderItem);
        }

        int finalPayAmount = totalProductAmount + DEFAULT_DELIVERY_FEE;

        // [6] 주문(Order) 엔티티 저장
        Order order = new Order();
        order.setOrderNumber(orderNumber);
        order.setUser(user);
        order.setOrdererName(deliveryInfo.ordererName());
        order.setOrdererPhone(deliveryInfo.ordererPhone());
        order.setOrdererEmail(user.getEmail());
        // 회원 기본 주소가 나중에 바뀌어도 주문 당시 배송지를 확인할 수 있도록 주문에 보존합니다.
        order.setPostalCode(deliveryInfo.postalCode());
        order.setRoadAddress(deliveryInfo.roadAddress());
        order.setDetailAddress(deliveryInfo.detailAddress());
        order.setDeliveryMemo(deliveryInfo.deliveryMemo());
        order.setOrderStatus(Order.OrderStatusType.PENDING);
        order.setTotalProductAmount(totalProductAmount);
        order.setDeliveryFee(DEFAULT_DELIVERY_FEE);
        order.setFinalPayAmount(finalPayAmount);
        order.setOrderedAt(null);
        order.setCreatedAt(LocalDateTime.now());

        Order savedOrder = orderRepository.save(order);

        // [7] 주문 상품(OrderItem) 목록에 생성된 주문(Order)을 연결하여 저장
        for (OrderItem orderItem : itemsToSave) {
            orderItem.setOrder(savedOrder);
            orderItemRepository.save(orderItem);
        }

        // [8] 저장 완료된 엔티티들을 응답 DTO로 변환하여 반환
        return toOrderResponse(savedOrder, itemsToSave);
    }

    // 전체 주문 목록 최신 등록순 조회
    @Transactional(readOnly = true)
    public List<OrderResponse> getAllOrders() {
        List<Order> orders = orderRepository.findAllByOrderByCreatedAtDesc();
        if (orders.isEmpty()) {
            return Collections.emptyList();
        }

        // 주문 ID 목록 추출
        List<Integer> orderIds = orders.stream().map(Order::getOrderId).toList();

        Map<Integer, List<OrderItem>> itemsByOrderId =
                orderItemRepository.findMyOrderItems(orderIds).stream()
                        .collect(Collectors.groupingBy(item ->
                                item.getOrder().getOrderId()));

        // 메모리에서 DTO 조립
        List<OrderResponse> responses = new ArrayList<>();
        for (Order order : orders) {
            List<OrderItem> items = itemsByOrderId.getOrDefault(order.getOrderId(),
                    Collections.emptyList());
            responses.add(toOrderResponse(order, items));
        }

        return responses;
    }

    // 사용자의 수령 확인
    @Transactional
    public void confirmMyDelivery(Integer userId, String orderNumber) {
        if (userId == null) throw new UnauthenticatedException("로그인이 필요합니다.");
        if (orderDeliveryRepository.confirmMyDelivery(orderNumber, userId) == 0) {
            throw new InvalidStateException("수령 확인을 할 수 없는 주문입니다.");
        }
    }

    /**
     * 수령 확인이 끝난 본인 주문을 구매 확정(CONFIRMED) 상태로 전환합니다.
     * 환불 요청과 동시에 실행될 때 상태가 꼬이지 않도록 Payment 행에 쓰기 잠금을 먼저 잡습니다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void confirmMyOrder(Integer userId, String orderNumber) {
        if (userId == null) {
            throw new UnauthenticatedException("로그인이 필요합니다.");
        }
        Order order = orderRepository.findByOrderNumberAndUser_UserIdAndUser_IsDeletedFalse(orderNumber, userId)
                .orElseThrow(() -> new ResourceNotFoundException("주문을 찾을 수 없습니다."));

        Payment payment = paymentRepository.findLockedByOrderId(order.getOrderId())
                .orElseThrow(() -> new InvalidStateException("결제 완료된 주문만 구매 확정할 수 있습니다."));
        // 결제 잠금을 기다리는 동안 주문이 바뀔 수 있어 캐시된 상태를 버리고 다시 읽습니다.
        entityManager.refresh(order, LockModeType.PESSIMISTIC_WRITE);

        if (payment.getPaymentStatus() != Payment.PaymentStatusType.PAID || payment.getCancelledAt() != null) {
            throw new InvalidStateException("결제 완료된 주문만 구매 확정할 수 있습니다.");
        }
        if (order.getOrderStatus() == Order.OrderStatusType.CONFIRMED) {
            throw new InvalidStateException("이미 구매 확정된 주문입니다.");
        }
        if (order.getOrderStatus() != Order.OrderStatusType.ORDERED) {
            throw new InvalidStateException("현재 주문 상태에서는 구매 확정할 수 없습니다.");
        }

        OrderDelivery delivery = orderDeliveryRepository.findByOrder_OrderId(order.getOrderId())
                .orElseThrow(() -> new InvalidStateException("수령 확인을 완료한 주문만 구매 확정할 수 있습니다."));
        if (delivery.getDeliveryStatus() != OrderDelivery.DeliveryStatusType.DELIVERED
                || delivery.getReceiptConfirmedAt() == null) {
            throw new InvalidStateException("수령 확인을 완료한 주문만 구매 확정할 수 있습니다.");
        }

        boolean hasActiveRefund = refundRepository
                .findByPayment_PaymentIdOrderByRequestedAtDesc(payment.getPaymentId())
                .stream()
                .map(Refund::getStatus)
                .anyMatch(OrderService::isBlockingRefundStatus);
        if (hasActiveRefund) {
            throw new InvalidStateException("취소 또는 반품 처리 중인 주문은 구매 확정할 수 없습니다.");
        }

        order.setOrderStatus(Order.OrderStatusType.CONFIRMED);
    }

    private static boolean isBlockingRefundStatus(Refund.RefundStatusType status) {
        return status == Refund.RefundStatusType.REQUESTED
                || status == Refund.RefundStatusType.PENDING_APPROVAL
                || status == Refund.RefundStatusType.AWAITING_RETURN;
    }

    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
    @Transactional
    public void completeOverdueDeliveries() {
        orderDeliveryRepository.completeOverdueDeliveries();
    }

    /**
     * 30분 지난 미결제 주문을 각자 별도 트랜잭션에서 정리합니다.
     * 한 주문이 결제 중이거나 잠금 대기가 길어져도 다른 주문 정리를 이어갈 수 있습니다.
     */
    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    public void cancelExpiredPendingOrders() {
        pruneUnresolvedApprovals();
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(30);
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        for (int orderId : orderRepository.findExpiredOrderIds(Order.OrderStatusType.PENDING, cutoff)) {
            try {
                transaction.executeWithoutResult(status -> cancelExpiredOrder(orderId, cutoff));
            } catch (RuntimeException failure) {
                if (!PaymentLockFailure.matches(failure)) throw failure;
                log.warn("미결제 자동 취소 잠금 대기: orderId={}", orderId);
            }
        }
    }

    private void cancelExpiredOrder(int orderId, LocalDateTime cutoff) {
        var order = orderRepository.findByOrderIdForUpdate(orderId).orElse(null);
        if (order == null) {
            return;
        }
        if (order.getOrderStatus() != Order.OrderStatusType.PENDING
                || paymentRepository.findByOrder_OrderId(orderId).isPresent()) {
            unresolvedApprovals.remove(order.getOrderNumber());
            return;
        }
        if (order.getCreatedAt().isAfter(cutoff)
                || hasActiveUnresolvedApproval(order.getOrderNumber(), order)) {
            return;
        }
        deletePendingOrder(order);
    }

    // 회원 번호가 없는 요청은 조회를 시작하기 전에 막습니다.
    @Transactional(readOnly = true)
    public List<MyOrderSummary> getMyOrders(Integer userId) {
        return readMyOrders(userId, null);
    }

    // 타인 주문과 존재하지 않는 주문에 같은 오류를 반환합니다.
    @Transactional(readOnly = true)
    public MyOrderDetail getMyOrder(Integer userId, String orderNumber) {
        var summary = readMyOrders(userId, orderNumber).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("주문을 찾을 수 없습니다."));
        var order = orderRepository.findByOrderNumberAndUser_UserIdAndUser_IsDeletedFalse(orderNumber, userId)
                .orElseThrow(() -> new ResourceNotFoundException("주문을 찾을 수 없습니다."));
        var delivery = orderDeliveryRepository.findByOrder_OrderId(order.getOrderId()).orElse(null);
        return new MyOrderDetail(summary, order.getOrdererName(), order.getOrdererPhone(),
                order.getPostalCode(), order.getRoadAddress(), order.getDetailAddress(),
                delivery != null && delivery.getReceiptConfirmedAt() != null,
                delivery == null ? null : delivery.getTrackingCompany(),
                delivery == null ? null : delivery.getTrackingNumber());
    }

    private List<MyOrderSummary> readMyOrders(Integer userId, String orderNumber) {
        if (userId == null) {
            throw new UnauthenticatedException("로그인이 필요합니다.");
        }
        var headers = orderRepository.findMyOrderSummaries(userId, orderNumber);
        if (headers.isEmpty()) return List.of();

        // 앞에서 소유권을 확인한 주문의 품목을 한 번에 읽고 주문 ID별로 묶습니다.
        var orderIds = headers.stream().map(MyOrderSummary.Header::orderId).toList();
        var itemsByOrder = new HashMap<Integer, List<MyOrderSummary.Item>>();
        var items = orderItemRepository.findMyOrderItems(orderIds);
        var manualIds = items.stream().map(OrderItem::getManualBuild).filter(Objects::nonNull)
                .map(ManualBuild::getManualBuildId).collect(Collectors.toSet());
        var autoIds = items.stream().map(OrderItem::getAutoBuild).filter(Objects::nonNull)
                .map(AutoBuild::getAutoBuildId).collect(Collectors.toSet());
        Map<Integer, List<BuildPart>> manualParts = new HashMap<>();
        Map<Integer, List<BuildPart>> autoParts = new HashMap<>();
        if (!manualIds.isEmpty()) {
            for (var part : manualBuildItemRepository.findWithProductByManualBuildIds(manualIds)) {
                manualParts.computeIfAbsent(part.getManualBuild().getManualBuildId(), id -> new ArrayList<>())
                        .add(toBuildPart(part.getProduct()));
            }
        }
        if (!autoIds.isEmpty()) {
            for (var part : autoBuildItemRepository.findWithProductByAutoBuildIds(autoIds)) {
                autoParts.computeIfAbsent(part.getAutoBuild().getAutoBuildId(), id -> new ArrayList<>())
                        .add(toBuildPart(part.getProduct()));
            }
        }
        for (var item : items) {
            List<BuildPart> parts = List.of();
            if (item.getManualBuild() != null) parts = manualParts.getOrDefault(item.getManualBuild().getManualBuildId(), List.of());
            else if (item.getAutoBuild() != null) parts = autoParts.getOrDefault(item.getAutoBuild().getAutoBuildId(), List.of());
            var product = item.getProduct();

            String thumbnailUrl = extractThumbnailUrl(item, product, parts);

            var summary = new MyOrderSummary.Item(
                    item.getOrderItemId(),
                    item.getProductNameSnapshot(),
                    item.getOrderedPrice(),
                    item.getQuantity(),
                    thumbnailUrl, parts
            );
            itemsByOrder.computeIfAbsent(item.getOrder().getOrderId(), id -> new ArrayList<>()).add(summary);
        }
        return headers.stream().map(header -> header.withItems(itemsByOrder.getOrDefault(header.orderId(), List.of())))
                .toList();
    }

    // 주문 단건 조회 (주문 ID 기준)
    @Transactional(readOnly = true)
    public OrderResponse getOrderById(Integer userId, int orderId) {
        if (userId == null) {
            throw new UnauthenticatedException("주문을 조회하려면 로그인이 필요합니다.");
        }
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("주문을 찾을 수 없습니다. (ID: " + orderId + ")"));
        // 본인 주문이 아니면 조회 불가
        if (order.getUser() == null || !Objects.equals(order.getUser().getUserId(), userId)) {
            throw new AuthorizationFailureException("본인의 주문만 조회할 수 있습니다.");
        }
        List<OrderItem> items = orderItemRepository.findByOrder(order);
        return toOrderResponse(order, items);
    }

    // 주문 단건 조회 (주문번호 기준)
    @Transactional(readOnly = true)
    public OrderResponse getOrderByOrderNumber(Integer userId, String orderNumber) {
        if (userId == null) {
            throw new UnauthenticatedException("주문을 조회하려면 로그인이 필요합니다.");
        }
        Order order = orderRepository.findByOrderNumber(orderNumber)
                .orElseThrow(() -> new ResourceNotFoundException("주문을 찾을 수 없습니다. (주문번호: " + orderNumber + ")"));
        // 본인 주문이 아니면 조회 불가
        if (order.getUser() == null || !Objects.equals(order.getUser().getUserId(), userId)) {
            throw new AuthorizationFailureException("본인의 주문만 조회할 수 있습니다.");
        }
        List<OrderItem> items = orderItemRepository.findByOrder(order);
        return toOrderResponse(order, items);
    }

    /**
     * 토스페이먼츠 결제 승인 완료 처리 (실제 토스 서버 최종 승인 후 DB 반영)
     */
    public OrderResponse completePayment(Integer userId, String orderNumber, String paymentKey, int amount) {
        return processPayment(userId, orderNumber, paymentKey, amount, false);
    }

    /** 토스의 승인 결과를 조회해 주문을 복구합니다. 승인 요청을 다시 전송하지 않습니다. */
    public OrderResponse recoverPayment(Integer userId, String orderNumber, String paymentKey, int amount) {
        return processPayment(userId, orderNumber, paymentKey, amount, true);
    }

    // DB 커밋 중 실패해도 콜백 밖에서 감지합니다. PG 호출 뒤 실패하면 별도 트랜잭션에서 조회만 합니다.
    private OrderResponse processPayment(Integer userId, String orderNumber, String paymentKey, int amount,
                                         boolean lookupOnly) {
        if (userId == null) {
            throw new UnauthenticatedException("결제 승인을 진행하려면 로그인이 필요합니다.");
        }
        if (orderNumber == null || orderNumber.isBlank() || paymentKey == null || paymentKey.isBlank() || amount <= 0) {
            throw new InvalidStateException("결제 요청 정보가 올바르지 않습니다.");
        }
        var attempt = new PaymentAttempt();
        try {
            OrderResponse response = new TransactionTemplate(transactionManager).execute(status -> {
                try {
                    return completePaymentInTransaction(userId, orderNumber, paymentKey, amount, attempt, lookupOnly);
                } catch (CommittedPaymentStateException outcome) {
                    attempt.committedOutcome = outcome;
                    return null;
                }
            });
            if (attempt.committedOutcome != null) throw attempt.committedOutcome;
            return response;
        } catch (RuntimeException failure) {
            if (attempt.pgStarted && !(failure instanceof CommittedPaymentStateException)
                    && hasActiveUnresolvedApproval(orderNumber, null)
                    && !TransactionSynchronizationManager.isActualTransactionActive()) {
                log.warn("승인 후 결제 저장 상태 확인 필요: orderNumber={}", orderNumber);
                return recoverPayment(userId, orderNumber, paymentKey, amount);
            }
            if ((lookupOnly || attempt.recovering) && !(failure instanceof CommittedPaymentStateException)
                    && !(failure instanceof AuthorizationFailureException)
                    && !(failure instanceof UnauthenticatedException) && !(failure instanceof ResourceNotFoundException)) {
                log.warn("결제 복구 결과 관리자 확인 필요: orderNumber={}", orderNumber);
                throw new ResourceConflictException(PAYMENT_REVIEW);
            }
            if (!PaymentLockFailure.matches(failure)) throw failure;
            if (attempt.pgStarted) throw new ResourceConflictException(PaymentLockFailure.CHECK_MESSAGE);
            throw new PaymentLockFailure.BeforeApproval();
        }
    }

    private OrderResponse completePaymentInTransaction(Integer userId, String orderNumber, String paymentKey,
                                                       int amount, PaymentAttempt attempt, boolean lookupOnly) {
        if (userId == null) {
            throw new UnauthenticatedException("결제 승인을 진행하려면 로그인이 필요합니다.");
        }
        Order order = orderRepository.findByOrderNumberForUpdate(orderNumber)
                .orElseThrow(() -> new ResourceNotFoundException("주문 정보를 찾을 수 없습니다."));
        if (order.getUser() == null || !Objects.equals(order.getUser().getUserId(), userId)) {
            throw new AuthorizationFailureException("본인의 주문만 결제를 진행할 수 있습니다.");
        }
        PendingApproval pending = getActiveUnresolvedApproval(orderNumber, order);
        boolean recovering = lookupOnly || pending != null;
        attempt.recovering = recovering;

        if (order.getOrderStatus() == Order.OrderStatusType.FAILED) {
            unresolvedApprovals.remove(orderNumber);
            throw new CommittedPaymentStateException("이미 결제에 실패한 주문입니다.");
        }
        if (order.getOrderStatus() == Order.OrderStatusType.CANCELLED || order.getOrderStatus() == Order.OrderStatusType.REFUNDED) {
            unresolvedApprovals.remove(orderNumber);
            if (recovering) throw new ResourceConflictException(PAYMENT_REVIEW);
            throw new InvalidStateException("이미 취소된 주문입니다.");
        }

        if (order.getFinalPayAmount() != amount) {
            throw new InvalidStateException("결제 금액이 주문 금액과 일치하지 않습니다. (요청 금액: " + amount + "원, 주문 금액: " + order.getFinalPayAmount() + "원)");
        }

        var existingPayment = paymentRepository.findByOrder_OrderId(order.getOrderId());
        if (existingPayment.isPresent()) {
            unresolvedApprovals.remove(orderNumber);
            Payment saved = existingPayment.get();
            if ("TOSS".equals(saved.getPgProvider()) && Objects.equals(paymentKey, saved.getPgTid())
                    && saved.getCancelledAt() == null) {
                if (awaitingDeposit(saved) && order.getOrderStatus() == Order.OrderStatusType.PENDING) {
                    throw new InvalidStateException(AWAITING_DEPOSIT);
                }
                if (saved.getPaymentStatus() == Payment.PaymentStatusType.PAID && saved.getPaidAmount() == amount
                        && (order.getOrderStatus() == Order.OrderStatusType.ORDERED
                        || order.getOrderStatus() == Order.OrderStatusType.CONFIRMED)) {
                    return toOrderResponse(order, orderItemRepository.findByOrder(order));
                }
            }
            throw new InvalidStateException("기존 결제 정보와 요청이 일치하지 않거나 결제를 다시 진행할 수 없는 주문입니다.");
        }
        if (order.getOrderStatus() != Order.OrderStatusType.PENDING) {
            unresolvedApprovals.remove(orderNumber);
            throw new InvalidStateException("결제를 진행할 수 없는 주문입니다.");
        }

        TossOrderConfirmClient.Approval approval = null;
        if (recovering) {
            if (pending != null && !pending.paymentKey().equals(paymentKey)) {
                throw new ResourceConflictException(PAYMENT_REVIEW);
            }
            if (pending == null) {
                ensureCapacityForNewUnresolvedApproval(orderNumber);
            }
            approval = tossOrderConfirmClient.lookupCompletedPayment(paymentKey, orderNumber, amount);
            if (approval.status() != TossOrderConfirmClient.ApprovalStatus.DONE
                    || pending != null && pending.mismatch()) {
                throw new ResourceConflictException(PAYMENT_REVIEW);
            }
            // 조회로 승인 완료를 확인한 주문도 DB 저장이 끝날 때까지 만료 삭제를 막습니다.
            if (pending == null) recordUnresolvedApproval(orderNumber, paymentKey, false);
        }

        // 주문을 잠근 상태에서 상품을 번호순으로 잠급니다. 기다린 요청은 최신 재고를 검사하고,
        // 부족하면 PG를 호출하지 않습니다. 결제 성공까지 재고는 차감하지 않습니다.
        Map<Product, Integer> stock = cartService.lockOrderStock(order.getOrderId());
        if (stock.keySet().stream().anyMatch(product -> product.isDeleted() || !product.isActive())) {
            if (recovering) throw new ResourceConflictException(PAYMENT_REVIEW);
            order.setOrderStatus(Order.OrderStatusType.FAILED);
            throw new CommittedPaymentStateException("판매 중인 상품이 아닙니다.");
        }
        if (stock.entrySet().stream().anyMatch(entry -> entry.getKey().getStockQuantity() < entry.getValue())) {
            if (recovering) throw new ResourceConflictException(PAYMENT_REVIEW);
            order.setOrderStatus(Order.OrderStatusType.FAILED);
            throw new CommittedPaymentStateException(STOCK_SHORTAGE);
        }
        List<OrderItem> items = orderItemRepository.findByOrder(order);

        if (!recovering) {
            recordUnresolvedApproval(orderNumber, paymentKey, false);
            attempt.pgStarted = true;
            try {
                approval = tossOrderConfirmClient.confirmPayment(paymentKey, orderNumber, amount);
            } catch (TossOrderConfirmClient.UncertainApproval failure) {
                if (failure.isMismatch()) recordUnresolvedApproval(orderNumber, paymentKey, true);
                throw failure;
            } catch (TossOrderConfirmClient.DeclinedApproval declined) {
                unresolvedApprovals.remove(orderNumber);
                order.setOrderStatus(Order.OrderStatusType.FAILED);
                throw new CommittedPaymentStateException(declined.getMessage());
            } catch (InvalidStateException unavailable) {
                // PG 자격 증명이 없어 호출할 수 없는 로컬 오류입니다.
                unresolvedApprovals.remove(orderNumber);
                throw unavailable;
            }
        }
        logUncommittedApproval(orderNumber, approval.status());
        if (!stock.isEmpty()) {
            stock.forEach((product, quantity) -> product.setStockQuantity(product.getStockQuantity() - quantity));
            catalogCacheEvictor.evictProductsAfterCommit(
                    stock.keySet().stream().map(Product::getProductId).toList()
            );
        }

        Payment payment = new Payment();
        payment.setOrder(order);
        payment.setPaymentMethod(approval.method());
        payment.setPgProvider("TOSS");
        payment.setPgTid(paymentKey);
        if (approval.status() == TossOrderConfirmClient.ApprovalStatus.WAITING_FOR_DEPOSIT) {
            // 발급 시 재고는 확보하되 입금 확인 전 배송을 준비하거나 결제 완료로 응답하지 않습니다.
            payment.setPaymentStatus(Payment.PaymentStatusType.READY);
            paymentRepository.save(payment);
            throw new CommittedPaymentStateException(AWAITING_DEPOSIT);
        }

        LocalDateTime paidAt = LocalDateTime.now();
        order.setOrderStatus(Order.OrderStatusType.ORDERED);
        order.setOrderedAt(paidAt);
        payment.setPaymentStatus(Payment.PaymentStatusType.PAID);
        payment.setPaidAmount(amount);
        payment.setPaidAt(paidAt);
        paymentRepository.save(payment);

        OrderDelivery delivery = new OrderDelivery();
        delivery.setOrder(order);
        delivery.setDeliveryStatus(OrderDelivery.DeliveryStatusType.PREPARING);
        orderDeliveryRepository.save(delivery);

        removePurchasedCartItems(userId, items);
        return toOrderResponse(order, items);
    }

    private void removePurchasedCartItems(int userId, List<OrderItem> items) {
        List<CartItem> userCartItems = cartItemRepository.findByUser_UserId(userId);
        for (OrderItem orderItem : items) {
            for (CartItem cartItem : userCartItems) {
                boolean matchProduct = false;
                if (orderItem.getProduct() != null && cartItem.getProduct() != null) {
                    boolean sameId = cartItem.getProduct().getProductId() == orderItem.getProduct().getProductId();
                    boolean hasCustomDesign = (orderItem.getCustomDesignData() != null && !orderItem.getCustomDesignData().isBlank())
                            || (cartItem.getCustomDesignData() != null && !cartItem.getCustomDesignData().isBlank());
                    matchProduct = sameId && (!hasCustomDesign
                            || Objects.equals(orderItem.getCustomDesignData(), cartItem.getCustomDesignData()));
                }
                boolean matchManual = orderItem.getManualBuild() != null && cartItem.getManualBuild() != null
                        && cartItem.getManualBuild().getManualBuildId() == orderItem.getManualBuild().getManualBuildId();
                boolean matchAuto = orderItem.getAutoBuild() != null && cartItem.getAutoBuild() != null
                        && cartItem.getAutoBuild().getAutoBuildId() == orderItem.getAutoBuild().getAutoBuildId();
                if (matchProduct || matchManual || matchAuto) {
                    cartItemRepository.delete(cartItem);
                }
            }
        }
    }

    /**
     * 결제 실패시 실패(FAILED)로 변경 및 결제 취소시 DB에서 삭제
     */
    public void failPayment(Integer userId, String orderNumber, String code, String reason) {
        if (userId == null) {
            throw new UnauthenticatedException("결제 취소를 진행하려면 로그인이 필요합니다.");
        }
        if (orderNumber == null || orderNumber.isBlank()) {
            return;
        }
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                findOrderForCancellation(orderNumber).ifPresent(order -> {
                    // 본인 주문이 아니면 취소 불가
                    if (order.getUser() == null || !Objects.equals(order.getUser().getUserId(), userId)) {
                        throw new AuthorizationFailureException("본인의 주문만 취소 처리할 수 있습니다.");
                    }
                    if (order.getOrderStatus() != Order.OrderStatusType.PENDING) {
                        unresolvedApprovals.remove(orderNumber);
                        return;
                    }
                    if (paymentRepository.findByOrder_OrderId(order.getOrderId()).isPresent()) {
                        unresolvedApprovals.remove(orderNumber);
                        throw new InvalidStateException("결제 기록이 있는 주문입니다. 주문 내역을 확인해 주세요.");
                    }
                    if (hasActiveUnresolvedApproval(orderNumber, order)) throw new ResourceConflictException(PAYMENT_REVIEW);
                    // 이전 프론트의 승인 오류 통지에는 타임아웃도 포함됩니다. 확정 실패는 승인에서 직접 저장합니다.
                    if (code != null && UNCONFIRMED_FAILURE_CODES.contains(code.toUpperCase(Locale.ROOT))) return;
                    boolean isUserCancel = "USER_CANCEL".equalsIgnoreCase(code)
                            || "PAY_PROCESS_CANCELED".equalsIgnoreCase(code)
                            || "WIDGET_NOT_READY".equalsIgnoreCase(code);
                    if (isUserCancel) {
                        // 결제 도중 취소로 주문 내역 삭제
                        deletePendingOrder(order);
                    } else {
                        // 결제 실패 기록 저장
                        order.setOrderStatus(Order.OrderStatusType.FAILED);
                    }
                }));
    }

    // 호출자는 주문을 잠그고 결제 기록이 없는 것을 확인했습니다. 미결제 주문은 재고를 차감한 적이 없습니다.
    private void deletePendingOrder(Order order) {
        orderItemRepository.deleteByOrder(order);
        orderRepository.delete(order);
    }

    private Optional<Order> findOrderForCancellation(String orderNumber) {
        try {
            return orderRepository.findByOrderNumberForUpdate(orderNumber);
        } catch (RuntimeException failure) {
            if (!PaymentLockFailure.matches(failure)) throw failure;
            throw new ResourceConflictException(PaymentLockFailure.RETRY_MESSAGE);
        }
    }

    /**
     * 엔티티(Order, OrderItem) -> 클라이언트 응답 DTO(OrderResponse) 변환 헬퍼 메서드
     */
    private OrderResponse toOrderResponse(Order order, List<OrderItem> items) {
        List<OrderItemResponse> itemResponses = new ArrayList<>();
        if (items != null) {
            for (OrderItem item : items) {
                itemResponses.add(OrderItemResponse.builder()
                        .orderItemId(item.getOrderItemId())
                        .productId(item.getProduct() != null ? item.getProduct().getProductId() : null)
                        .manualBuildId(item.getManualBuild() != null ? item.getManualBuild().getManualBuildId() : null)
                        .autoBuildId(item.getAutoBuild() != null ? item.getAutoBuild().getAutoBuildId() : null)
                        .customDesignData(item.getCustomDesignData())
                        .productName(item.getProductNameSnapshot())
                        .unitPrice(item.getOrderedPrice())
                        .quantity(item.getQuantity())
                        .totalPrice(item.getOrderedPrice() * item.getQuantity())
                        .build());
            }
        }

        return OrderResponse.builder()
                .orderId(order.getOrderId())
                .orderNumber(order.getOrderNumber())
                .orderStatus(order.getOrderStatus().name())
                .ordererName(order.getOrdererName())
                .ordererPhone(order.getOrdererPhone())
                .ordererEmail(order.getOrdererEmail())
                .totalProductAmount(order.getTotalProductAmount())
                .deliveryFee(order.getDeliveryFee())
                .finalPayAmount(order.getFinalPayAmount())
                .orderedAt(order.getOrderedAt())
                .createdAt(order.getCreatedAt())
                .items(itemResponses)
                .build();
    }

    private BuildPart toBuildPart(Product product) {
        return new BuildPart(
                product.getProductId(),
                product.getName(),
                product.getDerivedPartType(),
                product.getThumbnailUrl()
        );
    }

    /**
     * 주문 품목에서 썸네일 이미지 URL 추출 (커스텀 키캡 디자인 -> 단품 -> 커스텀 빌드 대표 부품 순)
     */
    private String extractThumbnailUrl(OrderItem item, Product product, List<BuildPart> buildParts) {
        if (item.getCustomDesignData() != null && !item.getCustomDesignData().isBlank()) {
            try {
                JsonNode node = objectMapper.readTree(item.getCustomDesignData());

                String previewUrl = node.path("previewImageUrl").asText(null);
                if (previewUrl == null || previewUrl.isBlank()) {
                    previewUrl = node.path("printImageUrl").asText(null);
                }
                if (previewUrl != null && !previewUrl.isBlank()) {
                    return previewUrl;
                }
            } catch (Exception ignored) {
            }
        }
        if (product != null) {
            return product.getThumbnailUrl();
        }
        return BuildThumbnailResolver.resolveRepresentativeThumbnail(buildParts);
    }

    private static boolean awaitingDeposit(Payment payment) {
        return payment.getPaymentMethod() == Payment.PaymentMethodType.VIRTUAL_ACCOUNT
                && payment.getPaymentStatus() == Payment.PaymentStatusType.READY && payment.getPaidAt() == null;
    }

    // 결제사 결과는 DB 롤백으로 되돌릴 수 없습니다. 실제 커밋이 끝났을 때만 미확정 표식을 지웁니다.
    private void logUncommittedApproval(String orderNumber, TossOrderConfirmClient.ApprovalStatus pgStatus) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    log.error("PG 결과와 주문 저장 상태 확인 필요: orderNumber={}, pgStatus={}", orderNumber, pgStatus);
                }
            }

            @Override
            public void afterCommit() {
                unresolvedApprovals.remove(orderNumber);
            }
        });
    }

    @Value("${order.unresolved-approval.ttl-hours:24}")
    void setUnresolvedApprovalTtlHours(long ttlHours) {
        this.unresolvedApprovalTtl = Duration.ofHours(Math.max(1L, ttlHours));
    }

    void configureUnresolvedApprovalTracker(Clock clock, Duration ttl) {
        configureUnresolvedApprovalTracker(clock, ttl, MAX_UNRESOLVED_APPROVALS);
    }

    void configureUnresolvedApprovalTracker(Clock clock, Duration ttl, int maxEntries) {
        this.clock = Objects.requireNonNull(clock);
        this.unresolvedApprovalTtl = Objects.requireNonNull(ttl);
        this.maxUnresolvedApprovals = Math.max(1, maxEntries);
    }

    int unresolvedApprovalCount() {
        return unresolvedApprovals.size();
    }

    void clearUnresolvedApprovalsForTest() {
        unresolvedApprovals.clear();
    }

    void recordUnresolvedApproval(String orderNumber, String paymentKey, boolean mismatch) {
        ensureCapacityForNewUnresolvedApproval(orderNumber);
        Instant now = clock.instant();
        unresolvedApprovals.put(orderNumber, new PendingApproval(paymentKey, mismatch, now, now.plus(unresolvedApprovalTtl)));
    }

    private void ensureCapacityForNewUnresolvedApproval(String orderNumber) {
        if (unresolvedApprovals.size() < maxUnresolvedApprovals || unresolvedApprovals.containsKey(orderNumber)) {
            return;
        }
        pruneUnresolvedApprovals();
        if (unresolvedApprovals.size() >= maxUnresolvedApprovals && !unresolvedApprovals.containsKey(orderNumber)) {
            throw new ResourceConflictException(PAYMENT_REVIEW);
        }
    }

    private PendingApproval getActiveUnresolvedApproval(String orderNumber, Order knownOrder) {
        PendingApproval entry = unresolvedApprovals.get(orderNumber);
        if (entry == null) {
            return null;
        }
        Instant now = clock.instant();
        if (entry.nextReviewAt().isAfter(now)) {
            return entry;
        }
        return inspectAndResolveIfExpired(orderNumber, entry, knownOrder, now);
    }

    private boolean hasActiveUnresolvedApproval(String orderNumber, Order knownOrder) {
        return getActiveUnresolvedApproval(orderNumber, knownOrder) != null;
    }

    void pruneUnresolvedApprovals() {
        if (unresolvedApprovals.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        for (var mapEntry : unresolvedApprovals.entrySet()) {
            String orderNumber = mapEntry.getKey();
            PendingApproval entry = mapEntry.getValue();
            Order order = orderRepository.findByOrderNumber(orderNumber).orElse(null);
            if (isOrderSettledOrMissing(order)) {
                unresolvedApprovals.remove(orderNumber, entry);
                continue;
            }
            if (!entry.nextReviewAt().isAfter(now)) {
                inspectAndResolveIfExpired(orderNumber, entry, order, now);
            }
        }
    }

    private boolean isOrderSettledOrMissing(Order order) {
        return order == null
                || order.getOrderStatus() != Order.OrderStatusType.PENDING
                || paymentRepository.findByOrder_OrderId(order.getOrderId()).isPresent();
    }

    private PendingApproval inspectAndResolveIfExpired(String orderNumber, PendingApproval entry,
                                                       Order knownOrder, Instant now) {
        Order order = knownOrder != null ? knownOrder : orderRepository.findByOrderNumber(orderNumber).orElse(null);
        if (isOrderSettledOrMissing(order)) {
            unresolvedApprovals.remove(orderNumber, entry);
            return null;
        }

        TossOrderConfirmClient.LookupOutcome outcome =
                tossOrderConfirmClient.inspectPaymentStatus(entry.paymentKey(), orderNumber, order.getFinalPayAmount());
        if (outcome == TossOrderConfirmClient.LookupOutcome.NOT_PAID) {
            unresolvedApprovals.remove(orderNumber, entry);
            return null;
        }

        if (outcome == TossOrderConfirmClient.LookupOutcome.PAID) {
            log.error("만료 재확인 중 PG 결제 완료 주문 발견 - 삭제/취소 차단 유지: orderNumber={}", orderNumber);
        }
        PendingApproval refreshed = entry.deferReview(now.plus(UNRESOLVED_RECHECK_INTERVAL));
        unresolvedApprovals.replace(orderNumber, entry, refreshed);
        return unresolvedApprovals.get(orderNumber);
    }

    private record ValidatedOrderDelivery(
            String ordererName,
            String ordererPhone,
            String postalCode,
            String roadAddress,
            String detailAddress,
            String deliveryMemo
    ) {
        static ValidatedOrderDelivery from(OrderCreateRequest request) {
            String name = stripToEmpty(request.getOrdererName());
            String phone = sanitizePhone(request.getOrdererPhone());
            String email = stripToEmpty(request.getOrdererEmail());
            String postalCode = stripToEmpty(request.getPostalCode());
            String roadAddress = stripToEmpty(request.getRoadAddress());
            String detailAddress = stripToEmpty(request.getDetailAddress());
            String memo = stripToNull(request.getDeliveryMemo());

            require(!name.isEmpty(), "수령인 이름을 입력해 주세요.");
            require(name.length() <= MAX_ORDERER_NAME_LENGTH, "수령인 이름은 " + MAX_ORDERER_NAME_LENGTH + "자 이하로 입력해 주세요.");
            require(!phone.isEmpty(), "수령인 전화번호를 입력해 주세요.");
            require(isValidPhone(phone), "수령인 전화번호는 " + REQUIRED_PHONE_PREFIX + "으로 시작하는 11자리 숫자로 입력해 주세요.");
            require(!email.isEmpty(), "주문자 이메일을 입력해 주세요.");
            require(EMAIL_PATTERN.matcher(email).matches(), "올바른 이메일 형식으로 입력해 주세요.");
            require(!postalCode.isEmpty() && !roadAddress.isEmpty(), "배송지 주소를 입력해 주세요.");
            require(!detailAddress.isEmpty(), "상세 주소를 입력해 주세요.");
            require(postalCode.length() <= MAX_POSTAL_CODE_LENGTH
                            && roadAddress.length() <= MAX_ADDRESS_LENGTH
                            && detailAddress.length() <= MAX_ADDRESS_LENGTH,
                    "배송지 주소 입력 길이가 허용 범위를 초과했습니다.");
            require(memo == null || memo.length() <= MAX_DELIVERY_MEMO_LENGTH,
                    "배송 요청사항은 " + MAX_DELIVERY_MEMO_LENGTH + "자 이하로 입력해 주세요.");

            return new ValidatedOrderDelivery(name, phone, postalCode, roadAddress, detailAddress, memo);
        }

        private static String sanitizePhone(String raw) {
            return raw == null ? "" : raw.replaceAll("[^0-9]", "");
        }

        private static boolean isValidPhone(String digits) {
            return digits.startsWith(REQUIRED_PHONE_PREFIX)
                    && digits.length() == REQUIRED_PHONE_LENGTH;
        }

        private static String stripToEmpty(String raw) {
            return raw == null ? "" : raw.strip();
        }

        private static String stripToNull(String raw) {
            if (raw == null) return null;
            String stripped = raw.strip();
            return stripped.isEmpty() ? null : stripped;
        }

        private static void require(boolean condition, String message) {
            if (!condition) {
                throw new InvalidStateException(message);
            }
        }
    }

    private record PendingApproval(String paymentKey, boolean mismatch, Instant recordedAt, Instant nextReviewAt) {
        PendingApproval deferReview(Instant nextReviewAt) {
            return new PendingApproval(paymentKey, mismatch, recordedAt, nextReviewAt);
        }

        @Override
        public String toString() { return "PendingApproval[redacted]"; }
    }

    private static final class CommittedPaymentStateException extends InvalidStateException {
        private CommittedPaymentStateException(String message) {
            super(message);
        }
    }

    private static final class PaymentAttempt {
        private boolean pgStarted;
        private boolean recovering;
        private CommittedPaymentStateException committedOutcome;
    }
}