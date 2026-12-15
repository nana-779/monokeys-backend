package com.green.keyboard_project.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.green.keyboard_project.dto.review.*;
import com.green.keyboard_project.dto.review.OrderReviewStatusResponse.EligibilityStatus;
import com.green.keyboard_project.dto.review.OrderReviewStatusResponse.ItemStatus;
import com.green.keyboard_project.entity.*;
import com.green.keyboard_project.exceptions.AuthorizationFailureException;
import com.green.keyboard_project.exceptions.InvalidProductImageException;
import com.green.keyboard_project.exceptions.InvalidStateException;
import com.green.keyboard_project.exceptions.ResourceConflictException;
import com.green.keyboard_project.exceptions.ResourceNotFoundException;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.RefundRepository;
import com.green.keyboard_project.repository.ReviewImageRepository;
import com.green.keyboard_project.repository.ReviewRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.repository.orders.OrderDeliveryRepository;
import com.green.keyboard_project.repository.orders.OrderItemRepository;
import com.green.keyboard_project.repository.orders.OrderRepository;
import com.green.keyboard_project.repository.payment.PaymentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 실구매 기반 상품 리뷰(단품·커스텀 키캡, 1회/24시간 수정 제한, 소프트 삭제) 서비스 */
@Service
@RequiredArgsConstructor
public class ReviewService {

    public static final int MAX_IMAGES = 5;
    public static final int MAX_EDIT_COUNT = 1;
    public static final long EDIT_WINDOW_HOURS = 24;
    public static final int MIN_CONTENT_LENGTH = 10;
    public static final int MAX_CONTENT_LENGTH = 1000;
    private static final int MIN_MEANINGFUL_CHARS = 5;
    private static final Pattern EXCESSIVE_NEWLINES = Pattern.compile("[ \\t]*\\n(?:[ \\t]*\\n){2,}");
    private static final Pattern REPEATED_CHAR_SPAM = Pattern.compile("(\\S)\\1{7,}");
    private static final Pattern MEANINGFUL_CHAR = Pattern.compile("[가-힣a-zA-Z0-9]");
    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");

    private final ReviewRepository reviewRepository;
    private final ReviewImageRepository reviewImageRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final OrderDeliveryRepository orderDeliveryRepository;
    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;
    private final ProductImageStorageService imageStorageService;
    private final ReviewSummaryService reviewSummaryService;
    private final CatalogCacheEvictor catalogCacheEvictor;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 리뷰 첨부 이미지를 저장합니다. */
    @Transactional(readOnly = true)
    public ReviewImageUploadResponse uploadImage(Integer userId, MultipartFile image) {
        User actor = requireActiveUser(userId);
        String imageUrl = imageStorageService.storeReviewImage(image, actor.getUserId());
        return new ReviewImageUploadResponse(imageUrl);
    }

    /** 작성·수정 중 취소로 리뷰에 연결되지 않은 고아 리뷰 이미지를 삭제합니다. */
    @Transactional(readOnly = true)
    public boolean deleteUnreferencedImage(Integer userId, String imageUrl) {
        User actor = requireActiveUser(userId);
        Optional<String> filenameOpt = imageStorageService.extractReviewFilename(imageUrl);
        if (filenameOpt.isEmpty()) {
            return false;
        }
        String filename = filenameOpt.get();
        String normalizedUrl = imageStorageService.reviewImageUrl(filename);
        if (reviewImageRepository.existsByImageUrl(normalizedUrl)) {
            return false;
        }
        if (!imageStorageService.assertTempImageOwnedByIfPresent("/uploads/reviews/", filename, actor.getUserId())) {
            return false;
        }
        imageStorageService.deleteByUrl(normalizedUrl);
        return true;
    }

    /** 구매 확정된 단품·커스텀 키캡 주문 상품에 리뷰를 등록합니다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReviewResponse createReview(Integer userId, ReviewCreateRequest request) {
        User author = requireActiveUser(userId);
        OrderItem orderItem = reviewRepository.findOrderItemByIdForUpdate(request.getOrderItemId())
                .orElseThrow(() -> new ResourceNotFoundException("주문 상품 정보를 찾을 수 없습니다."));
        Order order = orderItem.getOrder();

        if (order.getUser() == null || !Objects.equals(order.getUser().getUserId(), author.getUserId())) {
            throw new AuthorizationFailureException("본인의 주문 상품에만 리뷰를 작성할 수 있습니다.");
        }
        if (!isReviewableTarget(orderItem)) {
            throw new InvalidStateException("커스텀 키보드(수동/자동 빌드) 상품은 리뷰를 작성할 수 없습니다. 단품 및 커스텀 키캡만 리뷰 작성이 가능합니다.");
        }
        validateOrderEligibilityForReview(order, orderItem);

        reviewRepository.findByOrderItem_OrderItemId(orderItem.getOrderItemId()).ifPresent(existing -> {
            if (existing.getDeletedAt() != null) {
                throw new ResourceConflictException("삭제한 리뷰의 주문 상품은 다시 작성할 수 없습니다.");
            }
            throw new ResourceConflictException("이미 해당 주문 상품에 대한 리뷰를 작성하셨습니다.");
        });

        String content = normalizeContent(request.getContent());
        List<String> resolvedUrls = resolveImageUrls(author.getUserId(), request.getImageUrls(), Map.of());
        LocalDateTime now = now();

        Review review = new Review();
        review.setProduct(orderItem.getProduct());
        review.setUser(author);
        review.setOrderItem(orderItem);
        review.setRating(request.getRating());
        review.setContent(content);
        review.setEditCount(0);
        review.setCreatedAt(now);
        review.setUpdatedAt(now);
        review.setDeletedAt(null);

        Review saved = reviewRepository.saveAndFlush(review);
        List<ReviewImage> savedImages = saveReviewImages(saved, resolvedUrls);
        catalogCacheEvictor.evictProductReviewSummaryAfterCommit(saved.getProduct().getProductId());
        return toResponse(saved, savedImages, author.getUserId(), now, false);
    }

    /** 작성 후 24시간 이내·최초 1회에 한해 리뷰 내용과 이미지만 수정합니다. (별점은 변경 불가) */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReviewResponse updateReview(Integer userId, int reviewId, ReviewUpdateRequest request) {
        User user = requireActiveUser(userId);
        Review review = reviewRepository.findByIdForUpdate(reviewId)
                .orElseThrow(() -> new ResourceNotFoundException("리뷰를 찾을 수 없습니다."));

        if (review.getUser() == null || !Objects.equals(review.getUser().getUserId(), user.getUserId())) {
            throw new AuthorizationFailureException("본인이 작성한 리뷰만 수정할 수 있습니다.");
        }
        if (review.getDeletedAt() != null) {
            throw new InvalidStateException("삭제된 리뷰는 수정할 수 없습니다.");
        }
        if (review.getEditCount() >= MAX_EDIT_COUNT) {
            throw new InvalidStateException("리뷰는 최초 1회만 수정할 수 있습니다.");
        }
        LocalDateTime now = now();
        if (now.isAfter(review.getCreatedAt().plusHours(EDIT_WINDOW_HOURS))) {
            throw new InvalidStateException("리뷰 작성 후 24시간이 지나 수정할 수 없습니다.");
        }
        if (request.getRating() != null && !Objects.equals(request.getRating(), review.getRating())) {
            throw new InvalidStateException("리뷰 수정 시 별점은 변경할 수 없습니다.");
        }

        String content = normalizeContent(request.getContent());
        List<ReviewImage> existingImages = reviewImageRepository.findByReview_ReviewIdOrderByDisplayOrderAsc(reviewId);
        List<ReviewImage> finalImages = existingImages;

        if (request.getImageUrls() != null) {
            Map<String, String> existingUrlByNormalized = new LinkedHashMap<>();
            for (ReviewImage existing : existingImages) {
                String normalized = canonicalOrRaw(existing.getImageUrl());
                existingUrlByNormalized.put(normalized, existing.getImageUrl());
            }
            List<String> resolvedUrls = resolveImageUrls(user.getUserId(), request.getImageUrls(), existingUrlByNormalized);

            reviewImageRepository.deleteAllByReviewId(reviewId);
            finalImages = saveReviewImages(review, resolvedUrls);

            Set<String> keptNormalized = new HashSet<>(resolvedUrls);
            List<String> removedUrls = existingImages.stream()
                    .map(ReviewImage::getImageUrl)
                    .filter(url -> !keptNormalized.contains(canonicalOrRaw(url)))
                    .toList();
            deleteFilesAfterCommit(removedUrls);
        }

        review.setContent(content);
        review.setEditCount(review.getEditCount() + 1);
        review.setUpdatedAt(now);
        if (review.getProduct() != null) {
            catalogCacheEvictor.evictProductReviewSummaryAfterCommit(review.getProduct().getProductId());
        }

        return toResponse(review, finalImages, user.getUserId(), now, false);
    }

    /** 본인 리뷰를 소프트 삭제합니다. (order_item_id UNIQUE 유지로 삭제 후 재작성 차단) */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteReview(Integer userId, int reviewId) {
        User user = requireActiveUser(userId);
        Review review = reviewRepository.findByIdForUpdate(reviewId)
                .orElseThrow(() -> new ResourceNotFoundException("리뷰를 찾을 수 없습니다."));

        if (review.getUser() == null || !Objects.equals(review.getUser().getUserId(), user.getUserId())) {
            throw new AuthorizationFailureException("본인이 작성한 리뷰만 삭제할 수 있습니다.");
        }
        if (review.getDeletedAt() != null) {
            throw new InvalidStateException("이미 삭제된 리뷰입니다.");
        }

        List<ReviewImage> existingImages = reviewImageRepository.findByReview_ReviewIdOrderByDisplayOrderAsc(reviewId);
        List<String> removedUrls = existingImages.stream().map(ReviewImage::getImageUrl).toList();
        if (!existingImages.isEmpty()) {
            reviewImageRepository.deleteAllByReviewId(reviewId);
        }

        LocalDateTime now = now();
        review.setDeletedAt(now);
        review.setUpdatedAt(now);
        deleteFilesAfterCommit(removedUrls);
        if (review.getProduct() != null) {
            catalogCacheEvictor.evictProductReviewSummaryAfterCommit(review.getProduct().getProductId());
        }
    }

    /** 상품별 공개 리뷰 목록과 평점 요약 정보를 조회합니다. */
    @Transactional(readOnly = true)
    public ProductReviewListResponse getProductReviews(
            int productId,
            Integer viewerUserId,
            String sort,
            boolean photoOnly,
            int page,
            int size
    ) {
        ReviewSummaryService.ProductReviewSummary summary = reviewSummaryService.getProductReviewSummary(productId);

        int safePage = Math.max(0, page);
        int safeSize = Math.min(50, Math.max(1, size));
        Pageable pageable = PageRequest.of(safePage, safeSize, resolveProductReviewSort(sort));

        Page<Review> reviewPage = photoOnly
                ? reviewRepository.findActivePhotoReviewsByProductId(productId, pageable)
                : reviewRepository.findActiveByProductId(productId, pageable);

        List<ReviewResponse> items = mapReviews(reviewPage.getContent(), viewerUserId, true);
        return new ProductReviewListResponse(
                productId,
                summary.averageRating(),
                summary.totalCount(),
                summary.photoReviewCount(),
                summary.ratingCounts(),
                items,
                reviewPage.getNumber(),
                reviewPage.getSize(),
                reviewPage.getTotalElements(),
                reviewPage.getTotalPages()
        );
    }

    /** 로그인 회원이 작성한 미삭제 리뷰 목록을 조회합니다. */
    @Transactional(readOnly = true)
    public ReviewListResponse getMyReviews(Integer userId, int page, int size) {
        User user = requireActiveUser(userId);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(50, Math.max(1, size));
        Pageable pageable = PageRequest.of(
                safePage,
                safeSize,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("reviewId"))
        );
        Page<Review> reviewPage = reviewRepository.findActiveByUserId(user.getUserId(), pageable);
        List<ReviewResponse> items = mapReviews(reviewPage.getContent(), user.getUserId(), false);
        return new ReviewListResponse(
                items,
                reviewPage.getNumber(),
                reviewPage.getSize(),
                reviewPage.getTotalElements(),
                reviewPage.getTotalPages()
        );
    }

    /** 로그인 회원이 지금 바로 리뷰를 작성할 수 있는 구매 확정 주문 상품 목록을 조회합니다. */
    @Transactional(readOnly = true)
    public List<WritableReviewItemResponse> getWritableReviewItems(Integer userId) {
        User user = requireActiveUser(userId);
        List<OrderItem> items = reviewRepository.findWritableOrderItemsByUserId(user.getUserId());
        if (items.isEmpty()) {
            return List.of();
        }
        List<Integer> itemIds = items.stream().map(OrderItem::getOrderItemId).toList();
        Map<Integer, Integer> refundedQtyByItemId = new HashMap<>();
        for (Object[] row : reviewRepository.findRefundedQuantitiesByOrderItemIds(itemIds)) {
            refundedQtyByItemId.put(((Number) row[0]).intValue(), ((Number) row[1]).intValue());
        }
        return items.stream()
                .map(item -> {
                    Product product = item.getProduct();
                    Order order = item.getOrder();
                    int remainingQuantity = Math.max(0, item.getQuantity() - refundedQtyByItemId.getOrDefault(item.getOrderItemId(), 0));
                    return new WritableReviewItemResponse(
                            item.getOrderItemId(),
                            order.getOrderNumber(),
                            order.getOrderedAt() != null ? order.getOrderedAt() : order.getCreatedAt(),
                            product.getProductId(),
                            item.getProductNameSnapshot(),
                            extractThumbnailUrl(item, product),
                            isCustomKeycapItem(item),
                            item.getOrderedPrice(),
                            remainingQuantity,
                            isProductAvailable(product)
                    );
                })
                .toList();
    }

    /** 주문 상세 화면에서 품목별 리뷰 작성 가능 여부 및 작성된 리뷰 상태를 반환합니다. */
    @Transactional(readOnly = true)
    public OrderReviewStatusResponse getOrderReviewStatuses(Integer userId, String orderNumber) {
        User user = requireActiveUser(userId);
        Order order = orderRepository.findByOrderNumberAndUser_UserIdAndUser_IsDeletedFalse(orderNumber, user.getUserId())
                .orElseThrow(() -> new ResourceNotFoundException("주문을 찾을 수 없습니다."));

        OrderDelivery delivery = orderDeliveryRepository.findByOrder_OrderId(order.getOrderId()).orElse(null);
        Payment payment = paymentRepository.findByOrder_OrderId(order.getOrderId()).orElse(null);

        boolean confirmed = order.getOrderStatus() == Order.OrderStatusType.CONFIRMED;
        boolean receiptConfirmed = delivery != null
                && delivery.getDeliveryStatus() == OrderDelivery.DeliveryStatusType.DELIVERED
                && delivery.getReceiptConfirmedAt() != null;
        boolean paid = payment != null
                && payment.getPaymentStatus() == Payment.PaymentStatusType.PAID
                && payment.getCancelledAt() == null;
        List<Refund> blockingRefunds = payment == null
                ? List.of()
                : refundRepository.findByPayment_PaymentIdOrderByRequestedAtDesc(payment.getPaymentId()).stream()
                .filter(refund -> isBlockingRefundStatus(refund.getStatus()))
                .toList();
        boolean hasBlockingRefund = !blockingRefunds.isEmpty();

        List<OrderItem> items = orderItemRepository.findMyOrderItems(List.of(order.getOrderId()));
        List<Integer> itemIds = items.stream().map(OrderItem::getOrderItemId).toList();
        Map<Integer, Review> reviewsByItemId = itemIds.isEmpty()
                ? Map.of()
                : reviewRepository.findByOrderItem_OrderItemIdIn(itemIds).stream()
                .collect(Collectors.toMap(r -> r.getOrderItem().getOrderItemId(), r -> r));

        List<Review> activeReviews = reviewsByItemId.values().stream()
                .filter(r -> r.getDeletedAt() == null)
                .toList();
        Map<Integer, List<ReviewImage>> imagesByReviewId = loadImagesByReviewId(activeReviews);
        LocalDateTime now = now();

        List<ItemStatus> itemStatuses = new ArrayList<>();
        for (OrderItem item : items) {
            boolean buildItem = item.getManualBuild() != null || item.getAutoBuild() != null || item.getProduct() == null;
            boolean customKeycap = isCustomKeycapItem(item);
            Integer productId = item.getProduct() != null ? item.getProduct().getProductId() : null;
            String thumbnailUrl = extractThumbnailUrl(item, item.getProduct());

            Review existing = reviewsByItemId.get(item.getOrderItemId());
            if (existing != null) {
                if (existing.getDeletedAt() != null) {
                    itemStatuses.add(new ItemStatus(
                            item.getOrderItemId(), productId, item.getProductNameSnapshot(), thumbnailUrl,
                            customKeycap, buildItem, EligibilityStatus.DELETED, false, null
                    ));
                } else {
                    ReviewResponse reviewDto = toResponse(
                            existing,
                            imagesByReviewId.getOrDefault(existing.getReviewId(), List.of()),
                            user.getUserId(),
                            now,
                            false
                    );
                    itemStatuses.add(new ItemStatus(
                            item.getOrderItemId(), productId, item.getProductNameSnapshot(), thumbnailUrl,
                            customKeycap, buildItem, EligibilityStatus.WRITTEN, false, reviewDto
                    ));
                }
                continue;
            }

            if (buildItem) {
                itemStatuses.add(new ItemStatus(
                        item.getOrderItemId(), productId, item.getProductNameSnapshot(), thumbnailUrl,
                        false, true, EligibilityStatus.NOT_ELIGIBLE_BUILD, false, null
                ));
                continue;
            }

            if (payment != null && isItemBlockedByRefund(blockingRefunds, item)) {
                itemStatuses.add(new ItemStatus(
                        item.getOrderItemId(), productId, item.getProductNameSnapshot(), thumbnailUrl,
                        customKeycap, false, EligibilityStatus.BLOCKED_BY_REFUND, false, null
                ));
                continue;
            }

            boolean writable = confirmed && receiptConfirmed && paid;
            itemStatuses.add(new ItemStatus(
                    item.getOrderItemId(),
                    productId,
                    item.getProductNameSnapshot(),
                    thumbnailUrl,
                    customKeycap,
                    false,
                    writable ? EligibilityStatus.WRITABLE : EligibilityStatus.NOT_CONFIRMED,
                    writable,
                    null
            ));
        }

        return new OrderReviewStatusResponse(
                order.getOrderNumber(),
                order.getOrderStatus(),
                confirmed,
                receiptConfirmed,
                hasBlockingRefund,
                itemStatuses
        );
    }

    /** 주문 내역(/mypage/orders) 목록용 구매 확정 주문별 리뷰 진행 요약을 일괄 조회합니다. */
    @Transactional(readOnly = true)
    public List<OrderReviewSummaryResponse> getMyOrderReviewSummaries(Integer userId) {
        User user = requireActiveUser(userId);
        List<Object[]> rows = reviewRepository.findConfirmedOrderMetaByUserId(user.getUserId());
        if (rows.isEmpty()) {
            return List.of();
        }

        List<Integer> orderIds = new ArrayList<>(rows.size());
        List<Integer> paymentIds = new ArrayList<>();
        for (Object[] row : rows) {
            orderIds.add(((Number) row[0]).intValue());
            if (row[4] != null) {
                paymentIds.add(((Number) row[4]).intValue());
            }
        }

        Set<Integer> blockedPaymentIds = paymentIds.isEmpty()
                ? Set.of()
                : new HashSet<>(reviewRepository.findPaymentIdsWithBlockingRefund(paymentIds));

        Map<Integer, List<Refund>> blockingRefundsByPaymentId = blockedPaymentIds.isEmpty()
                ? Map.of()
                : refundRepository.findByPayment_PaymentIdIn(blockedPaymentIds).stream()
                .filter(refund -> isBlockingRefundStatus(refund.getStatus()))
                .collect(Collectors.groupingBy(refund -> refund.getPayment().getPaymentId()));

        List<OrderItem> allItems = orderItemRepository.findMyOrderItems(orderIds);
        Map<Integer, List<OrderItem>> itemsByOrderId = new HashMap<>();
        List<Integer> itemIds = new ArrayList<>(allItems.size());
        for (OrderItem item : allItems) {
            itemsByOrderId.computeIfAbsent(item.getOrder().getOrderId(), k -> new ArrayList<>()).add(item);
            itemIds.add(item.getOrderItemId());
        }

        Map<Integer, Review> reviewsByItemId = itemIds.isEmpty()
                ? Map.of()
                : reviewRepository.findByOrderItem_OrderItemIdIn(itemIds).stream()
                .collect(Collectors.toMap(r -> r.getOrderItem().getOrderItemId(), r -> r));

        List<OrderReviewSummaryResponse> summaries = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            int orderId = ((Number) row[0]).intValue();
            String orderNumber = (String) row[1];
            OrderDelivery.DeliveryStatusType deliveryStatus = (OrderDelivery.DeliveryStatusType) row[2];
            LocalDateTime receiptConfirmedAt = (LocalDateTime) row[3];
            Integer paymentId = row[4] != null ? ((Number) row[4]).intValue() : null;
            Payment.PaymentStatusType paymentStatus = (Payment.PaymentStatusType) row[5];
            LocalDateTime cancelledAt = (LocalDateTime) row[6];

            boolean receiptConfirmed = deliveryStatus == OrderDelivery.DeliveryStatusType.DELIVERED
                    && receiptConfirmedAt != null;
            boolean paid = paymentStatus == Payment.PaymentStatusType.PAID && cancelledAt == null;
            boolean hasBlockingRefund = paymentId != null && blockedPaymentIds.contains(paymentId);
            boolean orderEligible = receiptConfirmed && paid;

            List<OrderItem> items = itemsByOrderId.getOrDefault(orderId, List.of());
            int writableCount = 0;
            int writtenCount = 0;
            int deletedCount = 0;
            int buildOnlyCount = 0;

            for (OrderItem item : items) {
                Review existing = reviewsByItemId.get(item.getOrderItemId());
                if (existing != null) {
                    if (existing.getDeletedAt() != null) {
                        deletedCount++;
                    } else {
                        writtenCount++;
                    }
                    continue;
                }
                if (!isReviewableTarget(item)) {
                    buildOnlyCount++;
                    continue;
                }
                if (orderEligible && (paymentId == null || !isItemBlockedByRefund(blockingRefundsByPaymentId.getOrDefault(paymentId, List.of()), item))) {
                    writableCount++;
                }
            }

            OrderReviewSummaryResponse.SummaryStatus summaryStatus;
            if (writableCount > 0 && writtenCount > 0) {
                summaryStatus = OrderReviewSummaryResponse.SummaryStatus.PARTIAL_WRITTEN;
            } else if (writableCount > 0) {
                summaryStatus = OrderReviewSummaryResponse.SummaryStatus.WRITABLE;
            } else if (writtenCount > 0) {
                summaryStatus = OrderReviewSummaryResponse.SummaryStatus.ALL_WRITTEN;
            } else if (deletedCount > 0) {
                summaryStatus = OrderReviewSummaryResponse.SummaryStatus.DELETED;
            } else if (hasBlockingRefund) {
                summaryStatus = OrderReviewSummaryResponse.SummaryStatus.BLOCKED_BY_REFUND;
            } else if (!items.isEmpty() && buildOnlyCount == items.size()) {
                summaryStatus = OrderReviewSummaryResponse.SummaryStatus.NOT_ELIGIBLE_BUILD;
            } else {
                summaryStatus = OrderReviewSummaryResponse.SummaryStatus.NOT_CONFIRMED;
            }

            summaries.add(new OrderReviewSummaryResponse(
                    orderNumber,
                    items.size(),
                    writableCount,
                    writtenCount,
                    deletedCount,
                    buildOnlyCount,
                    hasBlockingRefund,
                    receiptConfirmed,
                    summaryStatus
            ));
        }
        return summaries;
    }

    private User requireActiveUser(Integer userId) {
        if (userId == null) {
            throw new UnauthenticatedException("로그인이 필요합니다.");
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UnauthenticatedException("회원 정보를 확인할 수 없습니다."));
        if (user.isDeleted()) {
            throw new UnauthenticatedException("탈퇴한 회원은 이용할 수 없습니다.");
        }
        return user;
    }

    private void validateOrderEligibilityForReview(Order order, OrderItem item) {
        if (order.getOrderStatus() != Order.OrderStatusType.CONFIRMED) {
            throw new InvalidStateException("구매 확정된 주문 상품만 리뷰를 작성할 수 있습니다.");
        }
        OrderDelivery delivery = orderDeliveryRepository.findByOrder_OrderId(order.getOrderId())
                .orElseThrow(() -> new InvalidStateException("배송 및 수령 확인이 완료된 주문만 리뷰를 작성할 수 있습니다."));
        if (delivery.getDeliveryStatus() != OrderDelivery.DeliveryStatusType.DELIVERED
                || delivery.getReceiptConfirmedAt() == null) {
            throw new InvalidStateException("수령 확인 및 구매 확정 후 리뷰를 작성할 수 있습니다.");
        }
        Payment payment = paymentRepository.findByOrder_OrderId(order.getOrderId())
                .orElseThrow(() -> new InvalidStateException("결제 완료된 주문만 리뷰를 작성할 수 있습니다."));
        if (payment.getPaymentStatus() != Payment.PaymentStatusType.PAID || payment.getCancelledAt() != null) {
            throw new InvalidStateException("결제 취소된 주문에는 리뷰를 작성할 수 없습니다.");
        }
        if (isItemBlockedByRefund(payment.getPaymentId(), item)) {
            throw new InvalidStateException("취소·반품 또는 환불 이력이 있는 상품은 리뷰를 작성할 수 없습니다.");
        }
    }

    private boolean isItemBlockedByRefund(int paymentId, OrderItem item) {
        List<Refund> blockingRefunds = refundRepository.findByPayment_PaymentIdOrderByRequestedAtDesc(paymentId).stream()
                .filter(refund -> isBlockingRefundStatus(refund.getStatus()))
                .toList();
        return isItemBlockedByRefund(blockingRefunds, item);
    }

    private boolean isItemBlockedByRefund(List<Refund> blockingRefunds, OrderItem item) {
        if (blockingRefunds.isEmpty()) {
            return false;
        }
        if (blockingRefunds.stream().anyMatch(refund -> refund.getLines() == null || refund.getLines().isEmpty())) {
            return true;
        }
        int refundedQty = blockingRefunds.stream()
                .map(refund -> refund.getLines().get(item.getOrderItemId()))
                .filter(java.util.Objects::nonNull)
                .mapToInt(Refund.Line::getQuantity)
                .sum();
        return refundedQty >= item.getQuantity();
    }

    private static boolean isBlockingRefundStatus(Refund.RefundStatusType status) {
        return status == Refund.RefundStatusType.REQUESTED
                || status == Refund.RefundStatusType.PENDING_APPROVAL
                || status == Refund.RefundStatusType.AWAITING_RETURN
                || status == Refund.RefundStatusType.COMPLETED;
    }

    private boolean isReviewableTarget(OrderItem item) {
        return item.getProduct() != null && item.getManualBuild() == null && item.getAutoBuild() == null;
    }

    private boolean isCustomKeycapItem(OrderItem item) {
        return item.getCustomDesignData() != null && !item.getCustomDesignData().isBlank();
    }

    private boolean isProductAvailable(Product product) {
        return product != null && !product.isDeleted() && product.isActive() && product.getStockQuantity() > 0;
    }

    private String normalizeContent(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidStateException("리뷰 내용을 입력해 주세요.");
        }
        String unified = raw.replace("\r\n", "\n").replace("\r", "\n").strip();
        String trimmed = EXCESSIVE_NEWLINES.matcher(unified).replaceAll("\n\n");
        if (trimmed.length() > MAX_CONTENT_LENGTH) {
            throw new InvalidStateException("리뷰 내용은 1000자 이하로 입력해 주세요.");
        }
        long nonWhitespaceCount = trimmed.chars().filter(ch -> !Character.isWhitespace(ch)).count();
        long meaningfulCount = MEANINGFUL_CHAR.matcher(trimmed).results().count();
        if (nonWhitespaceCount < MIN_CONTENT_LENGTH || meaningfulCount < MIN_MEANINGFUL_CHARS) {
            throw new InvalidStateException("리뷰 내용은 공백·기호 제외 최소 10자 이상 입력해 주세요.");
        }
        if (REPEATED_CHAR_SPAM.matcher(trimmed).find()) {
            throw new InvalidStateException("같은 문자나 기호를 과도하게 반복한 내용은 등록할 수 없습니다.");
        }
        return trimmed;
    }

    private List<String> resolveImageUrls(int userId, List<String> rawUrls, Map<String, String> existingUrlByNormalized) {
        if (rawUrls == null || rawUrls.isEmpty()) {
            return List.of();
        }
        List<String> resolved = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String raw : rawUrls) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String normalizedCandidate = canonicalOrRaw(raw.trim());
            String verifiedUrl;
            if (existingUrlByNormalized.containsKey(normalizedCandidate)) {
                verifiedUrl = normalizedCandidate;
            } else {
                verifiedUrl = imageStorageService.normalizeAndVerifyReviewImageUrl(raw);
                if (isImageReferenced(verifiedUrl)) {
                    throw new InvalidProductImageException("이미 다른 리뷰에서 사용 중인 이미지입니다.");
                }
                String filename = imageStorageService.extractReviewFilename(verifiedUrl)
                        .orElseThrow(() -> new InvalidProductImageException("유효하지 않은 리뷰 이미지 경로입니다."));
                imageStorageService.assertTempImageOwnedByIfPresent("/uploads/reviews/", filename, userId);
            }
            if (seen.add(verifiedUrl)) {
                resolved.add(verifiedUrl);
            }
            if (resolved.size() > MAX_IMAGES) {
                throw new InvalidProductImageException("리뷰 이미지는 최대 5장까지 첨부할 수 있습니다.");
            }
        }
        return resolved;
    }

    private String canonicalOrRaw(String url) {
        return imageStorageService.extractReviewFilename(url)
                .map(imageStorageService::reviewImageUrl)
                .orElse(url);
    }

    private List<ReviewImage> saveReviewImages(Review review, List<String> imageUrls) {
        if (imageUrls == null || imageUrls.isEmpty()) {
            return List.of();
        }
        List<ReviewImage> entities = new ArrayList<>();
        for (int i = 0; i < imageUrls.size(); i++) {
            ReviewImage entity = new ReviewImage();
            entity.setReview(review);
            entity.setImageUrl(imageUrls.get(i));
            entity.setDisplayOrder(i);
            entities.add(entity);
        }
        return reviewImageRepository.saveAllAndFlush(entities);
    }

    private boolean isImageReferenced(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        String canonical = canonicalOrRaw(url);
        if (reviewImageRepository.existsByImageUrl(canonical)) {
            return true;
        }
        return !canonical.equals(url) && reviewImageRepository.existsByImageUrl(url);
    }

    private void deleteFilesAfterCommit(Collection<String> urls) {
        if (urls == null || urls.isEmpty()) return;
        List<String> targets = urls.stream()
                .filter(Objects::nonNull)
                .distinct()
                .filter(url -> !isImageReferenced(url))
                .toList();
        if (targets.isEmpty()) return;
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    targets.forEach(imageStorageService::deleteByUrl);
                }
            });
        } else {
            targets.forEach(imageStorageService::deleteByUrl);
        }
    }

    private List<ReviewResponse> mapReviews(List<Review> reviews, Integer viewerUserId, boolean maskAuthor) {
        if (reviews.isEmpty()) {
            return List.of();
        }
        Map<Integer, List<ReviewImage>> imagesByReviewId = loadImagesByReviewId(reviews);
        LocalDateTime now = now();
        return reviews.stream()
                .map(r -> toResponse(r, imagesByReviewId.getOrDefault(r.getReviewId(), List.of()), viewerUserId, now, maskAuthor))
                .toList();
    }

    private Map<Integer, List<ReviewImage>> loadImagesByReviewId(List<Review> reviews) {
        if (reviews.isEmpty()) {
            return Map.of();
        }
        List<Integer> reviewIds = reviews.stream().map(Review::getReviewId).toList();
        return reviewImageRepository.findByReview_ReviewIdInOrderByDisplayOrderAsc(reviewIds).stream()
                .collect(Collectors.groupingBy(img -> img.getReview().getReviewId()));
    }

    private ReviewResponse toResponse(
            Review review,
            List<ReviewImage> images,
            Integer viewerUserId,
            LocalDateTime now,
            boolean maskAuthor
    ) {
        Product product = review.getProduct();
        OrderItem orderItem = review.getOrderItem();
        User author = review.getUser();
        boolean mine = viewerUserId != null && author != null && Objects.equals(author.getUserId(), viewerUserId);
        LocalDateTime editDeadline = review.getCreatedAt().plusHours(EDIT_WINDOW_HOURS);
        boolean canEdit = mine
                && review.getDeletedAt() == null
                && review.getEditCount() < MAX_EDIT_COUNT
                && !now.isAfter(editDeadline);

        String displayAuthor = resolveAuthorName(author, maskAuthor);
        boolean exposeOrderInfo = mine || !maskAuthor;
        List<ReviewImageResponse> imageDtos = images.stream()
                .map(img -> new ReviewImageResponse(img.getReviewImageId(), img.getImageUrl(), img.getDisplayOrder()))
                .toList();

        return new ReviewResponse(
                review.getReviewId(),
                product.getProductId(),
                orderItem.getProductNameSnapshot(),
                extractThumbnailUrl(orderItem, product),
                isProductAvailable(product),
                exposeOrderInfo ? orderItem.getOrderItemId() : null,
                exposeOrderInfo ? orderItem.getOrder().getOrderNumber() : null,
                isCustomKeycapItem(orderItem),
                displayAuthor,
                mine,
                review.getRating(),
                review.getContent(),
                imageDtos,
                review.getEditCount() > 0,
                review.getEditCount(),
                canEdit,
                editDeadline,
                review.getCreatedAt(),
                review.getUpdatedAt()
        );
    }

    private String resolveAuthorName(User author, boolean maskAuthor) {
        if (author == null || author.isDeleted()) {
            return "탈퇴한 회원";
        }
        String raw = author.getName() == null ? "" : author.getName().strip();
        if (raw.isEmpty()) {
            return "구매자";
        }
        if (!maskAuthor) {
            return raw;
        }
        if (raw.length() == 1) {
            return "*";
        }
        if (raw.length() == 2) {
            return raw.charAt(0) + "*";
        }
        return raw.charAt(0) + "*".repeat(raw.length() - 2) + raw.charAt(raw.length() - 1);
    }

    private String extractThumbnailUrl(OrderItem item, Product product) {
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
        return product != null ? product.getThumbnailUrl() : null;
    }

    private Sort resolveProductReviewSort(String sort) {
        if (sort == null) {
            return Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("reviewId"));
        }
        return switch (sort.trim().toLowerCase(Locale.ROOT)) {
            case "rating_desc" -> Sort.by(Sort.Order.desc("rating"), Sort.Order.desc("createdAt"), Sort.Order.desc("reviewId"));
            case "rating_asc" -> Sort.by(Sort.Order.asc("rating"), Sort.Order.desc("createdAt"), Sort.Order.desc("reviewId"));
            default -> Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("reviewId"));
        };
    }

    private LocalDateTime now() {
        return LocalDateTime.now(KOREA);
    }
}
