package com.green.keyboard_project.dto.review;

import com.green.keyboard_project.entity.Order.OrderStatusType;

import java.util.List;

/** 주문 상세 화면용 품목별 리뷰 자격 및 상태 응답 DTO */
public record OrderReviewStatusResponse(
        String orderNumber,
        OrderStatusType orderStatus,
        boolean confirmed,
        boolean receiptConfirmed,
        boolean hasBlockingRefund,
        List<ItemStatus> items
) {
    public enum EligibilityStatus {
        NOT_ELIGIBLE_BUILD,
        NOT_CONFIRMED,
        BLOCKED_BY_REFUND,
        WRITABLE,
        WRITTEN,
        DELETED
    }

    public record ItemStatus(
            int orderItemId,
            Integer productId,
            String productName,
            String thumbnailUrl,
            boolean customKeycap,
            boolean buildItem,
            EligibilityStatus status,
            boolean writable,
            ReviewResponse review
    ) {}
}
