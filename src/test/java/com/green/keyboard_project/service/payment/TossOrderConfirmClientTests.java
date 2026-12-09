package com.green.keyboard_project.service.payment;

import com.green.keyboard_project.entity.Payment.PaymentMethodType;
import com.green.keyboard_project.exceptions.InvalidStateException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;

import static com.green.keyboard_project.service.payment.TossOrderConfirmClient.ApprovalStatus.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class TossOrderConfirmClientTests {
    private static final String URL = "https://api.tosspayments.com/v1/payments/confirm";
    private static final String RESPONSE = """
            {"paymentKey":"fixture-key","orderId":"ORD-FIXTURE","currency":"KRW","method":"카드",
             "totalAmount":1000,"status":"DONE","virtualAccount":null}
            """;

    private MockRestServiceServer server;
    private TossOrderConfirmClient client;

    @BeforeEach
    void setUp() {
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new TossOrderConfirmClient("test_fixture_only", builder.build());
    }

    @AfterEach
    void verifyRequests() {
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({"카드,CARD", "계좌이체,TRANSFER", "간편결제,EASY_PAY"})
    void acceptsMatchingDone(String method, PaymentMethodType expected) {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "ORD-FIXTURE"))
                .andExpect(content().json("""
                        {"paymentKey":"fixture-key","orderId":"ORD-FIXTURE","amount":1000}
                        """))
                .andRespond(withSuccess(RESPONSE.replace("카드", method), MediaType.APPLICATION_JSON));

        assertThat(confirm()).isEqualTo(new TossOrderConfirmClient.Approval(expected, DONE));
    }

    @Test
    void distinguishesVirtualAccountIssuanceFromApproval() {
        String response = RESPONSE.replace("카드", "가상계좌").replace("DONE", "WAITING_FOR_DEPOSIT")
                .replace("\"virtualAccount\":null", "\"virtualAccount\":{\"accountType\":\"일반\"}");
        server.expect(requestTo(URL)).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));

        assertThat(confirm()).isEqualTo(new TossOrderConfirmClient.Approval(PaymentMethodType.VIRTUAL_ACCOUNT, WAITING_FOR_DEPOSIT));
    }

    @ParameterizedTest
    @CsvSource({"fixture-key,wrong-key", "ORD-FIXTURE,ORD-OTHER", "KRW,USD", "1000,1000.1", "1000,4294968296",
            "1000,999", "카드,휴대폰", "카드,가상계좌", "DONE,WAITING_FOR_DEPOSIT", "DONE,IN_PROGRESS"})
    void treatsMismatchedOrUnexpectedSuccessAsUncertain(String original, String replacement) {
        server.expect(requestTo(URL)).andRespond(withSuccess(RESPONSE.replace(original, replacement), MediaType.APPLICATION_JSON));
        assertUncertain();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "null", ""})
    void treatsMalformedResponseAsUncertain(String body) {
        server.expect(requestTo(URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        assertUncertain();
    }

    @Test
    void doesNotRetryAfterNetworkTimeout() {
        server.expect(requestTo(URL)).andRespond(withException(new SocketTimeoutException("fake timeout")));
        assertUncertain();
    }

    @ParameterizedTest
    @CsvSource({
            "400,ALREADY_PROCESSED_PAYMENT", "400,ALREADY_PROCESSING_REQUEST", "400,PROVIDER_ERROR",
            "400,CARD_PROCESSING_ERROR", "400,UNKNOWN_ERROR", "401,UNAUTHORIZED_KEY",
            "403,FORBIDDEN_REQUEST", "404,NOT_FOUND_PAYMENT_SESSION",
            "500,FAILED_PAYMENT_INTERNAL_SYSTEM_PROCESSING", "500,REJECT_CARD_PAYMENT"
    })
    void doesNotRetryAfterAnUncertainHttpResponse(int status, String code) {
        respondWithError(status, code);
        assertUncertain();
    }

    @Test
    void lookupValidatesCompletedPaymentWithoutPosting() {
        server.expect(requestTo("https://api.tosspayments.com/v1/payments/fixture-key"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(RESPONSE, MediaType.APPLICATION_JSON));
        assertThat(client.lookupCompletedPayment("fixture-key", "ORD-FIXTURE", 1000))
                .isEqualTo(new TossOrderConfirmClient.Approval(PaymentMethodType.CARD, DONE));
    }

    @ParameterizedTest
    @CsvSource({"fixture-key,foreign-key", "ORD-FIXTURE,ORD-OTHER", "KRW,USD", "1000,999",
            "카드,가상계좌", "DONE,WAITING_FOR_DEPOSIT"})
    void lookupRejectsUnverifiablePayment(String original, String replacement) {
        server.expect(requestTo("https://api.tosspayments.com/v1/payments/fixture-key"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(RESPONSE.replace(original, replacement), MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.lookupCompletedPayment("fixture-key", "ORD-FIXTURE", 1000))
                .isInstanceOf(TossOrderConfirmClient.UncertainApproval.class);
    }

    @ParameterizedTest
    @CsvSource({
            "400,REJECT_CARD_PAYMENT", "400,EXCEED_MAX_DAILY_PAYMENT_COUNT", "400,EXCEED_MAX_PAYMENT_AMOUNT",
            "400,PAY_PROCESS_CANCELED", "400,PAY_PROCESS_ABORTED",
            "400,INVALID_REJECT_CARD", "400,INVALID_CARD_EXPIRATION", "400,INVALID_STOPPED_CARD",
            "400,INVALID_CARD_LOST_OR_STOLEN", "400,INVALID_CARD_NUMBER", "400,NOT_ALLOWED_POINT_USE",
            "400,EXCEED_MAX_CARD_INSTALLMENT_PLAN", "400,INVALID_CARD_INSTALLMENT_PLAN",
            "400,NOT_SUPPORTED_INSTALLMENT_PLAN_CARD_OR_MERCHANT", "400,NOT_SUPPORTED_MONTHLY_INSTALLMENT_PLAN",
            "400,BELOW_MINIMUM_AMOUNT", "400,RESTRICTED_TRANSFER_ACCOUNT", "400,INVALID_ACCOUNT_INFO_RE_REGISTER",
            "400,EXCEED_MAX_ONE_DAY_WITHDRAW_AMOUNT", "400,EXCEED_MAX_ONE_TIME_WITHDRAW_AMOUNT",
            "400,EXCEED_MAX_AMOUNT", "400,EXCEED_MAX_MONTHLY_PAYMENT_AMOUNT",
            "403,REJECT_ACCOUNT_PAYMENT", "403,REJECT_CARD_PAYMENT", "403,REJECT_CARD_COMPANY",
            "403,REJECT_TOSSPAY_INVALID_ACCOUNT", "403,EXCEED_MAX_AUTH_COUNT", "403,EXCEED_MAX_ONE_DAY_AMOUNT",
            "403,INVALID_PASSWORD"
    })
    void handlesExplicitDecline(int status, String code) {
        respondWithError(status, code);
        assertThatThrownBy(this::confirm).isInstanceOf(TossOrderConfirmClient.DeclinedApproval.class)
                .hasMessage("토스 결제 승인이 거절되었습니다.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"DONE", "WAITING_FOR_DEPOSIT"})
    void inspectPaymentStatusReportsPaidForCompletedOrIssuedDeposit(String status) {
        server.expect(requestTo("https://api.tosspayments.com/v1/payments/fixture-key"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(RESPONSE.replace("DONE", status), MediaType.APPLICATION_JSON));
        assertThat(client.inspectPaymentStatus("fixture-key", "ORD-FIXTURE", 1000))
                .isEqualTo(TossOrderConfirmClient.LookupOutcome.PAID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ABORTED", "EXPIRED", "READY"})
    void inspectPaymentStatusReportsNotPaidForTerminalFailureOrUnconfirmedReady(String status) {
        server.expect(requestTo("https://api.tosspayments.com/v1/payments/fixture-key"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(RESPONSE.replace("DONE", status), MediaType.APPLICATION_JSON));
        assertThat(client.inspectPaymentStatus("fixture-key", "ORD-FIXTURE", 1000))
                .isEqualTo(TossOrderConfirmClient.LookupOutcome.NOT_PAID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NOT_FOUND_PAYMENT", "NOT_FOUND_PAYMENT_SESSION"})
    void inspectPaymentStatusReportsNotPaidFor404NotFound(String code) {
        server.expect(requestTo("https://api.tosspayments.com/v1/payments/fixture-key"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_JSON).body("{\"code\":\"" + code + "\"}"));
        assertThat(client.inspectPaymentStatus("fixture-key", "ORD-FIXTURE", 1000))
                .isEqualTo(TossOrderConfirmClient.LookupOutcome.NOT_PAID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"IN_PROGRESS", "CANCELED", "UNKNOWN_STATUS"})
    void inspectPaymentStatusKeepsAmbiguousOrCanceledStatusUncertain(String status) {
        server.expect(requestTo("https://api.tosspayments.com/v1/payments/fixture-key"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(RESPONSE.replace("DONE", status), MediaType.APPLICATION_JSON));
        assertThat(client.inspectPaymentStatus("fixture-key", "ORD-FIXTURE", 1000))
                .isEqualTo(TossOrderConfirmClient.LookupOutcome.UNCERTAIN);
    }

    private void respondWithError(int status, String code) {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.valueOf(status))
                        .contentType(MediaType.APPLICATION_JSON).body("{\"code\":\"" + code + "\"}"));
    }

    private void assertUncertain() {
        assertThatThrownBy(this::confirm).isInstanceOf(InvalidStateException.class)
                .hasMessageContaining("결제 승인 결과를 확인하지 못했습니다.");
    }

    private TossOrderConfirmClient.Approval confirm() {
        return client.confirmPayment("fixture-key", "ORD-FIXTURE", 1000);
    }
}
