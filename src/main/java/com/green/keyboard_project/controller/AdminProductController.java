package com.green.keyboard_project.controller;

import com.green.keyboard_project.dto.ApiResponse;
import com.green.keyboard_project.dto.CreateProductRequest;
import com.green.keyboard_project.dto.UpdateProductRequest;
import com.green.keyboard_project.service.AdminProductService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import lombok.AllArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import com.green.keyboard_project.exceptions.InvalidProductImageException;
import com.green.keyboard_project.service.ProductImageStorageService;
import com.green.keyboard_project.dto.ProductResponse;

@RestController
@RequestMapping("/api/admin/products")
@AllArgsConstructor
public class AdminProductController {
    private final AdminProductService adminProductService;
    private final ProductImageStorageService imageStorageService;

    // 관리자 상품 전체 조회
    @GetMapping
    public ResponseEntity<ApiResponse<List<ProductResponse>>> getAllProducts() {
        return ResponseEntity.ok(ApiResponse.ok(adminProductService.getAllProducts()));
    }

    // 관리자 상품 상세 조회
    @GetMapping("/{productId}")
    public ResponseEntity<ApiResponse<ProductResponse>> getProduct(@PathVariable int productId) {
        return ResponseEntity.ok(ApiResponse.ok(adminProductService.getProduct(productId)));
    }

    // 상품 등록
    @Operation(description = "대표 이미지 1장은 필수이며 상세 이미지는 선택한 순서대로 최대 9장까지 등록합니다. 각 파일은 5MB 이하입니다.")
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<ProductResponse>> createProduct(
            @Valid @RequestPart("product") CreateProductRequest request,
            @RequestPart("image") MultipartFile image,
            @ArraySchema(maxItems = 9, schema = @Schema(type = "string", format = "binary"))
            @RequestPart(value = "detailImages", required = false) List<MultipartFile> detailImages
    ) {
        var details = detailImages == null ? List.<MultipartFile>of() : detailImages;
        if (image.isEmpty()) {
            throw new InvalidProductImageException("대표 이미지 파일이 비어 있습니다.");
        }
        for (int index = 0; index < details.size(); index++) {
            if (details.get(index).isEmpty()) {
                throw new InvalidProductImageException("상세 이미지 " + (index + 1) + "번째 파일이 비어 있습니다.");
            }
        }
        if (details.size() > 9) {
            throw new InvalidProductImageException("대표 이미지를 포함해 최대 10장까지 등록할 수 있습니다.");
        }
        String primaryUrl = null;
        List<String> detailUrls = new ArrayList<>();
        ProductResponse created;
        try {
            primaryUrl = imageStorageService.store(image);
            for (var file : details) detailUrls.add(imageStorageService.store(file));
            created = adminProductService.createProduct(request, primaryUrl, detailUrls);
        } catch (RuntimeException e) {
            if (primaryUrl != null) detailUrls.add(primaryUrl);
            for (var url : detailUrls) {
                try {
                    imageStorageService.deleteByUrl(url);
                } catch (RuntimeException cleanupError) {
                    e.addSuppressed(cleanupError);
                }
            }
            throw e;
        }
        return ResponseEntity.created(URI.create("/api/admin/products/" + created.productId()))
                .body(ApiResponse.ok(created));
    }

    // 관리자 상품 수정
    @PatchMapping(value = "/{productId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<ProductResponse>> updateProduct(
            @PathVariable int productId,
            @Valid @RequestPart("product") UpdateProductRequest request,
            @RequestPart(value = "image", required = false) MultipartFile image
    ) {
        String newImageUrl = image != null && !image.isEmpty() ? imageStorageService.store(image) : null;
        ProductResponse updated;
        try {
            updated = adminProductService.updateProduct(productId, request, newImageUrl);
        } catch (RuntimeException e) {
            imageStorageService.deleteByUrl(newImageUrl);
            throw e;
        }
        // 주문내역에서 사용할 수 있도록 교체 전 이미지 파일도 보존합니다.
        return ResponseEntity.ok(ApiResponse.ok(updated));
    }

    // 상품을 논리 삭제하며 주문내역에 필요한 이미지 파일은 보존합니다.
    @DeleteMapping("/{productId}")
    public ResponseEntity<ApiResponse<Void>> deleteProduct(@PathVariable int productId) {
        adminProductService.deleteProduct(productId);
        return ResponseEntity.ok(ApiResponse.ok());
    }
}
