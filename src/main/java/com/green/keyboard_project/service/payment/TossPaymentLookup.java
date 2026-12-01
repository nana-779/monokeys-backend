package com.green.keyboard_project.service.payment;

import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

/** 승인 복구와 취소 대사에서 사용하는 토스 결제 조회입니다. 결제 상태를 변경하지 않습니다. */
public final class TossPaymentLookup {
    private TossPaymentLookup() {}

    public static ResponseEntity<String> byKey(RestClient http, String paymentKey) {
        return http.get().uri("/v1/payments/{paymentKey}", paymentKey).retrieve().toEntity(String.class);
    }
}
