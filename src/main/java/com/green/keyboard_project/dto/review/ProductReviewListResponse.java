package com.green.keyboard_project.dto.review;

import java.util.List;
import java.util.Map;

/** 상품 상세 리뷰 목록 및 평점 요약 응답 DTO */
public record ProductReviewListResponse(
        int productId,
        double averageRating,
        long totalCount,
        long photoReviewCount,
        Map<Integer, Long> ratingCounts,
        List<ReviewResponse> reviews,
        int pageNumber,
        int pageSize,
        long totalElements,
        int totalPages
) {}
