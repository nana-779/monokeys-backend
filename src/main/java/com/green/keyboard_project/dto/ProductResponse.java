package com.green.keyboard_project.dto;

import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.entity.ProductImage;
import com.green.keyboard_project.entity.ProductImageRole;
import com.green.keyboard_project.entity.ProductSpec;

import java.time.LocalDateTime;
import java.util.List;

public record ProductResponse(
        int productId,
        String categoryName,
        String categoryId,
        String parentCategoryId,
        String name,
        int basePrice,
        int stockQuantity,
        String thumbnailUrl,
        String description,
        boolean active,
        LocalDateTime createdAt,
        String layout,
        String housingMaterial,
        String supportPins,
        Boolean isWireless,
        Integer switchPin,
        String switchType,
        String keycapMaterial,
        List<ProductImageItem> detailImages
) {
    public record ProductImageItem(
            int imageId,
            String imageUrl,
            int displayOrder,
            ProductImageRole imageRole
    ) {}

    public static ProductResponse from(Product product, ProductSpec spec) {
        return from(product, spec, List.of());
    }

    public static ProductResponse from(Product product, ProductSpec spec, List<ProductImage> productImages) {
        Category category = product.getCategory();
        Category parent = category.getParent();
        List<ProductImageItem> detailImageItems = productImages == null
                ? List.of()
                : productImages.stream()
                        .filter(image -> image.getDisplayOrder() > 0)
                        .map(image -> new ProductImageItem(
                                image.getImageId(),
                                image.getImageUrl(),
                                image.getDisplayOrder(),
                                image.getImageRole() == null
                                        ? ProductImageRole.DEFAULT
                                        : image.getImageRole()))
                        .toList();
        return new ProductResponse(
                product.getProductId(),
                category.getName(),
                category.getCategoryId(),
                parent == null ? category.getCategoryId() : parent.getCategoryId(),
                product.getName(),
                product.getBasePrice(),
                product.getStockQuantity(),
                product.getThumbnailUrl(),
                product.getDescription(),
                product.isActive(),
                product.getCreatedAt(),
                spec == null ? null : spec.getLayout(),
                spec == null ? null : spec.getHousingMaterial(),
                spec == null ? null : spec.getSupportPins(),
                spec == null ? null : spec.getIsWireless(),
                spec == null ? null : spec.getSwitchPin(),
                spec == null ? null : spec.getSwitchType(),
                spec == null ? null : spec.getKeycapMaterial(),
                detailImageItems);
    }
}
