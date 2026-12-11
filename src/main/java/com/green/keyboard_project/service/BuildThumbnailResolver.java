package com.green.keyboard_project.service;

import com.green.keyboard_project.dto.order.BuildPart;
import com.green.keyboard_project.entity.Product;

import java.util.Collection;

/** 커스텀 키보드 빌드 구성품의 대표 썸네일 선정 및 표시 순서를 통일하는 헬퍼 */
public final class BuildThumbnailResolver {

    private BuildThumbnailResolver() {
    }

    /** 대표 이미지 우선순위: 하우징 -> 키캡 -> 스위치 -> PCB -> 유효 URL 보유 첫 부품 */
    public static String resolveRepresentativeThumbnail(Collection<BuildPart> parts) {
        if (parts == null || parts.isEmpty()) {
            return null;
        }
        String best = null;
        int bestRank = Integer.MAX_VALUE;
        for (BuildPart part : parts) {
            if (part == null || !hasText(part.thumbnailUrl())) {
                continue;
            }
            int rank = anchorPriority(part.partType());
            if (rank < bestRank) {
                bestRank = rank;
                best = part.thumbnailUrl();
            }
        }
        return best;
    }

    public static String resolveFromProducts(Collection<Product> products) {
        if (products == null || products.isEmpty()) {
            return "";
        }
        String best = null;
        int bestRank = Integer.MAX_VALUE;
        for (Product product : products) {
            if (product == null || !hasText(product.getThumbnailUrl())) {
                continue;
            }
            int rank = anchorPriority(product.getDerivedPartType());
            if (rank < bestRank) {
                bestRank = rank;
                best = product.getThumbnailUrl();
            }
        }
        return best != null ? best : "";
    }

    private static int anchorPriority(String partType) {
        if (partType == null) {
            return 4;
        }
        return switch (partType) {
            case "HOUSING" -> 0;
            case "KEYCAP" -> 1;
            case "SWITCH" -> 2;
            case "PCB" -> 3;
            default -> 4;
        };
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
