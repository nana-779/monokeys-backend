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
    // 코어 결제 승인 API에서 카드·계좌·한도 등 명시적인 거절로 확인된 코드입니다.
    private static final Set<String> BAD_REQUEST_DECLINE_CODES = Set.of(
            "REJECT_CARD_PAYMENT", "EXCEED_MAX_DAILY_PAYMENT_COUNT",
            "EXCEED_MAX_PAYMENT_AMOUNT", "PAY_PROCESS_CANCELED", "PAY_PROCESS_ABORTED",
            "INVALID_REJECT_CARD", "INVALID_CARD_EXPIRATION", "INVALID_STOPPED_CARD",
            "INVALID_CARD_LOST_OR_STOLEN", "INVALID_CARD_NUMBER", "NOT_ALLOWED_POINT_USE",
            "EXCEED_MAX_CARD_INSTALLMENT_PLAN", "INVALID_CARD_INSTALLMENT_PLAN",
            "NOT_SUPPORTED_INSTALLMENT_PLAN_CARD_OR_MERCHANT", "NOT_SUPPORTED_MONTHLY_INSTALLMENT_PLAN",
            "BELOW_MINIMUM_AMOUNT", "RESTRICTED_TRANSFER_ACCOUNT", "INVALID_ACCOUNT_INFO_RE_REGISTER",
            "EXCEED_MAX_ONE_DAY_WITHDRAW_AMOUNT", "EXCEED_MAX_ONE_TIME_WITHDRAW_AMOUNT",
            "EXCEED_MAX_AMOUNT", "EXCEED_MAX_MONTHLY_PAYMENT_AMOUNT");
    private static final Set<String> FORBIDDEN_DECLINE_CODES = Set.of(
            "REJECT_ACCOUNT_PAYMENT", "REJECT_CARD_PAYMENT", "REJECT_CARD_COMPANY",
            "REJECT_TOSSPAY_INVALID_ACCOUNT", "EXCEED_MAX_AUTH_COUNT", "EXCEED_MAX_ONE_DAY_AMOUNT",
            "INVALID_PASSWORD");

    public enum ApprovalStatus { DONE, WAITING_FOR_DEPOSIT }

    public enum LookupOutcome { PAID, NOT_PAID, UNCERTAIN }

    public record Approval(Payment.PaymentMethodType method, ApprovalStatus status) {}

    private final String secretKey;
    private final RestClient confirmRestClient;
    private final RestClient lookupRestClient;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Autowired
    public TossOrderConfirmClient(
            @Value("${TOSS_PAYMENTS_SECRET_KEY:${toss.payments.secret-key:}}") String secretKey,
            @Value("${toss.payments.confirm.read-timeout-seconds:60}") long confirmReadTimeoutSeconds,
            @Value("${toss.payments.lookup.read-timeout-seconds:15}") long lookupReadTimeoutSeconds
    ) {
        this(secretKey, createRestClient(confirmReadTimeoutSeconds), createRestClient(lookupReadTimeoutSeconds));
    }

    TossOrderConfirmClient(String secretKey, RestClient restClient) {
        this(secretKey, restClient, restClient);
    }

    private TossOrderConfirmClient(String secretKey, RestClient confirmRestClient, RestClient lookupRestClient) {
        this.secretKey = secretKey != null ? secretKey.trim() : "";
        this.confirmRestClient = configureDefaults(confirmRestClient, this.secretKey);
        this.lookupRestClient = configureDefaults(lookupRestClient, this.secretKey);
    }

    private static RestClient configureDefaults(RestClient restClient, String secretKey) {
        return restClient.mutate().baseUrl(BASE_URL).defaultHeaders(headers ->
                headers.setBasicAuth(secretKey, "", StandardCharsets.UTF_8)).build();
    }

    private static RestClient createRestClient(long readTimeoutSeconds) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(Math.max(1L, readTimeoutSeconds)));

        return RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    /**
     * 토스의 최종 승인 응답을 검증하고 결제 완료와 계좌 발급을 구분합니다.
     * 확정 거절 외에는 승인 여부가 불명확할 수 있으므로 호출자가 조회로 확인하게 합니다.
     */
    public Approval confirmPayment(String paymentKey, String orderNumber, int amount) {
        if (secretKey.isBlank()) {
            throw new InvalidStateException("토스페이먼츠 시크릿 키(TOSS_PAYMENTS_SECRET_KEY)가 설정되지 않았습니다.");
        }

        try {
            String responseBody = confirmRestClient.post()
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
            if (isDecline(e)) {
                throw new DeclinedApproval();
            }
            throw uncertain(orderNumber, "HTTP " + e.getStatusCode().value());
        } catch (RestClientException | JacksonException e) {
            throw uncertain(orderNumber, e.getClass().getSimpleName());
        }
    }

    /** 저장 실패나 응답 소실 이후에 승인 API를 호출하지 않고 결제 키로 결과만 조회합니다. */
    public Approval lookupCompletedPayment(String paymentKey, String orderNumber, int amount) {
        if (secretKey.isBlank()) throw uncertain(orderNumber, "lookup credentials unavailable");
        try {
            var response = TossPaymentLookup.byKey(lookupRestClient, paymentKey);
            if (response.getStatusCode().value() != 200) throw uncertain(orderNumber, "unexpected lookup status");
            return validate(response.getBody(), paymentKey, orderNumber, amount, false);
        } catch (RestClientException | JacksonException failure) {
            throw uncertain(orderNumber, "lookup " + failure.getClass().getSimpleName());
        }
    }

    /**
     * 미확정 주문 만료 전 PG 실제 상태를 재조회해 결제 완료 / 미결제 확정 / 미확정을 구분합니다.
     * 통신 오류·5xx·응답 불일치 등은 모두 안전하게 UNCERTAIN으로 반환합니다.
     */
    public LookupOutcome inspectPaymentStatus(String paymentKey, String orderNumber, int amount) {
        if (secretKey.isBlank() || paymentKey == null || paymentKey.isBlank()) {
            return LookupOutcome.UNCERTAIN;
        }
        try {
            var response = TossPaymentLookup.byKey(lookupRestClient, paymentKey);
            if (response.getStatusCode().value() != 200) {
                return LookupOutcome.UNCERTAIN;
            }
            String body = response.getBody();
            if (body == null || body.isBlank()) {
                return LookupOutcome.UNCERTAIN;
            }
            JsonNode root = jsonMapper.readTree(body);
            if (!matchesPaymentRequest(root, paymentKey, orderNumber, amount)) {
                return LookupOutcome.UNCERTAIN;
            }
            String status = root.path("status").asText("");
            if ("DONE".equals(status) || "WAITING_FOR_DEPOSIT".equals(status)) {
                return LookupOutcome.PAID;
            }
            if ("ABORTED".equals(status) || "EXPIRED".equals(status) || "READY".equals(status)) {
                return LookupOutcome.NOT_PAID;
            }
            return LookupOutcome.UNCERTAIN;
        } catch (RestClientResponseException responseFailure) {
            if (responseFailure.getStatusCode().value() == 404
                    && Set.of("NOT_FOUND_PAYMENT", "NOT_FOUND_PAYMENT_SESSION")
                    .contains(readErrorCode(responseFailure))) {
                return LookupOutcome.NOT_PAID;
            }
            return LookupOutcome.UNCERTAIN;
        } catch (RestClientException | JacksonException failure) {
            return LookupOutcome.UNCERTAIN;
        }
    }

    // 같은 주문·키·금액·통화의 응답인지 확인한 뒤에만 DB 저장에 사용할 결과로 전달합니다.
    private Approval validate(String responseBody, String paymentKey, String orderNumber, int amount,
                              boolean allowIssuance) {
        if (responseBody == null || responseBody.isBlank()) {
            throw uncertain(orderNumber, "empty response");
        }

        JsonNode root = jsonMapper.readTree(responseBody);
        String status = root.path("status").asText("");
        if (!matchesPaymentRequest(root, paymentKey, orderNumber, amount)) {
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

    private static boolean matchesPaymentRequest(JsonNode root, String paymentKey, String orderNumber, int amount) {
        if (root == null || root.isNull()) {
            return false;
        }
        JsonNode totalAmount = root.path("totalAmount");
        return paymentKey.equals(root.path("paymentKey").textValue())
                && orderNumber.equals(root.path("orderId").textValue())
                && "KRW".equals(root.path("currency").textValue())
                && totalAmount.isIntegralNumber() && totalAmount.canConvertToInt()
                && totalAmount.intValue() == amount;
    }

    private String readErrorCode(RestClientResponseException failure) {
        String body = failure.getResponseBodyAsString();
        if (body.isBlank()) {
            return "";
        }
        try {
            JsonNode response = jsonMapper.readTree(body);
            return response != null ? response.path("code").asText("") : "";
        } catch (JacksonException ignored) {
            return "";
        }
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

    private boolean isDecline(RestClientResponseException failure) {
        // 이미 처리된 결제나 PG 장애 등 목록에 없는 응답은 기존 조회·복구 경로로 보냅니다.
        Set<String> declineCodes = switch (failure.getStatusCode().value()) {
            case 400 -> BAD_REQUEST_DECLINE_CODES;
            case 403 -> FORBIDDEN_DECLINE_CODES;
            default -> Set.of();
        };
        if (declineCodes.isEmpty()) return false;
        return declineCodes.contains(readErrorCode(failure));
    }

    private UncertainApproval uncertain(String orderNumber, String detail) {
        return uncertain(orderNumber, detail, false);
    }

    private UncertainApproval uncertain(String orderNumber, String detail, boolean mismatch) {
        log.warn("토스 결제 결과 확인 필요: orderNumber={}, detail={}", orderNumber, detail);
        return new UncertainApproval(mismatch);
    }

    /** 토스가 명시적으로 승인 거절을 응답한 경우입니다. */
    public static final class DeclinedApproval extends InvalidStateException {
        public DeclinedApproval() {
            super("토스 결제 승인이 거절되었습니다.");
        }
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
