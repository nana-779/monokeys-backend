package com.green.keyboard_project;

import com.github.benmanes.caffeine.cache.stats.CacheStats;
import com.green.keyboard_project.config.CacheConfig;
import com.green.keyboard_project.dto.CreateProductRequest;
import com.green.keyboard_project.dto.UpdateProductRequest;
import com.green.keyboard_project.dto.cart.CartOrderLine;
import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.repository.CategoryRepository;
import com.green.keyboard_project.repository.ProductImageRepository;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.ProductSpecRepository;
import com.green.keyboard_project.service.AdminProductService;
import com.green.keyboard_project.service.CartService;
import com.green.keyboard_project.service.CatalogCacheEvictor;
import com.green.keyboard_project.service.CategoryService;
import com.green.keyboard_project.service.ProductService;
import com.green.keyboard_project.service.ReviewService;
import com.green.keyboard_project.service.email.ResendEmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:catalog_cache_test;MODE=MySQL;DB_CLOSE_DELAY=-1;NON_KEYWORDS=VALUE",
        "spring.config.import="
})
class CatalogCacheIntegrationTests {

    @MockitoBean
    ResendEmailService resendEmailService;

    @Autowired CategoryService categoryService;
    @Autowired ProductService productService;
    @Autowired AdminProductService adminProductService;
    @Autowired CartService cartService;
    @Autowired ReviewService reviewService;
    @Autowired CatalogCacheEvictor catalogCacheEvictor;
    @Autowired CacheManager cacheManager;
    @Autowired CategoryRepository categoryRepository;
    @Autowired ProductRepository productRepository;
    @Autowired ProductSpecRepository productSpecRepository;
    @Autowired ProductImageRepository productImageRepository;
    @Autowired TransactionTemplate transactionTemplate;

    private Category housingSub;

    @BeforeEach
    void setup() {
        clearAllCaches();
        productImageRepository.deleteAll();
        productSpecRepository.deleteAll();
        productRepository.deleteAll();
        categoryRepository.deleteAll();

        Category housingParent = categoryRepository.save(new Category("housing", null, "하우징", 1));
        housingSub = categoryRepository.save(new Category("housing-alu", housingParent, "알루미늄", 1));
    }

    @Test
    void cachesCategoriesListsAndDetailsAndEvictsOnAdminAndStockMutations() {
        var firstCategories = categoryService.getAllCategories();
        long missesAfterFirstCat = stats(CacheConfig.CATEGORIES_CACHE).missCount();
        var secondCategories = categoryService.getAllCategories();
        long hitsAfterSecondCat = stats(CacheConfig.CATEGORIES_CACHE).hitCount();

        assertThat(secondCategories).hasSameSizeAs(firstCategories);
        assertThat(missesAfterFirstCat).isEqualTo(1L);
        assertThat(hitsAfterSecondCat).isEqualTo(1L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> firstCategories.add(firstCategories.get(0)))
                .isInstanceOf(UnsupportedOperationException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> firstCategories.get(0).getSubcategories().clear())
                .isInstanceOf(UnsupportedOperationException.class);

        CreateProductRequest createReq = new CreateProductRequest();
        createReq.setCategoryId(housingSub.getCategoryId());
        createReq.setName("캐시 검증 알루미늄 하우징");
        createReq.setBasePrice(180_000);
        createReq.setStockQuantity(10);
        createReq.setDescription("초기 상품 설명");
        createReq.setLayout("65");
        createReq.setHousingMaterial("알루미늄");

        int productId = adminProductService.createProduct(createReq, null).productId();

        // 동일 상세 조회 2회 -> 두 번째 호출은 Caffeine 캐시 히트
        var detail1 = productService.getProductById(productId);
        var detail2 = productService.getProductById(productId);
        assertThat(detail1.getBasePrice()).isEqualTo(180_000);
        assertThat(detail2.getBasePrice()).isEqualTo(180_000);
        assertThat(stats(CacheConfig.PRODUCT_DETAILS_CACHE).hitCount()).isEqualTo(1L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> detail1.getSupportPins().add(5))
                .isInstanceOf(UnsupportedOperationException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> detail1.getGalleryImages().add("tamper.png"))
                .isInstanceOf(UnsupportedOperationException.class);

        // 일반 목록 조회 3회 -> 두 번째("default")·세 번째(미지원 sort 폴백) 호출 모두 동일 캐시 히트
        var list1 = productService.getProducts("housing", null, null, null, 0, 16);
        var list2 = productService.getProducts("housing", null, null, "default", 0, 16);
        var list3 = productService.getProducts("housing", null, null, "unknown_sort", 0, 16);
        assertThat(list1.getContent()).hasSize(1);
        assertThat(list2.getContent()).hasSize(1);
        assertThat(list3.getContent()).hasSize(1);
        long hitsAfterList = stats(CacheConfig.PRODUCT_LISTS_CACHE).hitCount();
        assertThat(hitsAfterList).isEqualTo(2L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> list1.getContent().clear())
                .isInstanceOf(UnsupportedOperationException.class);

        // 공백·대소문자·별칭이 섞인 입력도 캐시 키와 실제 DB 조회 모두 동일하게 정규화된다
        assertThat(ProductService.listCacheKey(" keyboards ", " housing-abs ", null, " PRICE_ASC ", 0, 16))
                .isEqualTo("pcb|housing-plastic||price_asc|0|16");
        var normalizedFirst = productService.getProducts(" HOUSING ", " HOUSING-ALU ", null, " PRICE_ASC ", 0, 16);
        var normalizedSecond = productService.getProducts("housing", "housing-alu", null, "price_asc", 0, 16);
        assertThat(normalizedFirst.getContent()).hasSize(1);
        assertThat(normalizedSecond.getContent()).hasSize(1);
        assertThat(stats(CacheConfig.PRODUCT_LISTS_CACHE).hitCount()).isEqualTo(hitsAfterList + 1L);

        // 임의 키워드 검색은 캐시 키 폭증을 막기 위해 productLists 캐시에 저장하지 않는다
        long missesBeforeSearch = stats(CacheConfig.PRODUCT_LISTS_CACHE).missCount();
        var searchRes = productService.getProducts(null, null, "캐시 검증", null, 0, 16);
        assertThat(searchRes.getContent()).hasSize(1);
        assertThat(stats(CacheConfig.PRODUCT_LISTS_CACHE).missCount()).isEqualTo(missesBeforeSearch);

        // 존재하지 않는 카테고리(0건 결과)나 과도한 페이지 번호는 캐시를 점유하지 않는다
        long missesBeforeFlood = stats(CacheConfig.PRODUCT_LISTS_CACHE).missCount();
        long hitsBeforeFlood = stats(CacheConfig.PRODUCT_LISTS_CACHE).hitCount();
        var unknownCatFirst = productService.getProducts("nonexistent-cat-1", null, null, null, 0, 16);
        var unknownCatSecond = productService.getProducts("nonexistent-cat-1", null, null, null, 0, 16);
        var excessivePageRes = productService.getProducts("housing", null, null, null, 21, 16);
        assertThat(unknownCatFirst.getContent()).isEmpty();
        assertThat(unknownCatSecond.getContent()).isEmpty();
        assertThat(excessivePageRes.getContent()).isEmpty();
        assertThat(stats(CacheConfig.PRODUCT_LISTS_CACHE).hitCount()).isEqualTo(hitsBeforeFlood);
        // page=21은 condition에서 제외되어 missCount가 증가하지 않고, 0건 카테고리는 unless로 저장되지 않는다
        assertThat(stats(CacheConfig.PRODUCT_LISTS_CACHE).missCount()).isEqualTo(missesBeforeFlood + 2L);

        // 관리자 수정 시 상세·목록 캐시가 즉시 무효화되어 최신 가격/이름이 조회된다
        UpdateProductRequest updateReq = new UpdateProductRequest();
        updateReq.setName("캐시 검증 알루미늄 V2");
        updateReq.setBasePrice(195_000);
        adminProductService.updateProduct(productId, updateReq, null);

        var detailAfterUpdate = productService.getProductById(productId);
        assertThat(detailAfterUpdate.getName()).isEqualTo("캐시 검증 알루미늄 V2");
        assertThat(detailAfterUpdate.getBasePrice()).isEqualTo(195_000);

        // 활성 트랜잭션 안에서는 캐시를 우회해 변경 직후 재고(8)를 그대로 읽고(read-your-own-writes),
        // 트랜잭션이 롤백되면 공유 캐시(10)는 비워지거나 오염되지 않고 그대로 유지된다
        productService.getProducts("housing", null, null, null, 0, 16);
        long listHitsBeforeRollback = stats(CacheConfig.PRODUCT_LISTS_CACHE).hitCount();
        long detailHitsBeforeRollback = stats(CacheConfig.PRODUCT_DETAILS_CACHE).hitCount();
        transactionTemplate.executeWithoutResult(status -> {
            Product managed = productRepository.findById(productId).orElseThrow();
            cartService.deductStockForOrderLines(List.of(new CartOrderLine(
                    1,
                    null,
                    managed,
                    null,
                    null,
                    null,
                    managed.getName(),
                    managed.getBasePrice(),
                    2,
                    List.of(managed)
            )));
            assertThat(productService.getProductById(productId).getStockQuantity()).isEqualTo(8);
            assertThat(productService.getProducts("housing", null, null, null, 0, 16)
                    .getContent().get(0).getStockQuantity()).isEqualTo(8);
            status.setRollbackOnly();
        });
        assertThat(productService.getProducts("housing", null, null, null, 0, 16).getContent().get(0).getStockQuantity())
                .isEqualTo(10);
        assertThat(productService.getProductById(productId).getStockQuantity()).isEqualTo(10);
        assertThat(stats(CacheConfig.PRODUCT_LISTS_CACHE).hitCount()).isEqualTo(listHitsBeforeRollback + 1L);
        assertThat(stats(CacheConfig.PRODUCT_DETAILS_CACHE).hitCount()).isEqualTo(detailHitsBeforeRollback + 1L);

        // 재고 차감 트랜잭션 커밋 시에도 캐시가 무효화되어 최신 재고 수량이 조회된다
        transactionTemplate.executeWithoutResult(status -> {
            Product managed = productRepository.findById(productId).orElseThrow();
            cartService.deductStockForOrderLines(List.of(new CartOrderLine(
                    1,
                    null,
                    managed,
                    null,
                    null,
                    null,
                    managed.getName(),
                    managed.getBasePrice(),
                    2,
                    List.of(managed)
            )));
        });

        var detailAfterStock = productService.getProductById(productId);
        assertThat(detailAfterStock.getStockQuantity()).isEqualTo(8);

        // 상품 리뷰 요약 캐시 히트 검증 (두 번째 조회부터 DB 재집계 없이 캐시 적중)
        long summaryMissBefore = stats(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE).missCount();
        long summaryHitBefore = stats(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE).hitCount();
        var reviewsFirst = reviewService.getProductReviews(productId, null, "latest", false, 0, 8);
        var reviewsSecond = reviewService.getProductReviews(productId, null, "latest", false, 0, 8);
        assertThat(reviewsFirst.totalCount()).isEqualTo(0L);
        assertThat(reviewsSecond.totalCount()).isEqualTo(0L);
        assertThat(stats(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE).missCount()).isEqualTo(summaryMissBefore + 1L);
        assertThat(stats(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE).hitCount()).isEqualTo(summaryHitBefore + 1L);

        catalogCacheEvictor.evictProductReviewSummaryAfterCommit(productId);
        reviewService.getProductReviews(productId, null, "latest", false, 0, 8);
        assertThat(stats(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE).missCount()).isEqualTo(summaryMissBefore + 2L);

        // 빈 상품 ID 목록으로 evictProductsAfterCommit 호출 시 전체 캐시를 비우지 않고 무시한다
        productService.getProducts("housing", null, null, null, 0, 16);
        long listHitsBeforeEmpty = stats(CacheConfig.PRODUCT_LISTS_CACHE).hitCount();
        long detailHitsBeforeEmpty = stats(CacheConfig.PRODUCT_DETAILS_CACHE).hitCount();
        long summaryHitsBeforeEmpty = stats(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE).hitCount();

        catalogCacheEvictor.evictProductsAfterCommit(List.of());
        catalogCacheEvictor.evictProductsAfterCommit(null);

        productService.getProducts("housing", null, null, null, 0, 16);
        productService.getProductById(productId);
        reviewService.getProductReviews(productId, null, "latest", false, 0, 8);
        assertThat(stats(CacheConfig.PRODUCT_LISTS_CACHE).hitCount()).isEqualTo(listHitsBeforeEmpty + 1L);
        assertThat(stats(CacheConfig.PRODUCT_DETAILS_CACHE).hitCount()).isEqualTo(detailHitsBeforeEmpty + 1L);
        assertThat(stats(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE).hitCount()).isEqualTo(summaryHitsBeforeEmpty + 1L);

        // 전체 캐시 초기화는 전용 메서드인 evictAllProductsAfterCommit()으로만 수행된다
        long listMissBeforeAll = stats(CacheConfig.PRODUCT_LISTS_CACHE).missCount();
        long detailMissBeforeAll = stats(CacheConfig.PRODUCT_DETAILS_CACHE).missCount();
        long summaryMissBeforeAll = stats(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE).missCount();
        catalogCacheEvictor.evictAllProductsAfterCommit();
        productService.getProducts("housing", null, null, null, 0, 16);
        productService.getProductById(productId);
        reviewService.getProductReviews(productId, null, "latest", false, 0, 8);
        assertThat(stats(CacheConfig.PRODUCT_LISTS_CACHE).missCount()).isEqualTo(listMissBeforeAll + 1L);
        assertThat(stats(CacheConfig.PRODUCT_DETAILS_CACHE).missCount()).isEqualTo(detailMissBeforeAll + 1L);
        assertThat(stats(CacheConfig.PRODUCT_REVIEW_SUMMARIES_CACHE).missCount()).isEqualTo(summaryMissBeforeAll + 1L);

        // 관리자 삭제 시 상세·목록·리뷰 요약 캐시 무효화 검증
        adminProductService.deleteProduct(productId);
        var listAfterDelete = productService.getProducts("housing", null, null, null, 0, 16);
        assertThat(listAfterDelete.getContent()).isEmpty();
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                reviewService.getProductReviews(productId, null, "latest", false, 0, 8)
        ).isInstanceOf(com.green.keyboard_project.exceptions.ResourceNotFoundException.class);
    }

    private CacheStats stats(String cacheName) {
        CaffeineCache cache = (CaffeineCache) cacheManager.getCache(cacheName);
        assertThat(cache).isNotNull();
        return cache.getNativeCache().stats();
    }

    private void clearAllCaches() {
        cacheManager.getCacheNames().forEach(name -> {
            var cache = cacheManager.getCache(name);
            if (cache != null) cache.clear();
        });
    }
}
