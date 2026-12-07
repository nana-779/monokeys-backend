package com.green.keyboard_project.service;

import com.green.keyboard_project.config.CacheConfig;
import com.green.keyboard_project.exceptions.ResourceNotFoundException;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.ReviewRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 상품별 공개 리뷰 평점·포토리뷰 통계를 30초 단위로 캐싱하는 조회 서비스 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReviewSummaryService {

    private final ProductRepository productRepository;
    private final ReviewRepository reviewRepository;

    public record ProductReviewSummary(
            double averageRating,
            long totalCount,
            long photoReviewCount,
            Map<Integer, Long> ratingCounts
    ) {}

    @Cacheable(
            cacheNames = CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE,
            key = "#productId",
            condition = "!T(com.green.keyboard_project.service.CatalogCacheEvictor).hasPendingTransactionEviction()"
    )
    public ProductReviewSummary getProductReviewSummary(int productId) {
        productRepository.findById(productId)
                .filter(product -> !product.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("상품을 찾을 수 없습니다."));

        Map<Integer, Long> ratingCounts = new LinkedHashMap<>();
        for (int star = 5; star >= 1; star--) {
            ratingCounts.put(star, 0L);
        }

        long totalCount = 0;
        long ratingSum = 0;
        for (Object[] row : reviewRepository.findRatingDistributionByProductId(productId)) {
            int star = ((Number) row[0]).intValue();
            long count = ((Number) row[1]).longValue();
            if (ratingCounts.containsKey(star)) {
                ratingCounts.put(star, count);
                totalCount += count;
                ratingSum += (long) star * count;
            }
        }
        double averageRating = totalCount == 0
                ? 0.0
                : Math.round((ratingSum * 10.0) / totalCount) / 10.0;
        long photoReviewCount = reviewRepository.countPhotoReviewsByProductId(productId);

        return new ProductReviewSummary(
                averageRating,
                totalCount,
                photoReviewCount,
                Collections.unmodifiableMap(ratingCounts)
        );
    }
}
