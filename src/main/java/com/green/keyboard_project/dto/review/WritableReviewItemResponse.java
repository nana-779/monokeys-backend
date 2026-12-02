package com.green.keyboard_project.dto.review;

import java.time.LocalDateTime;

/** 작성 가능한 주문 상품 응답 DTO */
public record WritableReviewItemResponse(
        int orderItemId,
        String orderNumber,
        LocalDateTime orderedAt,
        int productId,
        String productName,
        String thumbnailUrl,
        boolean customKeycap,
        int unitPrice,
        int quantity,
        boolean productAvailable
) {}
