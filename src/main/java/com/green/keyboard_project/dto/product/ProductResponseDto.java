package com.green.keyboard_project.dto.product;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 캐시에 저장되는 응답 DTO이므로 세터 없이 불변 리스트 복사본만 보관합니다. */
@Getter
@NoArgsConstructor
public class ProductResponseDto {
    private String id;
    private String name;
    private String slug;
    private int basePrice;
    private String category; // 'housing' | 'pcb' | 'switches' | 'keycaps'
    private String partType; // 'HOUSING' | 'PCB' | 'SWITCH' | 'KEYCAP' (동적 계산)
    private String categoryId; // 'housing-alu' 등
    private String parentCategoryId; // 'housing' 등
    private String subCategoryName;
    private String description;
    private int stockQuantity;
    private int shippingFee;
    private String brand;
    @JsonProperty("isSoldOut")
    private boolean isSoldOut;
    private String status; // 'ACTIVE' | 'SOLD_OUT'

    // 키보드 스펙 필드
    private String layout;
    private String material;
    private String switchType;
    private Boolean isWireless;
    private Integer pin;

    private List<Integer> supportPins = List.of();
    private List<MediaDto> images = List.of();
    private List<String> galleryImages = List.of();

    @Builder
    public ProductResponseDto(
            String id,
            String name,
            String slug,
            int basePrice,
            String category,
            String partType,
            String categoryId,
            String parentCategoryId,
            String subCategoryName,
            String description,
            int stockQuantity,
            int shippingFee,
            String brand,
            boolean isSoldOut,
            String status,
            String layout,
            String material,
            String switchType,
            Boolean isWireless,
            Integer pin,
            List<Integer> supportPins,
            List<MediaDto> images,
            List<String> galleryImages
    ) {
        this.id = id;
        this.name = name;
        this.slug = slug;
        this.basePrice = basePrice;
        this.category = category;
        this.partType = partType;
        this.categoryId = categoryId;
        this.parentCategoryId = parentCategoryId;
        this.subCategoryName = subCategoryName;
        this.description = description;
        this.stockQuantity = stockQuantity;
        this.shippingFee = shippingFee;
        this.brand = brand;
        this.isSoldOut = isSoldOut;
        this.status = status;
        this.layout = layout;
        this.material = material;
        this.switchType = switchType;
        this.isWireless = isWireless;
        this.pin = pin;
        this.supportPins = immutableCopy(supportPins);
        this.images = immutableCopy(images);
        this.galleryImages = immutableCopy(galleryImages);
    }

    private static <T> List<T> immutableCopy(List<T> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        return Collections.unmodifiableList(new ArrayList<>(source));
    }

    @Getter
    @NoArgsConstructor
    public static class MediaDto {
        private String id;
        private String url;
        private String alt;
        private String imageRole;

        public MediaDto(String id, String url, String alt) {
            this(id, url, alt, "DEFAULT");
        }

        @Builder
        public MediaDto(String id, String url, String alt, String imageRole) {
            this.id = id;
            this.url = url;
            this.alt = alt;
            this.imageRole = (imageRole == null || imageRole.isBlank()) ? "DEFAULT" : imageRole;
        }
    }
}
