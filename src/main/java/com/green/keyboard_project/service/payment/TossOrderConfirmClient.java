package com.green.keyboard_project.service.payment;

import com.green.keyboard_project.entity.Payment;
import com.green.keyboard_project.exceptions.InvalidStateException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

/**
 * 실제 주문(ORD-...) 전용 토스페이먼츠 서버 최종 승인 클라이언트
 */
@Slf4j
@Service
public class TossOrderConfirmClient {

    private static final String BASE_URL = "https://api.tosspayments.com";
    private static final Set<String> DECLINE_CODES = Set.of(
            "REJECT_CARD_PAYMENT", "EXCEED_MAX_DAILY_PAYMENT_COUNT",
            "EXCEED_MAX_PAYMENT_AMOUNT", "PAY_PROCESS_CANCELED", "PAY_PROCESS_ABORTED");

    public enum ApprovalStatus { DONE, WAITING_FOR_DEPOSIT }

    public record Approval(Payment.PaymentMethodType method, ApprovalStatus status) {}

    private final String secretKey;
    private final RestClient restClient;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Autowired
    public TossOrderConfirmClient(
            @Value("${TOSS_PAYMENTS_SECRET_KEY:${toss.payments.secret-key:}}") String secretKey
    ) {
        this(secretKey, createRestClient());
    }

    TossOrderConfirmClient(String secretKey, RestClient restClient) {
        this.secretKey = secretKey != null ? secretKey.trim() : "";
        this.restClient = restClient.mutate().baseUrl(BASE_URL).defaultHeaders(headers ->
                headers.setBasicAuth(this.secretKey, "", StandardCharsets.UTF_8)).build();
    }

    private static RestClient createRestClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(60));

        return RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    /**
     * 토스의 최종 승인 응답을 검증하고 결제 완료와 계좌 발급을 구분합니다.
     */
    public Approval confirmPayment(String paymentKey, String orderNumber, int amount) {
        if (secretKey.isBlank()) {
            throw new InvalidStateException("토스페이먼츠 시크릿 키(TOSS_PAYMENTS_SECRET_KEY)가 설정되지 않았습니다.");
        }

        try {
            String responseBody = restClient.post()
                    .uri("/v1/payments/confirm")
                    .header("Idempotency-Key", orderNumber)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "paymentKey", paymentKey,
                            "orderId", orderNumber,
                            "amount", amount
                    ))
                    .retrieve()
                    .body(String.class);

            return validate(responseBody, paymentKey, orderNumber, amount, true);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 400 && isDecline(e.getResponseBodyAsString())) {
                throw new InvalidStateException("토스 결제 승인이 거절되었습니다.");
            }
            throw uncertain(orderNumber, "HTTP " + e.getStatusCode().value());
        } catch (RestClientException | JacksonException e) {
            throw uncertain(orderNumber, e.getClass().getSimpleName());
        }
    }

    public Approval lookupCompletedPayment(String paymentKey, String orderNumber, int amount) {
        if (secretKey.isBlank()) throw uncertain(orderNumber, "lookup credentials unavailable");
        try {
            var response = TossPaymentLookup.byKey(restClient, paymentKey);
            if (response.getStatusCode().value() != 200) throw uncertain(orderNumber, "unexpected lookup status");
            return validate(response.getBody(), paymentKey, orderNumber, amount, false);
        } catch (RestClientException | JacksonException failure) {
            throw uncertain(orderNumber, "lookup " + failure.getClass().getSimpleName());
        }
    }

    private Approval validate(String responseBody, String paymentKey, String orderNumber, int amount,
                              boolean allowIssuance) {
        if (responseBody == null || responseBody.isBlank()) {
            throw uncertain(orderNumber, "empty response");
        }

        JsonNode root = jsonMapper.readTree(responseBody);
        String status = root.path("status").asText("");
        JsonNode totalAmount = root.path("totalAmount");
        if (!paymentKey.equals(root.path("paymentKey").textValue())
                || !orderNumber.equals(root.path("orderId").textValue())
                || !"KRW".equals(root.path("currency").textValue())
                || !totalAmount.isIntegralNumber() || !totalAmount.canConvertToInt()
                || totalAmount.intValue() != amount) {
            throw uncertain(orderNumber, "response does not match request", true);
        }

        Payment.PaymentMethodType method = mapPaymentMethod(root.path("method").asText(""));
        if (method != null && method != Payment.PaymentMethodType.VIRTUAL_ACCOUNT && "DONE".equals(status)) {
            return new Approval(method, ApprovalStatus.DONE);
        }
        if (allowIssuance && method == Payment.PaymentMethodType.VIRTUAL_ACCOUNT && "WAITING_FOR_DEPOSIT".equals(status)
                && root.path("virtualAccount").isObject()) {
            return new Approval(method, ApprovalStatus.WAITING_FOR_DEPOSIT);
        }
        throw uncertain(orderNumber, "unsupported method or status", true);
    }

    private Payment.PaymentMethodType mapPaymentMethod(String method) {
        return switch (method) {
            case "카드", "CARD" -> Payment.PaymentMethodType.CARD;
            case "계좌이체", "TRANSFER" -> Payment.PaymentMethodType.TRANSFER;
            case "간편결제", "EASY_PAY" -> Payment.PaymentMethodType.EASY_PAY;
            case "가상계좌", "VIRTUAL_ACCOUNT" -> Payment.PaymentMethodType.VIRTUAL_ACCOUNT;
            default -> null;
        };
    }

    private boolean isDecline(String body) {
        if (body.isBlank()) return false;
        try {
            JsonNode response = jsonMapper.readTree(body);
            return response != null && DECLINE_CODES.contains(response.path("code").asText(""));
        } catch (JacksonException ignored) {
            return false;
        }
    }

    private UncertainApproval uncertain(String orderNumber, String detail) {
        return uncertain(orderNumber, detail, false);
    }

    private UncertainApproval uncertain(String orderNumber, String detail, boolean mismatch) {
        log.warn("토스 결제 결과 확인 필요: orderNumber={}, detail={}", orderNumber, detail);
        return new UncertainApproval(mismatch);
    }

    public static final class UncertainApproval extends InvalidStateException {
        private final boolean mismatch;

        public UncertainApproval(boolean mismatch) {
            super("결제 승인 결과를 확인하지 못했습니다. 다시 결제하지 말고 주문 내역을 확인해 주세요.");
            this.mismatch = mismatch;
        }

        public boolean isMismatch() {
            return mismatch;
        }
    }
}
