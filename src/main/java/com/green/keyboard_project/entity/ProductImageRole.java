package com.green.keyboard_project.entity;

import com.green.keyboard_project.exceptions.InvalidProductImageException;

import java.util.Locale;

/**
 * 상품 상세 이미지의 표시 역할을 정의합니다.
 * 향후 하우징·PCB·스위치 등 다른 카테고리의 안내 배지를 확장할 때 역할을 추가할 수 있습니다.
 */
public enum ProductImageRole {
    DEFAULT,
    MOUNTED_PREVIEW;

    public static ProductImageRole parseOrDefault(String rawRole) {
        if (rawRole == null || rawRole.isBlank()) {
            return DEFAULT;
        }
        try {
            return ProductImageRole.valueOf(rawRole.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new InvalidProductImageException("지원하지 않는 이미지 역할입니다: " + rawRole);
        }
    }
}
