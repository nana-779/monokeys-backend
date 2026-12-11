package com.green.keyboard_project.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.concurrent.TimeUnit;

/** 공개 카탈로그(카테고리·상품 목록·상품 상세) 조회 캐시 설정 */
@Configuration
@EnableCaching
public class CacheConfig {

    public static final String CATEGORIES_CACHE = "categories";
    public static final String PRODUCT_LISTS_CACHE = "productLists";
    public static final String PRODUCT_DETAILS_CACHE = "productDetails";
    public static final String PRODUCT_REVIEW_SUMMARIES_CACHE = "productReviewSummaries";

    @Bean
    public CacheManager cacheManager() {
        SimpleCacheManager manager = new SimpleCacheManager();
        manager.setCaches(List.of(
                buildCache(CATEGORIES_CACHE, 5, TimeUnit.MINUTES, 10),
                buildCache(PRODUCT_LISTS_CACHE, 30, TimeUnit.SECONDS, 500),
                buildCache(PRODUCT_DETAILS_CACHE, 30, TimeUnit.SECONDS, 500),
                buildCache(PRODUCT_REVIEW_SUMMARIES_CACHE, 30, TimeUnit.SECONDS, 500)
        ));
        return manager;
    }

    private CaffeineCache buildCache(String name, long duration, TimeUnit unit, long maxSize) {
        return new CaffeineCache(
                name,
                Caffeine.newBuilder()
                        .expireAfterWrite(duration, unit)
                        .maximumSize(maxSize)
                        .recordStats()
                        .build()
        );
    }
}
