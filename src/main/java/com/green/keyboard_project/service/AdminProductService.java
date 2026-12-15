package com.green.keyboard_project.service;

import com.green.keyboard_project.dto.CreateProductRequest;
import com.green.keyboard_project.dto.ProductResponse;
import com.green.keyboard_project.dto.UpdateProductRequest;
import com.green.keyboard_project.entity.Category;
import com.green.keyboard_project.entity.Product;
import com.green.keyboard_project.entity.ProductImage;
import com.green.keyboard_project.entity.ProductImageRole;
import com.green.keyboard_project.entity.ProductSpec;
import com.green.keyboard_project.exceptions.InvalidProductImageException;
import com.green.keyboard_project.exceptions.ResourceNotFoundException;
import com.green.keyboard_project.repository.CategoryRepository;
import com.green.keyboard_project.repository.ProductImageRepository;
import com.green.keyboard_project.repository.ProductRepository;
import com.green.keyboard_project.repository.ProductSpecRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AdminProductService {
    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final ProductSpecRepository productSpecRepository;
    private final ProductImageRepository productImageRepository;
    private final CatalogCacheEvictor catalogCacheEvictor;

    // 관리자 상품 등록
    @Transactional
    public ProductResponse createProduct(CreateProductRequest request, String imageUrl) {
        return createProduct(request, imageUrl, List.of());
    }

    @Transactional
    public ProductResponse createProduct(CreateProductRequest request, String imageUrl, List<String> detailUrls) {
        Category category = findSubcategory(request.getCategoryId());
        LocalDateTime now = LocalDateTime.now();

        Product product = new Product();
        product.setCategory(category);
        product.setName(request.getName());
        product.setBasePrice(request.getBasePrice());
        product.setStockQuantity(request.getStockQuantity());
        product.setThumbnailUrl(imageUrl);
        product.setDescription(request.getDescription());
        product.setActive(true);
        product.setVersion(0);
        product.setCreatedAt(now);
        product.setUpdatedAt(now);

        Product savedProduct = productRepository.save(product);

        ProductSpec productSpec = new ProductSpec();
        productSpec.setProduct(savedProduct);
        productSpec.setLayout(request.getLayout());
        productSpec.setHousingMaterial(request.getHousingMaterial());
        productSpec.setSupportPins(request.getSupportPins());
        productSpec.setIsWireless(request.getIsWireless());
        productSpec.setSwitchPin(request.getSwitchPin());
        productSpec.setSwitchType(request.getSwitchType());
        productSpec.setKeycapMaterial(request.getKeycapMaterial());

        productSpecRepository.save(productSpec);
        List<String> safeDetailUrls = detailUrls == null ? List.of() : detailUrls;
        List<ProductImageRole> detailRoles = resolvePositionalImageRoles(
                request.getDetailImageRoles(),
                safeDetailUrls.size()
        );
        syncPrimaryProductImage(savedProduct, imageUrl);
        for (int index = 0; index < safeDetailUrls.size(); index++) {
            ProductImage detail = new ProductImage();
            detail.setProduct(savedProduct);
            detail.setImageUrl(safeDetailUrls.get(index));
            detail.setDisplayOrder(index + 1);
            detail.setImageRole(detailRoles.get(index));
            productImageRepository.save(detail);
        }
        catalogCacheEvictor.evictProductAfterCommit(savedProduct.getProductId());

        List<ProductImage> savedImages = productImageRepository
                .findByProduct_ProductIdOrderByDisplayOrderAsc(savedProduct.getProductId());
        return ProductResponse.from(savedProduct, productSpec, savedImages);
    }

    // 관리자 전체 상품 조회
    @Transactional(readOnly = true)
    public List<ProductResponse> getAllProducts() {
        List<Product> products = productRepository.findAll().stream()
                .filter(product -> !product.isDeleted())
                .toList();
        List<Integer> productIds = products.stream().map(Product::getProductId).toList();
        if (productIds.isEmpty()) {
            return List.of();
        }
        Map<Integer, ProductSpec> specsByProduct = productSpecRepository.findAllById(productIds).stream()
                .collect(Collectors.toMap(ProductSpec::getProductId, spec -> spec));
        Map<Integer, List<ProductImage>> imagesByProduct = productImageRepository
                .findByProduct_ProductIdInOrderByDisplayOrderAsc(productIds).stream()
                .collect(Collectors.groupingBy(image -> image.getProduct().getProductId()));
        return products.stream()
                .map(product -> ProductResponse.from(
                        product,
                        specsByProduct.get(product.getProductId()),
                        imagesByProduct.getOrDefault(product.getProductId(), List.of())))
                .toList();
    }

    // 관리자 상세 상품 조회
    @Transactional(readOnly = true)
    public ProductResponse getProduct(int productId) {
        Product product = findActiveProduct(productId);
        ProductSpec spec = productSpecRepository.findById(productId).orElse(null);
        List<ProductImage> images = productImageRepository.findByProduct_ProductIdOrderByDisplayOrderAsc(productId);
        return ProductResponse.from(product, spec, images);
    }

    // 관리자 상품 삭제 (soft delete 적용)
    @Transactional
    public void deleteProduct(int productId) {
        Product product = productRepository.findById(productId)
                .filter(existing -> !existing.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("상품을 찾을 수 없습니다"));

        LocalDateTime now = LocalDateTime.now();
        product.setActive(false);
        product.setDeleted(true);
        product.setDeletedAt(now);
        product.setUpdatedAt(now);
        catalogCacheEvictor.evictProductAfterCommit(productId);
    }

    public void validateDetailImageRolesForCreate(List<String> detailImageRoles, int detailCount) {
        resolvePositionalImageRoles(detailImageRoles, detailCount);
    }

    @Transactional(readOnly = true)
    public void validateDetailImagesForUpdate(int productId, List<Integer> deleteDetailImageIds, int addedDetailCount) {
        validateDetailImagesForUpdate(productId, deleteDetailImageIds, null, null, addedDetailCount);
    }

    @Transactional(readOnly = true)
    public void validateDetailImagesForUpdate(
            int productId,
            List<Integer> deleteDetailImageIds,
            Map<Integer, String> detailImageRoles,
            List<String> newDetailImageRoles,
            int addedDetailCount
    ) {
        findActiveProduct(productId);
        List<ProductImage> existingImages = productImageRepository
                .findByProduct_ProductIdOrderByDisplayOrderAsc(productId);
        Set<Integer> deleteIds = resolveDeleteDetailImageIds(existingImages, deleteDetailImageIds);
        validateRemainingDetailImageLimit(existingImages, deleteIds.size(), addedDetailCount);
        resolveExistingDetailImageRoles(existingImages, deleteIds, detailImageRoles);
        resolvePositionalImageRoles(newDetailImageRoles, addedDetailCount);
    }

    // 관리자 상품 수정
    // 전달된 항목만 수정하고, 요청에서 빠진 항목은 기존 값을 유지
    @Transactional
    public ProductResponse updateProduct(int productId, UpdateProductRequest request, String imageUrl) {
        return updateProduct(productId, request, imageUrl, List.of());
    }

    @Transactional
    public ProductResponse updateProduct(
            int productId,
            UpdateProductRequest request,
            String imageUrl,
            List<String> newDetailUrls
    ) {
        Product product = findActiveProduct(productId);
        List<String> safeNewDetailUrls = newDetailUrls == null ? List.of() : newDetailUrls;
        List<ProductImage> existingImages = productImageRepository
                .findByProduct_ProductIdOrderByDisplayOrderAsc(productId);
        Set<Integer> deleteIds = resolveDeleteDetailImageIds(existingImages, request.getDeleteDetailImageIds());
        validateRemainingDetailImageLimit(existingImages, deleteIds.size(), safeNewDetailUrls.size());
        Map<Integer, ProductImageRole> roleUpdates = resolveExistingDetailImageRoles(
                existingImages,
                deleteIds,
                request.getDetailImageRoles()
        );
        List<ProductImageRole> newDetailRoles = resolvePositionalImageRoles(
                request.getNewDetailImageRoles(),
                safeNewDetailUrls.size()
        );

        String previousParentId = parentCategoryId(product.getCategory());
        if (request.getCategoryId() != null) {
            product.setCategory(findSubcategory(request.getCategoryId()));
        }
        String parentId = parentCategoryId(product.getCategory());

        if (request.getName() != null) product.setName(request.getName());
        if (request.getBasePrice() != null) product.setBasePrice(request.getBasePrice());
        if (request.getStockQuantity() != null) product.setStockQuantity(request.getStockQuantity());
        if (request.getActive() != null) product.setActive(request.getActive());
        if (request.getDescription() != null) product.setDescription(request.getDescription());
        if (imageUrl != null) {
            product.setThumbnailUrl(imageUrl);
            syncPrimaryProductImage(product, imageUrl);
        }
        product.setUpdatedAt(LocalDateTime.now());

        if (!deleteIds.isEmpty() || !safeNewDetailUrls.isEmpty() || !roleUpdates.isEmpty()) {
            updateDetailGallery(product, existingImages, deleteIds, safeNewDetailUrls, roleUpdates, newDetailRoles);
        }

        ProductSpec spec = productSpecRepository.findById(productId).orElse(null);
        if (spec == null) {
            spec = new ProductSpec();
            spec.setProduct(product);
        }
        if (request.getLayout() != null) spec.setLayout(request.getLayout());
        if (request.getHousingMaterial() != null) spec.setHousingMaterial(request.getHousingMaterial());
        if (request.getSupportPins() != null) spec.setSupportPins(request.getSupportPins());
        if (request.getIsWireless() != null) spec.setIsWireless(request.getIsWireless());
        if (request.getSwitchPin() != null) spec.setSwitchPin(request.getSwitchPin());
        if (request.getSwitchType() != null) spec.setSwitchType(request.getSwitchType());
        if (request.getKeycapMaterial() != null) spec.setKeycapMaterial(request.getKeycapMaterial());

        if (!parentId.equals(previousParentId)) {
            clearUnusedSpecs(spec, parentId);
        }

        ProductSpec savedSpec = productSpecRepository.save(spec);
        catalogCacheEvictor.evictProductAfterCommit(productId);
        List<ProductImage> updatedImages = productImageRepository
                .findByProduct_ProductIdOrderByDisplayOrderAsc(productId);
        return ProductResponse.from(product, savedSpec, updatedImages);
    }

    // 이미지 교체 전에 기존 URL을 조회해 수정 성공 후 기존 파일을 정리합니다.
    @Transactional(readOnly = true)
    public String getThumbnailUrl(int productId) {
        return productRepository.findById(productId)
                .filter(product -> !product.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("상품을 찾을 수 없습니다"))
                .getThumbnailUrl();
    }

    // 대표 썸네일 변경 시 스토어 갤러리용 product_image(displayOrder = 0)도 함께 동기화
    private void syncPrimaryProductImage(Product product, String imageUrl) {
        if (imageUrl == null || imageUrl.isBlank()) return;
        List<ProductImage> images = productImageRepository
                .findByProduct_ProductIdOrderByDisplayOrderAsc(product.getProductId());
        ProductImage primary = images.stream()
                .filter(img -> img.getDisplayOrder() == 0)
                .findFirst()
                .orElse(null);
        if (primary == null) {
            primary = new ProductImage();
            primary.setProduct(product);
            primary.setDisplayOrder(0);
        }
        primary.setImageUrl(imageUrl);
        productImageRepository.save(primary);
    }

    private Product findActiveProduct(int productId) {
        return productRepository.findById(productId)
                .filter(existing -> !existing.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("상품을 찾을 수 없습니다"));
    }

    private Set<Integer> resolveDeleteDetailImageIds(List<ProductImage> existingImages, List<Integer> requestedIds) {
        if (requestedIds == null || requestedIds.isEmpty()) {
            return Set.of();
        }
        Set<Integer> validSecondaryIds = existingImages.stream()
                .filter(img -> img.getDisplayOrder() > 0)
                .map(ProductImage::getImageId)
                .collect(Collectors.toSet());
        Set<Integer> deleteIds = new LinkedHashSet<>();
        for (Integer requestedId : requestedIds) {
            if (requestedId == null || !validSecondaryIds.contains(requestedId)) {
                throw new InvalidProductImageException("삭제할 상세 이미지를 찾을 수 없거나 대표 이미지는 삭제할 수 없습니다.");
            }
            deleteIds.add(requestedId);
        }
        return deleteIds;
    }

    private void validateRemainingDetailImageLimit(List<ProductImage> existingImages, int deleteCount, int addedCount) {
        long currentSecondaryCount = existingImages.stream()
                .filter(img -> img.getDisplayOrder() > 0)
                .count();
        if (currentSecondaryCount - deleteCount + addedCount > 9) {
            throw new InvalidProductImageException("대표 이미지를 포함해 최대 10장까지 등록할 수 있습니다.");
        }
    }

    private List<ProductImageRole> resolvePositionalImageRoles(List<String> rawRoles, int imageCount) {
        if (rawRoles != null && rawRoles.size() > imageCount) {
            throw new InvalidProductImageException("상세 이미지 역할 목록 개수가 업로드한 이미지 수보다 많습니다.");
        }
        List<ProductImageRole> resolved = new ArrayList<>(imageCount);
        for (int i = 0; i < imageCount; i++) {
            String raw = (rawRoles != null && i < rawRoles.size()) ? rawRoles.get(i) : null;
            resolved.add(ProductImageRole.parseOrDefault(raw));
        }
        return resolved;
    }

    private Map<Integer, ProductImageRole> resolveExistingDetailImageRoles(
            List<ProductImage> existingImages,
            Set<Integer> deleteIds,
            Map<Integer, String> requestedRoles
    ) {
        if (requestedRoles == null || requestedRoles.isEmpty()) {
            return Map.of();
        }
        Set<Integer> validSecondaryIds = existingImages.stream()
                .filter(img -> img.getDisplayOrder() > 0)
                .map(ProductImage::getImageId)
                .collect(Collectors.toSet());
        Map<Integer, ProductImageRole> resolved = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> entry : requestedRoles.entrySet()) {
            Integer imageId = entry.getKey();
            if (imageId == null || !validSecondaryIds.contains(imageId)) {
                throw new InvalidProductImageException("역할을 변경할 상세 이미지를 찾을 수 없거나 대표 이미지는 변경할 수 없습니다.");
            }
            ProductImageRole parsedRole = ProductImageRole.parseOrDefault(entry.getValue());
            if (!deleteIds.contains(imageId)) {
                resolved.put(imageId, parsedRole);
            }
        }
        return resolved;
    }

    private void updateDetailGallery(
            Product product,
            List<ProductImage> existingImages,
            Set<Integer> deleteIds,
            List<String> newDetailUrls,
            Map<Integer, ProductImageRole> roleUpdates,
            List<ProductImageRole> newDetailRoles
    ) {
        List<ProductImage> toDelete = existingImages.stream()
                .filter(img -> deleteIds.contains(img.getImageId()))
                .toList();
        if (!toDelete.isEmpty()) {
            productImageRepository.deleteAll(toDelete);
            productImageRepository.flush();
        }

        List<ProductImage> remainingSecondary = existingImages.stream()
                .filter(img -> img.getDisplayOrder() > 0 && !deleteIds.contains(img.getImageId()))
                .sorted(Comparator.comparingInt(ProductImage::getDisplayOrder).thenComparingInt(ProductImage::getImageId))
                .toList();

        int nextOrder = 1;
        List<ProductImage> toSave = new ArrayList<>();
        for (ProductImage existing : remainingSecondary) {
            boolean changed = false;
            if (existing.getDisplayOrder() != nextOrder) {
                existing.setDisplayOrder(nextOrder);
                changed = true;
            }
            ProductImageRole nextRole = roleUpdates.get(existing.getImageId());
            if (nextRole != null && existing.getImageRole() != nextRole) {
                existing.setImageRole(nextRole);
                changed = true;
            }
            if (changed) {
                toSave.add(existing);
            }
            nextOrder++;
        }
        for (int index = 0; index < newDetailUrls.size(); index++) {
            ProductImage added = new ProductImage();
            added.setProduct(product);
            added.setImageUrl(newDetailUrls.get(index));
            added.setDisplayOrder(nextOrder++);
            added.setImageRole(index < newDetailRoles.size() ? newDetailRoles.get(index) : ProductImageRole.DEFAULT);
            toSave.add(added);
        }
        if (!toSave.isEmpty()) {
            productImageRepository.saveAll(toSave);
        }
    }

    // 카테고리 보조 메서드
    private Category findSubcategory(String categoryId) {
        return categoryRepository.findById(categoryId)
                .filter(category -> category.getParent() != null && category.getParent().getParent() == null)
                .orElseThrow(() -> new ResourceNotFoundException("소분류 카테고리를 찾을 수 없습니다."));
    }

    private String parentCategoryId(Category category) {
        Category parent = category.getParent();
        return parent == null ? category.getCategoryId() : parent.getCategoryId();
    }

    private void clearUnusedSpecs(ProductSpec spec, String parentId) {
        if (!"housing".equals(parentId) && !"pcb".equals(parentId)) {
            spec.setLayout(null);
        }
        if (!"housing".equals(parentId)) {
            spec.setHousingMaterial(null);
        }
        if (!"pcb".equals(parentId)) {
            spec.setSupportPins(null);
            spec.setIsWireless(null);
        }
        if (!"switches".equals(parentId)) {
            spec.setSwitchPin(null);
            spec.setSwitchType(null);
        }
        if (!"keycaps".equals(parentId)) {
            spec.setKeycapMaterial(null);
        }
    }
}
