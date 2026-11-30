package com.green.keyboard_project.service.payment;

import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

public final class TossPaymentLookup {
    private TossPaymentLookup() {}

    public static ResponseEntity<String> byKey(RestClient http, String paymentKey) {
        return http.get().uri("/v1/payments/{paymentKey}", paymentKey).retrieve().toEntity(String.class);
    }
}
