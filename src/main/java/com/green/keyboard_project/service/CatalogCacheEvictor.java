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

    private static final Object TX_PENDING_EVICTION_KEY = new Object();

    private final CacheManager cacheManager;
    private final FrontendRevalidationClient frontendRevalidationClient;

    public static boolean hasPendingTransactionEviction() {
        return TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.hasResource(TX_PENDING_EVICTION_KEY);
    }

    public void evictProductsAfterCommit(Collection<Integer> productIds) {
        ListCopy ids = ListCopy.of(productIds);
        if (ids.values().isEmpty()) {
            return;
        }
        runAfterCommit(() -> {
            clearCache(CacheConfig.PRODUCT_LISTS_CACHE);
            evictByIds(CacheConfig.PRODUCT_DETAILS_CACHE, ids);
            evictByIds(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE, ids);
            frontendRevalidationClient.revalidateProductsAsync(ids.values());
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
            frontendRevalidationClient.revalidateAllCatalogAsync();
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
        // 활성 트랜잭션 중에는 공유 캐시를 미리 비우지 않아 롤백 시 캐시 증발을 막고,
        // 같은 트랜잭션 내부의 재조회는 캐시를 우회해 변경 사항(read-your-own-writes)을 읽도록 표시한 뒤
        // 커밋이 확정된 직후(afterCommit)에만 공유 캐시를 비웁니다.
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            if (!TransactionSynchronizationManager.hasResource(TX_PENDING_EVICTION_KEY)) {
                TransactionSynchronizationManager.bindResource(TX_PENDING_EVICTION_KEY, Boolean.TRUE);
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }

                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(TX_PENDING_EVICTION_KEY);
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
