package com.green.keyboard_project.service;

import com.green.keyboard_project.config.CacheConfig;
import com.green.keyboard_project.dto.CreateProductRequest;
import com.green.keyboard_project.dto.ProductResponse;
import com.green.keyboard_project.dto.product.ProductListResponseDto;
import com.green.keyboard_project.dto.product.ProductResponseDto;
import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.entity.ProductImage;
import com.green.keyboard_project.entity.ProductImageRole;
import com.green.keyboard_project.entity.ProductSpec;
import com.green.keyboard_project.exceptions.ResourceNotFoundException;
import com.green.keyboard_project.repository.CategoryRepository;
import com.green.keyboard_project.repository.ProductImageRepository;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.ProductSpecRepository;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ProductService {

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final ProductSpecRepository productSpecRepository;
    private final ProductImageRepository productImageRepository;

    // ==================== [스토어프론트 조회 API - feature/products] ====================

    @Cacheable(
            cacheNames = CacheConfig.PRODUCT_LISTS_CACHE,
            key = "T(com.green.keyboard_project.service.ProductService).listCacheKey(#category, #subcategory, null, null, #page, #size)",
            condition = "#page >= 0 && #page <= 20 && !T(com.green.keyboard_project.service.CatalogCacheEvictor).hasPendingTransactionEviction()",
            unless = "#result == null || #result.getContent() == null || #result.getContent().isEmpty()"
    )
    public ProductListResponseDto getProducts(String category, String subcategory, int page, int size) {
        return getProducts(category, subcategory, null, null, page, size);
    }

    @Cacheable(
            cacheNames = CacheConfig.PRODUCT_LISTS_CACHE,
            key = "T(com.green.keyboard_project.service.ProductService).listCacheKey(#category, #subcategory, #keyword, #sort, #page, #size)",
            condition = "(#keyword == null || #keyword.isBlank()) && #page >= 0 && #page <= 20 && !T(com.green.keyboard_project.service.CatalogCacheEvictor).hasPendingTransactionEviction()",
            unless = "#result == null || #result.getContent() == null || #result.getContent().isEmpty()"
    )
    public ProductListResponseDto getProducts(
            String category,
            String subcategory,
            String keyword,
            String sort,
            int page,
            int size
    ) {
        String normalizedCategory = normalizeCategory(category);
        String normalizedSubcategory = normalizeSubcategory(subcategory);
        String normalizedSort = normalizeSort(sort);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));

        Pageable pageable = PageRequest.of(
                safePage,
                safeSize,
                resolveProductSort(normalizedSort)
        );
        Page<Product> productPage = productRepository.findAll(
                buildProductSearchSpec(normalizedCategory, normalizedSubcategory, keyword),
                pageable
        );

        List<Product> products = productPage.getContent();
        List<Integer> productIds = products.stream().map(Product::getProductId).collect(Collectors.toList());
        Map<Integer, List<ProductImage>> imagesByProductId = productIds.isEmpty()
                ? Collections.emptyMap()
                : productImageRepository.findByProduct_ProductIdInOrderByDisplayOrderAsc(productIds)
                        .stream()
                        .collect(Collectors.groupingBy(img -> img.getProduct().getProductId()));
        Map<Integer, ProductSpec> specsByProductId = productIds.isEmpty()
                ? Collections.emptyMap()
                : productSpecRepository.findAllById(productIds).stream()
                        .collect(Collectors.toMap(ProductSpec::getProductId, spec -> spec));

        List<ProductResponseDto> content = products.stream()
                .map(p -> toDto(
                        p,
                        imagesByProductId.getOrDefault(p.getProductId(), Collections.emptyList()),
                        specsByProductId.get(p.getProductId())
                ))
                .collect(Collectors.toList());

        return ProductListResponseDto.builder()
                .content(content)
                .pageNumber(productPage.getNumber())
                .pageSize(productPage.getSize())
                .totalElements(productPage.getTotalElements())
                .totalPages(productPage.getTotalPages())
                .build();
    }

    public static String normalizeCategory(String category) {
        if (category == null || category.isBlank()) {
            return "all";
        }
        String normalized = category.trim().toLowerCase(Locale.ROOT);
        if ("keyboards".equals(normalized)) {
            return "pcb";
        }
        return normalized;
    }

    public static String normalizeSubcategory(String subcategory) {
        if (subcategory == null || subcategory.isBlank()) {
            return "";
        }
        String normalized = subcategory.trim().toLowerCase(Locale.ROOT);
        if ("housing-abs".equals(normalized)) {
            return "housing-plastic";
        }
        return normalized;
    }

    public static String normalizeSort(String sort) {
        if (sort == null || sort.isBlank()) {
            return "default";
        }
        String normalized = sort.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "price_asc", "price_desc", "latest", "name_asc" -> normalized;
            default -> "default";
        };
    }

    public static String listCacheKey(
            String category,
            String subcategory,
            String keyword,
            String sort,
            int page,
            int size
    ) {
        String normCat = normalizeCategory(category);
        String normSub = normalizeSubcategory(subcategory);
        String normKey = keyword == null ? "" : keyword.trim();
        String normSort = normalizeSort(sort);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        return normCat + "|" + normSub + "|" + normKey + "|" + normSort + "|" + safePage + "|" + safeSize;
    }

    @Cacheable(
            cacheNames = CacheConfig.PRODUCT_DETAILS_CACHE,
            key = "#productId",
            condition = "!T(com.green.keyboard_project.service.CatalogCacheEvictor).hasPendingTransactionEviction()"
    )
    public ProductResponseDto getProductById(int productId) {
        Product product = productRepository.findActiveDetailById(productId)
                .orElseThrow(() -> new ResourceNotFoundException("상품을 찾을 수 없습니다. (ID: " + productId + ")"));
        List<ProductImage> galleryEntities = productImageRepository.findByProduct_ProductIdOrderByDisplayOrderAsc(productId);
        ProductSpec spec = productSpecRepository.findById(productId).orElse(null);
        return toDto(product, galleryEntities, spec);
    }

    private ProductResponseDto toDto(Product p, List<ProductImage> galleryEntities, ProductSpec spec) {

        String parentId = "";
        if (p.getCategory() != null) {
            if (p.getCategory().getParent() != null) {
                parentId = p.getCategory().getParent().getCategoryId();
            } else {
                parentId = p.getCategory().getCategoryId();
            }
        }

        String normCategory = "pcb";
        if (parentId.contains("hous")) normCategory = "housing";
        else if (parentId.contains("switch")) normCategory = "switches";
        else if (parentId.contains("keycap")) normCategory = "keycaps";

        boolean isSoldOut = !p.isActive() || p.getStockQuantity() <= 0;
        String thumb = p.getThumbnailUrl() != null ? p.getThumbnailUrl() : "";

        List<ProductResponseDto.MediaDto> images = new ArrayList<>();
        List<String> gallery = new ArrayList<>();
        List<String> orderedUrls = new ArrayList<>();

        // 관리자에서 thumbnailUrl을 교체한 경우 기존 product_image보다 대표 썸네일을 우선 노출
        if (!thumb.isBlank()) {
            orderedUrls.add(thumb);
        }
        Map<String, ProductImage> detailEntityByUrl = new LinkedHashMap<>();
        if (galleryEntities != null) {
            for (ProductImage entity : galleryEntities) {
                String url = entity.getImageUrl();
                if (url != null && !url.isBlank()) {
                    if (!orderedUrls.contains(url)) {
                        orderedUrls.add(url);
                    }
                    if (entity.getDisplayOrder() > 0) {
                        detailEntityByUrl.putIfAbsent(url, entity);
                    }
                }
            }
        }

        for (int i = 0; i < orderedUrls.size(); i++) {
            String url = orderedUrls.get(i);
            ProductImage matchedDetail = (i == 0 && !thumb.isBlank()) ? null : detailEntityByUrl.get(url);
            String imageRole = (matchedDetail != null && matchedDetail.getImageRole() != null)
                    ? matchedDetail.getImageRole().name()
                    : ProductImageRole.DEFAULT.name();
            images.add(ProductResponseDto.MediaDto.builder()
                    .id(p.getProductId() + "-" + i)
                    .url(url)
                    .alt(orderedUrls.size() == 1 ? p.getName() : p.getName() + " 이미지 " + (i + 1))
                    .imageRole(imageRole)
                    .build());
            gallery.add(url);
        }

        String layout = null;
        String material = null;
        String switchType = null;
        Boolean isWireless = null;
        Integer pin = null;
        List<Integer> supportPins = Collections.emptyList();

        if (spec != null) {
            layout = spec.getLayout();
            if (spec.getHousingMaterial() != null) material = spec.getHousingMaterial();
            else if (spec.getKeycapMaterial() != null) material = spec.getKeycapMaterial();
            switchType = spec.getSwitchType();
            isWireless = spec.getIsWireless();
            pin = spec.getSwitchPin();
            supportPins = parseSupportPins(spec.getSupportPins());
        }

        return ProductResponseDto.builder()
                .id(String.valueOf(p.getProductId()))
                .name(p.getName())
                .slug(String.valueOf(p.getProductId()))
                .basePrice(p.getBasePrice())
                .category(normCategory)
                .partType(p.getDerivedPartType())
                .categoryId(p.getCategory() != null ? p.getCategory().getCategoryId() : null)
                .parentCategoryId(parentId)
                .subCategoryName(p.getCategory() != null ? p.getCategory().getName() : null)
                .description(p.getDescription())
                .stockQuantity(p.getStockQuantity())
                .shippingFee(0)
                .brand("MONO / STUDIO")
                .isSoldOut(isSoldOut)
                .status(isSoldOut ? "SOLD_OUT" : "ACTIVE")
                .layout(layout)
                .material(material)
                .switchType(switchType)
                .isWireless(isWireless)
                .pin(pin)
                .supportPins(supportPins)
                .images(images)
                .galleryImages(gallery)
                .build();
    }

    public static List<Integer> parseSupportPins(String rawPins) {
        if (rawPins == null || rawPins.isBlank()) {
            return Collections.emptyList();
        }
        List<Integer> pins = new ArrayList<>();
        if (rawPins.contains("3")) pins.add(3);
        if (rawPins.contains("5")) pins.add(5);
        return pins;
    }

    private static final Map<String, Set<String>> PCB_LAYOUT_SUBCATEGORY_TARGETS = Map.of(
            "kb-65", Set.of("65", "65%"),
            "kb-75", Set.of("75", "75%"),
            "kb-tkl", Set.of("87", "87키", "87/tkl", "tkl", "tenkeyless")
    );

    private Specification<Product> buildProductSearchSpec(String category, String subcategory, String keyword) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.isFalse(root.get("isDeleted")));
            predicates.add(cb.isTrue(root.get("isActive")));
            predicates.add(cb.greaterThan(root.get("stockQuantity"), 0));

            boolean hasCategory = category != null && !"all".equalsIgnoreCase(category);
            boolean hasSubcategory = subcategory != null && !subcategory.isBlank();
            List<String> tokens = extractSearchTokens(keyword);
            boolean hasKeyword = !tokens.isEmpty();

            if (hasCategory || hasSubcategory || hasKeyword) {
                Join<Product, Category> categoryJoin = root.join("category", JoinType.LEFT);
                Join<Category, Category> parentJoin = categoryJoin.join("parent", JoinType.LEFT);

                if (hasCategory) {
                    predicates.add(cb.or(
                            cb.equal(categoryJoin.get("categoryId"), category),
                            cb.equal(parentJoin.get("categoryId"), category)
                    ));
                }
                if (hasSubcategory) {
                    predicates.add(buildSubcategoryPredicate(
                            subcategory,
                            root,
                            query,
                            cb,
                            categoryJoin,
                            parentJoin
                    ));
                }

                for (String token : tokens) {
                    String pattern = "%" + token.toLowerCase() + "%";
                    Subquery<Integer> specSubquery = query.subquery(Integer.class);
                    Root<ProductSpec> specRoot = specSubquery.from(ProductSpec.class);
                    specSubquery.select(cb.literal(1)).where(
                            cb.equal(specRoot.get("productId"), root.get("productId")),
                            cb.or(
                                    cb.like(cb.lower(cb.coalesce(specRoot.get("layout"), "")), pattern, '!'),
                                    cb.like(cb.lower(cb.coalesce(specRoot.get("housingMaterial"), "")), pattern, '!'),
                                    cb.like(cb.lower(cb.coalesce(specRoot.get("keycapMaterial"), "")), pattern, '!'),
                                    cb.like(cb.lower(cb.coalesce(specRoot.get("switchType"), "")), pattern, '!')
                            )
                    );

                    predicates.add(cb.or(
                            cb.like(cb.lower(root.get("name")), pattern, '!'),
                            cb.like(cb.lower(cb.coalesce(root.get("description"), "")), pattern, '!'),
                            cb.like(cb.lower(cb.coalesce(categoryJoin.get("name"), "")), pattern, '!'),
                            cb.like(cb.lower(cb.coalesce(parentJoin.get("name"), "")), pattern, '!'),
                            cb.exists(specSubquery)
                    ));
                }
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    /**
     * 배열 기반 하위 카테고리(kb-65/75/tkl) 선택 시 전용 상품뿐 아니라
     * PCB 카테고리 상품의 layout 스펙(65, 75, 87/TKL)까지 교차 조회합니다.
     */
    private Predicate buildSubcategoryPredicate(
            String normalizedSubcategory,
            Root<Product> root,
            CriteriaQuery<?> query,
            CriteriaBuilder cb,
            Join<Product, Category> categoryJoin,
            Join<Category, Category> parentJoin
    ) {
        Predicate exactMatch = cb.equal(categoryJoin.get("categoryId"), normalizedSubcategory);
        Set<String> layoutTargets = PCB_LAYOUT_SUBCATEGORY_TARGETS.get(normalizedSubcategory);
        if (layoutTargets == null) {
            return exactMatch;
        }
        Subquery<Integer> layoutSubquery = query.subquery(Integer.class);
        Root<ProductSpec> specRoot = layoutSubquery.from(ProductSpec.class);
        layoutSubquery.select(cb.literal(1)).where(
                cb.equal(specRoot.get("productId"), root.get("productId")),
                cb.lower(cb.trim(cb.coalesce(specRoot.get("layout"), ""))).in(layoutTargets)
        );
        Predicate isPcbCategory = cb.or(
                cb.equal(categoryJoin.get("categoryId"), "pcb"),
                cb.equal(parentJoin.get("categoryId"), "pcb")
        );
        return cb.or(exactMatch, cb.and(isPcbCategory, cb.exists(layoutSubquery)));
    }

    private List<String> extractSearchTokens(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return Collections.emptyList();
        }
        String trimmed = keyword.trim();
        if (trimmed.length() > 100) {
            trimmed = trimmed.substring(0, 100);
        }
        String[] parts = trimmed.split("\\s+");
        List<String> tokens = new ArrayList<>();
        for (String part : parts) {
            if (part.isBlank()) continue;
            String escaped = part
                    .replace("!", "!!")
                    .replace("%", "!%")
                    .replace("_", "!_");
            if (!tokens.contains(escaped)) {
                tokens.add(escaped);
                if (tokens.size() >= 5) break;
            }
        }
        return tokens;
    }

    private Sort resolveProductSort(String sort) {
        return switch (normalizeSort(sort)) {
            case "price_asc" -> Sort.by(Sort.Order.asc("basePrice"), Sort.Order.asc("productId"));
            case "price_desc" -> Sort.by(Sort.Order.desc("basePrice"), Sort.Order.asc("productId"));
            case "latest" -> Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("productId"));
            case "name_asc" -> Sort.by(Sort.Order.asc("name"), Sort.Order.asc("productId"));
            default -> Sort.by(Sort.Direction.ASC, "productId");
        };
    }

    /**
     * 판매·재고가 있는 실제 카테고리, 찜(wishlist), 주문(order_item) 빈도를 조합해
     * 대분류별로 고르게 동적 추천 검색어를 반환합니다.
     */
    public List<String> getSearchSuggestions(int limit) {
        int safeLimit = Math.min(10, Math.max(1, limit));
        List<Object[]> metrics = productRepository.findActiveSubcategoryMetrics();
        if (metrics.isEmpty()) {
            return Collections.emptyList();
        }

        Map<String, Long> orderByCategory = new HashMap<>();
        for (Object[] row : productRepository.findOrderQuantityByActiveCategory()) {
            orderByCategory.put((String) row[0], ((Number) row[1]).longValue());
        }

        Map<String, Long> wishlistByCategory = new HashMap<>();
        for (Object[] row : productRepository.findWishlistCountByActiveCategory()) {
            wishlistByCategory.put((String) row[0], ((Number) row[1]).longValue());
        }

        record RankedSubcategory(String name, String parentId, long engagement, long score, long productCount) {}

        List<RankedSubcategory> ranked = metrics.stream()
                .map(row -> {
                    String catId = (String) row[0];
                    String catName = (String) row[1];
                    String parentId = (String) row[2];
                    long productCount = ((Number) row[3]).longValue();
                    long orderCount = orderByCategory.getOrDefault(catId, 0L);
                    long wishlistCount = wishlistByCategory.getOrDefault(catId, 0L);
                    long engagement = orderCount * 3L + wishlistCount * 2L;
                    long score = engagement + productCount;
                    return new RankedSubcategory(catName, parentId, engagement, score, productCount);
                })
                .sorted((a, b) -> {
                    int byScore = Long.compare(b.score(), a.score());
                    return byScore != 0 ? byScore : Long.compare(b.productCount(), a.productCount());
                })
                .toList();

        List<String> result = new ArrayList<>();
        // 실제 주문/찜 반응이 있는 최상위 카테고리는 1순위로 고정 노출하고 나머지는 매 요청 셔플
        RankedSubcategory topEngaged = ranked.stream()
                .filter(item -> item.engagement() > 0)
                .findFirst()
                .orElse(null);
        if (topEngaged != null) {
            result.add(topEngaged.name());
        }

        // 대분류별로 활성 후보를 모은 뒤 요청마다 버킷 내부 & 대분류 순서를 섞어 새로고침 시마다 다른 조합을 제공
        Map<String, List<RankedSubcategory>> buckets = new LinkedHashMap<>();
        for (RankedSubcategory item : ranked) {
            if (topEngaged != null && item.name().equals(topEngaged.name())) continue;
            buckets.computeIfAbsent(item.parentId(), k -> new ArrayList<>()).add(item);
        }

        ThreadLocalRandom random = ThreadLocalRandom.current();
        List<List<RankedSubcategory>> bucketList = new ArrayList<>(buckets.values());
        for (List<RankedSubcategory> bucket : bucketList) {
            Collections.shuffle(bucket, random);
        }
        Collections.shuffle(bucketList, random);

        int round = 0;
        while (result.size() < safeLimit) {
            boolean addedInRound = false;
            for (List<RankedSubcategory> bucket : bucketList) {
                if (round < bucket.size()) {
                    String name = bucket.get(round).name();
                    if (!result.contains(name)) {
                        result.add(name);
                        if (result.size() >= safeLimit) break;
                    }
                    addedInRound = true;
                }
            }
            if (!addedInRound) break;
            round++;
        }
        return result;
    }
}
