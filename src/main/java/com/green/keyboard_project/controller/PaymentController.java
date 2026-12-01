package com.green.keyboard_project.controller;

import com.green.keyboard_project.dto.ApiResponse;
import com.green.keyboard_project.dto.order.OrderResponse;
import com.green.keyboard_project.dto.payment.PaymentCompleteRequest;
import com.green.keyboard_project.exceptions.PaymentLockFailure;
import com.green.keyboard_project.service.OrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * 결제 승인 및 취소 컨트롤러
 */
@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {
    public record PaymentError(String code) {}

    private final OrderService orderService;

    /**
     * 1. 결제 최종 승인 요청 (POST /api/payments/complete)
     * - 프론트엔드 성공 페이지에서 paymentKey, orderId, amount를 받아 토스 서버 승인 후 DB 상태를 갱신합니다.
     */
    @PostMapping("/complete")
    public ResponseEntity<ApiResponse<OrderResponse>> completePayment(
            @AuthenticationPrincipal Integer userId,
            @Valid @RequestBody PaymentCompleteRequest request
    ) {
        OrderResponse response = orderService.completePayment(
                userId,
                request.getOrderId(),
                request.getPaymentKey(),
                request.getAmount()
        );
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @PostMapping("/complete/recover")
    public ResponseEntity<ApiResponse<OrderResponse>> recoverPayment(
            @AuthenticationPrincipal Integer userId,
            @Valid @RequestBody PaymentCompleteRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.ok(orderService.recoverPayment(
                userId, request.getOrderId(), request.getPaymentKey(), request.getAmount())));
    }

    @ExceptionHandler(PaymentLockFailure.BeforeApproval.class)
    public ResponseEntity<ApiResponse<PaymentError>> retryableApproval(PaymentLockFailure.BeforeApproval failure) {
        return ResponseEntity.status(409).body(ApiResponse.<PaymentError>builder()
                .success(false).message(failure.getMessage()).data(new PaymentError("PAYMENT_APPROVAL_RETRYABLE")).build());
    }

    /**
     * 2. 결제 실패/취소 통지 (POST /api/payments/fail)
     * - 결제 기록이 없는 대기 주문만 처리합니다. 취소는 주문을 삭제하고 결제 실패는 주문 내역에 남깁니다.
     */
    @PostMapping("/fail")
    public ResponseEntity<ApiResponse<String>> failPayment(
            @AuthenticationPrincipal Integer userId,
            @RequestParam("orderId") String orderId,
            @RequestParam(name = "code", required = false) String code,
            @RequestParam(name = "message", defaultValue = "결제 실패") String message
    ) {
        orderService.failPayment(userId, orderId, code, message);
        return ResponseEntity.ok(ApiResponse.ok("결제 실패 처리가 완료되었습니다."));
    }
}
