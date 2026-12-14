package com.green.keyboard_project.config.passwordless;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

// 실제 서빙 API에는 요청하지 않고, 테스트 안에서 가짜 응답을 돌려줌
class PasswordlessClientTests {

    private static final String BASE = "http://passwordless.test";
    private static final String EMAIL = "member@test.com";
    private MockRestServiceServer mockServer;
    private PasswordlessClient client;

    @BeforeEach
    void setUp() {
        var builder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(builder).build();
        client = new PasswordlessClient(new PasswordlessProperties(BASE), builder);
    }

    private static String ok(String data) {
        return "{\"result\":true,\"msg\":\"ok\",\"code\":\"000.0\",\"data\":" + data + "}";
    }

    @Test
    void statusAddsPrefixAndEncodesSpecialCharacters() {
        mockServer.expect(method(HttpMethod.GET))
                .andExpect(request -> {
                    assertThat(request.getURI().getPath()).isEqualTo("/api/passwordless/status");
                    // '+'가 공백으로 바뀌지 않도록 %2B로 인코딩되어야 함
                    assertThat(request.getURI().getRawQuery()).isEqualTo("userId=monokeys_a%2Bb%40test.com");
                })
                .andRespond(withSuccess(ok("{\"exist\":true}"), MediaType.APPLICATION_JSON));

        assertThat(client.isRegistered("a+b@test.com")).isTrue();
        mockServer.verify();
    }

    @Test
    void registerReturnsQrAndTerms() {
        mockServer.expect(requestTo(BASE + "/api/passwordless/register?userId=monokeys_member%40test.com"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(ok("{\"qr\":\"data:image/png;base64,AAA\",\"terms\":180,"
                                + "\"serverUrl\":\"auth.example.com\",\"registerKey\":\"reg-key-1\"}"),
                        MediaType.APPLICATION_JSON));

        PasswordlessRegistration registration = client.register(EMAIL);

        assertThat(registration.qr()).isEqualTo("data:image/png;base64,AAA");
        assertThat(registration.terms()).isEqualTo(180);
        assertThat(registration.serverUrl()).isEqualTo("auth.example.com");
        assertThat(registration.registerKey()).isEqualTo("reg-key-1");
        assertThat(registration.toString()).doesNotContain("reg-key-1");
        mockServer.verify();
    }

    @Test
    void requestLoginSendsIpAndReturnsTicket() {
        mockServer.expect(requestTo(BASE + "/api/passwordless/login-trigger?userId=monokeys_member%40test.com&ip=10.0.0.1"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(ok("{\"term\":60,\"servicePassword\":\"123456\",\"sessionId\":\"s-1\"}"),
                        MediaType.APPLICATION_JSON));

        PasswordlessLoginTicket ticket = client.requestLogin(EMAIL, "10.0.0.1");

        assertThat(ticket.sessionId()).isEqualTo("s-1");
        assertThat(ticket.term()).isEqualTo(60);
        assertThat(ticket.servicePassword()).isEqualTo("123456");
        assertThat(ticket.toString()).doesNotContain("s-1");
        mockServer.verify();
    }

    @Test
    void checkResultUsesOnlyAuthValue() {
        String url = BASE + "/api/passwordless/result?userId=monokeys_member%40test.com&sessionId=s-1";
        mockServer.expect(requestTo(url)).andRespond(withSuccess(
                ok("{\"auth\":\"Y\",\"hash\":\"h\"}"), MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo(url)).andRespond(withSuccess(
                ok("{\"auth\":\"W\",\"hash\":\"h\"}"), MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo(url)).andRespond(withSuccess(
                ok("{\"auth\":\"C\",\"hash\":\"h\"}"), MediaType.APPLICATION_JSON));

        assertThat(client.checkResult(EMAIL, "s-1")).isEqualTo(PasswordlessAuthResult.APPROVED);
        // hash가 있어도 W는 대기 중
        assertThat(client.checkResult(EMAIL, "s-1")).isEqualTo(PasswordlessAuthResult.PENDING);
        assertThat(client.checkResult(EMAIL, "s-1")).isEqualTo(PasswordlessAuthResult.CANCELLED);
        mockServer.verify();
    }

    @Test
    void checkResultTreatsCode0001AsExpired() {
        mockServer.expect(method(HttpMethod.GET)).andRespond(withSuccess(
                "{\"result\":false,\"msg\":\"no transaction error\",\"code\":\"000.1\",\"data\":null}",
                MediaType.APPLICATION_JSON));

        assertThat(client.checkResult(EMAIL, "s-1")).isEqualTo(PasswordlessAuthResult.EXPIRED);
    }

    @Test
    void failedResponseThrowsWithoutRawMessage() {
        mockServer.expect(method(HttpMethod.GET)).andRespond(withSuccess(
                "{\"result\":false,\"msg\":\"secret detail\",\"code\":\"999.9\",\"data\":null}",
                MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.isRegistered(EMAIL))
                .isInstanceOf(PasswordlessException.class)
                .satisfies(e -> {
                    assertThat(((PasswordlessException) e).getKind()).isEqualTo(PasswordlessException.Kind.FAILED);
                    assertThat(e.getMessage()).contains("999.9").doesNotContain("secret detail");
                });
    }

    @Test
    void httpErrorIsFailed() {
        mockServer.expect(method(HttpMethod.POST)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> client.withdraw(EMAIL))
                .isInstanceOf(PasswordlessException.class)
                .extracting(e -> ((PasswordlessException) e).getKind())
                .isEqualTo(PasswordlessException.Kind.FAILED);
    }

    @Test
    void connectionFailureIsUnavailable() {
        mockServer.expect(method(HttpMethod.POST)).andRespond(withException(new SocketTimeoutException("timeout")));

        assertThatThrownBy(() -> client.cancel(EMAIL, "s-1"))
                .isInstanceOf(PasswordlessException.class)
                .extracting(e -> ((PasswordlessException) e).getKind())
                .isEqualTo(PasswordlessException.Kind.UNAVAILABLE);
    }

    @Test
    void missingBaseUrlIsUnavailableWithoutRequest() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var notConfigured = new PasswordlessClient(new PasswordlessProperties(""), builder);

        assertThatThrownBy(() -> notConfigured.isRegistered(EMAIL))
                .isInstanceOf(PasswordlessException.class)
                .extracting(e -> ((PasswordlessException) e).getKind())
                .isEqualTo(PasswordlessException.Kind.UNAVAILABLE);
        server.verify();   // 요청이 하나도 나가지 않았는지 확인
    }

    @Test
    void cancelAndWithdrawSucceed() {
        mockServer.expect(requestTo(BASE + "/api/passwordless/cancel?userId=monokeys_member%40test.com&sessionId=s-1"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(ok("{}"), MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo(BASE + "/api/passwordless/withdrawal?userId=monokeys_member%40test.com"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(ok("{}"), MediaType.APPLICATION_JSON));

        assertThatCode(() -> {
            client.cancel(EMAIL, "s-1");
            client.withdraw(EMAIL);
        }).doesNotThrowAnyException();
        mockServer.verify();
    }
}
