package com.green.keyboard_project.dto.review;

/** 리뷰 첨부 이미지 단건 응답 DTO */
public record ReviewImageResponse(
        int reviewImageId,
        String imageUrl,
        int displayOrder
) {}
