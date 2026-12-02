package com.green.keyboard_project.dto.review;

/** 주문 내역 목록에서 주문별 리뷰 작성 진행 상태를 한 번에 표시하기 위한 요약 DTO */
public record OrderReviewSummaryResponse(
        String orderNumber,
        int totalItemCount,
        int writableCount,
        int writtenCount,
        int deletedCount,
        int buildOnlyCount,
        boolean hasBlockingRefund,
        boolean receiptConfirmed,
        SummaryStatus status
) {
    public enum SummaryStatus {
        WRITABLE,
        PARTIAL_WRITTEN,
        ALL_WRITTEN,
        DELETED,
        NOT_ELIGIBLE_BUILD,
        BLOCKED_BY_REFUND,
        NOT_CONFIRMED
    }
}
