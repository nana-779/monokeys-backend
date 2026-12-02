package com.green.keyboard_project.dto.review;

import java.time.LocalDateTime;
import java.util.List;

/** 리뷰 단건 응답 DTO */
public record ReviewResponse(
        int reviewId,
        int productId,
        String productName,
        String productThumbnailUrl,
        boolean productAvailable,
        Integer orderItemId,
        String orderNumber,
        boolean customKeycap,
        String authorName,
        boolean mine,
        int rating,
        String content,
        List<ReviewImageResponse> images,
        boolean edited,
        int editCount,
        boolean canEdit,
        LocalDateTime editDeadline,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {}
