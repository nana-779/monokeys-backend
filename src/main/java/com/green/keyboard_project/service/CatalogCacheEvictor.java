package com.green.keyboard_project.service;

import com.green.keyboard_project.config.CacheConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;

/**
 * 상품/재고 변경 트랜잭션이 실제로 커밋된 뒤에만 카탈로그 캐시를 비워
 * 커밋 전 동시 조회가 구 데이터를 캐시에 다시 적재하는 현상을 방지합니다.
 */
@Component
@RequiredArgsConstructor
public class CatalogCacheEvictor {

    private final CacheManager cacheManager;

    public void evictProductsAfterCommit(Collection<Integer> productIds) {
        ListCopy ids = ListCopy.of(productIds);
        if (ids.values().isEmpty()) {
            return;
        }
        runAfterCommit(() -> {
            clearCache(CacheConfig.PRODUCT_LISTS_CACHE);
            evictByIds(CacheConfig.PRODUCT_DETAILS_CACHE, ids);
            evictByIds(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE, ids);
        });
    }

    public void evictProductAfterCommit(int productId) {
        evictProductsAfterCommit(java.util.List.of(productId));
    }

    public void evictProductReviewSummaryAfterCommit(int productId) {
        runAfterCommit(() -> {
            Cache summaryCache = cacheManager.getCache(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE);
            if (summaryCache != null) {
                summaryCache.evict(productId);
            }
        });
    }

    public void evictAllProductsAfterCommit() {
        runAfterCommit(() -> {
            clearCache(CacheConfig.PRODUCT_LISTS_CACHE);
            clearCache(CacheConfig.PRODUCT_DETAILS_CACHE);
            clearCache(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE);
        });
    }

    private void evictByIds(String cacheName, ListCopy ids) {
        Cache cache = cacheManager.getCache(cacheName);
        if (cache == null) return;
        ids.values().forEach(cache::evict);
    }

    private void clearCache(String cacheName) {
        Cache cache = cacheManager.getCache(cacheName);
        if (cache != null) {
            cache.clear();
        }
    }

    private void runAfterCommit(Runnable action) {
        // 트랜잭션이 활성화된 상태라면 실제로 DB 커밋이 확정된 직후(afterCommit)에만 캐시를 비워
        // 중간 예외·롤백 시 정상 캐시가 불필요하게 증발하는 현상을 방지합니다.
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
            return;
        }
        action.run();
    }

    private record ListCopy(java.util.List<Integer> values) {
        static ListCopy of(Collection<Integer> ids) {
            if (ids == null || ids.isEmpty()) {
                return new ListCopy(java.util.List.of());
            }
            return new ListCopy(ids.stream().filter(java.util.Objects::nonNull).distinct().toList());
        }
    }
}
