package com.green.keyboard_project.dto.wishlist;

import java.util.List;

public record WishlistPageResponse(
        List<WishlistItemResponse> content,
        int pageNumber,
        int pageSize,
        long totalElements,
        int totalPages
) {
}
