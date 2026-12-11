package com.green.keyboard_project.dto.order;

public record BuildPart(
        int productId,
        String productName,
        String partType,
        String thumbnailUrl
) {
    public BuildPart(int productId, String productName) {
        this(productId, productName, null, null);
    }
}
