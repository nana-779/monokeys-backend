package com.green.keyboard_project;

import com.green.keyboard_project.entity.AccessTokenBlacklist;
import com.green.keyboard_project.repository.AccessTokenBlacklistRepository;
import com.green.keyboard_project.security.AuthCookieFactory;
import com.green.keyboard_project.security.TokenHasher;
import com.green.keyboard_project.service.AccessTokenBlacklistService;
import com.green.keyboard_project.service.email.ResendEmailService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Access Token 블랙리스트: 등록(로그아웃·탈퇴·비밀번호 변경) → 요청마다 확인 → 만료 행 정리 */
@SpringBootTest
@Transactional
class AccessTokenBlacklistIntegrationTests {

    @Autowired WebApplicationContext context;
    @Autowired AccessTokenBlacklistRepository blacklist;
    @MockitoSpyBean AccessTokenBlacklistService blacklistService; // 평소엔 진짜로 동작, fail-closed 테스트에서만 에러를 내게 바꿈
    @MockitoBean ResendEmailService mail;
    MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(context.getBean(FilterChainProxy.class)).defaultRequest(CsrfTestSupport.withCsrf()).build();
        given(mail.isConfigured()).willReturn(true);
    }

    // 로그아웃하면 그 Access Token이 등록되고, 같은 토큰으로 다시 요청하면 401
    @Test
    void logoutBlacklistsAccessTokenAndRejectsReuse() throws Exception {
        signup("bl-logout@example.com");
        Cookie[] cookies = login("bl-logout@example.com");
        mvc.perform(get("/api/auth/me").cookie(cookies)).andExpect(status().isOk());

        mvc.perform(post("/api/auth/logout").cookie(cookies)).andExpect(status().isNoContent());

        assertThat(blacklist.existsByToken(TokenHasher.sha256(accessToken(cookies)))).isTrue();
        mvc.perform(get("/api/auth/me").cookie(cookies)).andExpect(status().isUnauthorized());
    }

    // 로그아웃을 두 번 해도 한 줄만 저장 (중복 저장 안 함)
    @Test
    void logoutTwiceStoresOnlyOneRow() throws Exception {
        signup("bl-twice@example.com");
        Cookie[] cookies = login("bl-twice@example.com");

        mvc.perform(post("/api/auth/logout").cookie(cookies)).andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/logout").cookie(cookies)).andExpect(status().isNoContent());

        assertThat(blacklist.count()).isEqualTo(1);
    }

    // 가짜 토큰·Refresh Token·토큰 없음은 등록하지 않음 (아무 값이나 보내 테이블을 부풀릴 수 없음)
    @Test
    void forgedRefreshOrMissingTokenIsNotStored() throws Exception {
        signup("bl-forged@example.com");
        Cookie[] cookies = login("bl-forged@example.com");
        String refreshToken = cookie(cookies, AuthCookieFactory.REFRESH_COOKIE);

        mvc.perform(post("/api/auth/logout").cookie(new Cookie(AuthCookieFactory.ACCESS_COOKIE, "invalid.jwt.value")))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/logout").cookie(new Cookie(AuthCookieFactory.ACCESS_COOKIE, refreshToken)))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/logout")).andExpect(status().isNoContent());

        assertThat(blacklist.count()).isZero();
    }

    // 비밀번호 변경에 성공하면 지금 쓰던 Access Token은 바로 401
    @Test
    void passwordChangeBlacklistsCurrentAccessToken() throws Exception {
        signup("bl-password@example.com");
        Cookie[] cookies = login("bl-password@example.com");

        mvc.perform(patch("/api/users/me/password").cookie(cookies).contentType("application/json")
                        .content("{\"currentPassword\":\"Keyboard123\",\"newPassword\":\"Keyboard456\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/auth/me").cookie(cookies)).andExpect(status().isUnauthorized());
    }

    // 회원탈퇴에 성공하면 등록, 비밀번호가 틀려 실패하면 등록하지 않음
    @Test
    void withdrawalBlacklistsOnlyAfterSuccess() throws Exception {
        signup("bl-withdraw@example.com");
        Cookie[] cookies = login("bl-withdraw@example.com");
        String hash = TokenHasher.sha256(accessToken(cookies));

        mvc.perform(delete("/api/users/me").cookie(cookies).contentType("application/json")
                        .content("{\"password\":\"Wrong1234\"}"))
                .andExpect(status().is4xxClientError());
        assertThat(blacklist.existsByToken(hash)).isFalse();
        mvc.perform(get("/api/auth/me").cookie(cookies)).andExpect(status().isOk());

        mvc.perform(delete("/api/users/me").cookie(cookies).contentType("application/json")
                        .content("{\"password\":\"Keyboard123\"}"))
                .andExpect(status().isOk());
        assertThat(blacklist.existsByToken(hash)).isTrue();
    }

    // 탈퇴 중 블랙리스트 등록이 실패하면 탈퇴 전체가 롤백되고 에러로 응답 (쿠키도 그대로)
    @Test
    void blacklistFailureRollsBackWithdrawal() throws Exception {
        signup("bl-withdraw-fail@example.com");
        Cookie[] cookies = login("bl-withdraw-fail@example.com");
        willThrow(new DataAccessResourceFailureException("DB 연결 끊김"))
                .given(blacklistService).add(anyString());
        // 테스트 트랜잭션은 원래 끝나면 롤백된다. 일부러 "커밋"으로 바꿔서,
        // 탈퇴 쪽이 롤백 표시를 남겼을 때만 커밋이 거부되는지 확인한다.
        TestTransaction.flagForCommit();

        var res = mvc.perform(delete("/api/users/me").cookie(cookies).contentType("application/json")
                        .content("{\"password\":\"Keyboard123\"}"))
                .andExpect(status().is5xxServerError()).andReturn().getResponse();

        assertThat(res.getHeaders("Set-Cookie")).isEmpty();
        assertThatThrownBy(TestTransaction::end).isInstanceOf(UnexpectedRollbackException.class);
    }

    // 비밀번호 변경 중 블랙리스트 등록이 실패하면 비밀번호 변경 전체가 롤백되고 에러로 응답
    @Test
    void blacklistFailureRollsBackPasswordChange() throws Exception {
        signup("bl-password-fail@example.com");
        Cookie[] cookies = login("bl-password-fail@example.com");
        willThrow(new DataAccessResourceFailureException("DB 연결 끊김"))
                .given(blacklistService).add(anyString());
        TestTransaction.flagForCommit();

        var res = mvc.perform(patch("/api/users/me/password").cookie(cookies).contentType("application/json")
                        .content("{\"currentPassword\":\"Keyboard123\",\"newPassword\":\"Keyboard456\"}"))
                .andExpect(status().is5xxServerError()).andReturn().getResponse();

        assertThat(res.getHeaders("Set-Cookie")).isEmpty();
        assertThatThrownBy(TestTransaction::end).isInstanceOf(UnexpectedRollbackException.class);
    }

    // 블랙리스트 확인 중 DB 오류가 나면 통과시키지 않음 (fail-closed)
    @Test
    void blacklistLookupFailureRejectsRequest() throws Exception {
        signup("bl-failclosed@example.com");
        Cookie[] cookies = login("bl-failclosed@example.com");
        willThrow(new DataAccessResourceFailureException("DB 연결 끊김"))
                .given(blacklistService).isBlacklisted(anyString());

        mvc.perform(get("/api/auth/me").cookie(cookies)).andExpect(status().isUnauthorized());
    }

    // 정리 작업은 만료 시각이 지난 행만 지움
    @Test
    void deleteExpiredRemovesOnlyExpiredRows() {
        blacklist.save(entry("a".repeat(64), LocalDateTime.now().minusMinutes(1)));
        blacklist.save(entry("b".repeat(64), LocalDateTime.now().plusMinutes(30)));

        blacklistService.deleteExpired();

        assertThat(blacklist.existsByToken("a".repeat(64))).isFalse();
        assertThat(blacklist.existsByToken("b".repeat(64))).isTrue();
    }

    private AccessTokenBlacklist entry(String hash, LocalDateTime expiresAt) {
        AccessTokenBlacklist e = new AccessTokenBlacklist();
        e.setToken(hash);
        e.setExpirationDatetime(expiresAt);
        return e;
    }

    private String accessToken(Cookie[] cookies) {
        return cookie(cookies, AuthCookieFactory.ACCESS_COOKIE);
    }

    private String cookie(Cookie[] cookies, String name) {
        return Arrays.stream(cookies).filter(c -> c.getName().equals(name)).findFirst().orElseThrow().getValue();
    }

    // ---- 회원가입·로그인 도우미 (AuthCookieIntegrationTests와 같은 방식) ----

    private void signup(String email) throws Exception {
        String verificationToken = issueSignupToken(email);
        mvc.perform(post("/api/users/signup").contentType("application/json").content("""
                {"email":"%s","password":"Keyboard123","name":"테스트 회원","phoneNumber":"01012345678",
                 "verificationToken":"%s",
                 "defaultAddress":{"zonecode":"04524","roadAddress":"서울 세종대로","detailAddress":"101호"},
                 "termsConsent":{"serviceTerms":true,"privacyPolicy":true}}
                """.formatted(email, verificationToken))).andExpect(status().isCreated());
    }

    private String issueSignupToken(String email) throws Exception {
        var code = new AtomicReference<String>();
        given(mail.sendVerificationCode(eq(email), anyString())).willAnswer(call -> {
            code.set(call.getArgument(1));
            return "mock-delivery";
        });
        var mapper = JsonMapper.builder().build();
        var sent = mvc.perform(post("/api/auth/email/send").contentType("application/json")
                        .content("{\"email\":\"%s\"}".formatted(email)))
                .andExpect(status().isOk()).andReturn();
        String challenge = mapper.readTree(sent.getResponse().getContentAsString())
                .path("data").path("challengeId").stringValue();
        var verified = mvc.perform(post("/api/auth/email/verify").contentType("application/json")
                        .content("{\"email\":\"%s\",\"challengeId\":\"%s\",\"code\":\"%s\"}"
                                .formatted(email, challenge, code.get())))
                .andExpect(status().isOk()).andReturn();
        return mapper.readTree(verified.getResponse().getContentAsString())
                .path("data").path("verificationToken").stringValue();
    }

    private Cookie[] login(String email) throws Exception {
        var res = mvc.perform(post("/api/auth/login").contentType("application/json")
                        .content("{\"email\":\"" + email + "\",\"password\":\"Keyboard123\"}"))
                .andExpect(status().isOk()).andReturn().getResponse();
        return res.getHeaders("Set-Cookie").stream().map(v -> {
            var pair = v.split(";", 2)[0].split("=", 2);
            return new Cookie(pair[0], pair[1]);
        }).toArray(Cookie[]::new);
    }
}
