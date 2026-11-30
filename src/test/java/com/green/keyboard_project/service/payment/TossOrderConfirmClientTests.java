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

    @Test
    void doesNotRetryIfProviderSaysPaymentAlreadyProcessed() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON).body("{\"code\":\"ALREADY_PROCESSED_PAYMENT\"}"));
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

    @Test
    void handlesExplicitCardDecline() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON).body("{\"code\":\"REJECT_CARD_PAYMENT\"}"));
        assertThatThrownBy(this::confirm).isInstanceOf(InvalidStateException.class)
                .hasMessage("토스 결제 승인이 거절되었습니다.");
    }

    private void assertUncertain() {
        assertThatThrownBy(this::confirm).isInstanceOf(InvalidStateException.class)
                .hasMessageContaining("결제 승인 결과를 확인하지 못했습니다.");
    }

    private TossOrderConfirmClient.Approval confirm() {
        return client.confirmPayment("fixture-key", "ORD-FIXTURE", 1000);
    }
}
