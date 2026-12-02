package com.green.keyboard_project.controller;

import com.green.keyboard_project.dto.ApiResponse;
import com.green.keyboard_project.dto.review.*;
import com.green.keyboard_project.service.ReviewService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class ReviewController {

    private final ReviewService reviewService;

    /** 리뷰 첨부 이미지 업로드 */
    @PostMapping(value = "/api/reviews/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<ReviewImageUploadResponse>> uploadReviewImage(
            @AuthenticationPrincipal Integer userId,
            @RequestPart("image") MultipartFile image
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(reviewService.uploadImage(userId, image)));
    }

    /** 작성·수정 취소 등으로 연결되지 않은 고아 리뷰 이미지 삭제 */
    @DeleteMapping("/api/reviews/images")
    public ResponseEntity<ApiResponse<Boolean>> deleteUnreferencedReviewImage(
            @AuthenticationPrincipal Integer userId,
            @RequestParam("imageUrl") String imageUrl
    ) {
        return ResponseEntity.ok(ApiResponse.ok(reviewService.deleteUnreferencedImage(userId, imageUrl)));
    }

    /** 리뷰 작성 */
    @PostMapping("/api/reviews")
    public ResponseEntity<ApiResponse<ReviewResponse>> createReview(
            @AuthenticationPrincipal Integer userId,
            @Valid @RequestBody ReviewCreateRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(reviewService.createReview(userId, request)));
    }

    /** 리뷰 수정 (작성 후 24시간 이내·1회 제한, 별점 변경 불가) */
    @PatchMapping("/api/reviews/{reviewId}")
    public ResponseEntity<ApiResponse<ReviewResponse>> updateReview(
            @AuthenticationPrincipal Integer userId,
            @PathVariable int reviewId,
            @Valid @RequestBody ReviewUpdateRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.ok(reviewService.updateReview(userId, reviewId, request)));
    }

    /** 리뷰 소프트 삭제 */
    @DeleteMapping("/api/reviews/{reviewId}")
    public ResponseEntity<ApiResponse<Void>> deleteReview(
            @AuthenticationPrincipal Integer userId,
            @PathVariable int reviewId
    ) {
        reviewService.deleteReview(userId, reviewId);
        return ResponseEntity.ok(ApiResponse.ok());
    }

    /** 내가 작성한 리뷰 목록 조회 */
    @GetMapping("/api/reviews/me")
    public ResponseEntity<ApiResponse<ReviewListResponse>> getMyReviews(
            @AuthenticationPrincipal Integer userId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "10") int size
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(reviewService.getMyReviews(userId, page, size)));
    }

    /** 내가 지금 작성 가능한 구매 확정 주문 상품 목록 조회 */
    @GetMapping("/api/reviews/writable")
    public ResponseEntity<ApiResponse<List<WritableReviewItemResponse>>> getWritableReviewItems(
            @AuthenticationPrincipal Integer userId
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(reviewService.getWritableReviewItems(userId)));
    }

    /** 주문 내역 목록 화면용 구매 확정 주문별 리뷰 진행 요약 조회 */
    @GetMapping("/api/reviews/orders/summary")
    public ResponseEntity<ApiResponse<List<OrderReviewSummaryResponse>>> getMyOrderReviewSummaries(
            @AuthenticationPrincipal Integer userId
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(reviewService.getMyOrderReviewSummaries(userId)));
    }

    /** 주문 상세 화면용 품목별 리뷰 자격·작성 상태 조회 */
    @GetMapping("/api/reviews/orders/{orderNumber}")
    public ResponseEntity<ApiResponse<OrderReviewStatusResponse>> getOrderReviewStatuses(
            @AuthenticationPrincipal Integer userId,
            @PathVariable String orderNumber
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(reviewService.getOrderReviewStatuses(userId, orderNumber)));
    }

    /** 상품별 공개 리뷰 목록·평점 요약 조회 */
    @GetMapping("/api/products/{productId}/reviews")
    public ResponseEntity<ApiResponse<ProductReviewListResponse>> getProductReviews(
            @PathVariable int productId,
            @AuthenticationPrincipal Integer viewerUserId,
            @RequestParam(name = "sort", defaultValue = "latest") String sort,
            @RequestParam(name = "photoOnly", defaultValue = "false") boolean photoOnly,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "10") int size
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(reviewService.getProductReviews(productId, viewerUserId, sort, photoOnly, page, size)));
    }
}
