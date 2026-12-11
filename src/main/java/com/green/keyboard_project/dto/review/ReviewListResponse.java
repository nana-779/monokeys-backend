package com.green.keyboard_project.dto.review;

import java.util.List;

/** 내 리뷰 목록 페이지 응답 DTO */
public record ReviewListResponse(
        List<ReviewResponse> reviews,
        int pageNumber,
        int pageSize,
        long totalElements,
        int totalPages
) {}
