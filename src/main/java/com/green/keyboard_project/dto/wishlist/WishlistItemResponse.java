package com.green.keyboard_project.dto.wishlist;

import java.time.LocalDateTime;

public record WishlistItemResponse(
        int productId,
        String name,
        int basePrice,
        String thumbnailUrl,
        Status status,
        int stockQuantity,
        LocalDateTime createdAt
) {
    public enum Status {
        ACTIVE, SOLD_OUT, INACTIVE
    }

    // 조회 프로젝션에서 현재 상품의 판매 상태와 재고를 위시리스트 상태로 변환한다.
    public WishlistItemResponse(int productId, String name, int basePrice, String thumbnailUrl,
                                boolean active, int stockQuantity, LocalDateTime createdAt) {
        this(productId, name, basePrice, thumbnailUrl, resolveStatus(active, stockQuantity),
                stockQuantity, createdAt);
    }

    private static Status resolveStatus(boolean active, int stockQuantity) {
        // 판매 중지는 재고 수량과 관계없이 표시한다. 삭제 상품은 목록 쿼리에서 제외된다.
        if (!active) {
            return Status.INACTIVE;
        }
        return stockQuantity > 0 ? Status.ACTIVE : Status.SOLD_OUT;
    }
}
