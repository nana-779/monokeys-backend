package com.green.keyboard_project;

import com.green.keyboard_project.config.kakao.KakaoClient;
import com.green.keyboard_project.config.kakao.KakaoLoginException;
import com.green.keyboard_project.config.kakao.KakaoUser;
import com.green.keyboard_project.entity.SocialAccount;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.repository.SocialAccountRepository;
import com.green.keyboard_project.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * AUTH-007 카카오 소셜 로그인 통합 테스트
 * 실제 카카오 서버에는 요청하지 않고, KakaoClient를 가짜(Mock)로 바꿔 "카카오가 이런 회원 정보를 줬다"고 가정함
 */
@SpringBootTest
@Transactional
class KakaoLoginIntegrationTests {

    static final String FRONTEND = "http://localhost:3000/";
    static final String KAKAO_ID = "4012345678";
    static final String KAKAO_EMAIL = "kakao-user@example.com";

    @Autowired WebApplicationContext context;
    @Autowired UserRepository users;
    @Autowired SocialAccountRepository socialAccounts;
    @Autowired PasswordEncoder passwords;
    @MockitoBean KakaoClient kakaoClient;

    MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class))
                .defaultRequest(CsrfTestSupport.withCsrf())
                .build();
        given(kakaoClient.fetchUser("valid-code"))
                .willReturn(new KakaoUser(KAKAO_ID, KAKAO_EMAIL, true, "카카오닉네임"));
    }

    // ===== 도우미 =====

    // 카카오 로그인 시작 → state 쿠키 값 반환
    String startAndGetState() throws Exception {
        MockHttpServletResponse res = mvc.perform(get("/api/auth/kakao"))
                .andExpect(status().isFound())
                .andReturn().getResponse();
        return cookieValue(res, "kakao_oauth_state");
    }

    // 시작부터 콜백까지 한 번에 (정상 state 사용)
    MockHttpServletResponse kakaoLogin(String code) throws Exception {
        String state = startAndGetState();
        return mvc.perform(get("/api/auth/kakao/callback")
                        .param("code", code).param("state", state)
                        .cookie(new Cookie("kakao_oauth_state", state)))
                .andExpect(status().isFound())
                .andReturn().getResponse();
    }

    // 응답 Set-Cookie 중 만료되지 않은 인증 쿠키만 꺼냄
    Cookie[] authCookies(MockHttpServletResponse res) {
        return res.getHeaders("Set-Cookie").stream()
                .filter(v -> v.startsWith("access_token=") || v.startsWith("refresh_token="))
                .filter(v -> !v.contains("Max-Age=0"))
                .map(v -> v.split(";", 2)[0].split("=", 2))
                .map(pair -> new Cookie(pair[0], pair[1]))
                .toArray(Cookie[]::new);
    }

    static String cookieValue(MockHttpServletResponse res, String name) {
        return res.getHeaders("Set-Cookie").stream()
                .filter(v -> v.startsWith(name + "="))
                .findFirst().orElseThrow()
                .split(";", 2)[0].split("=", 2)[1];
    }

    // 이메일·비밀번호로 가입한 일반 회원을 DB에 바로 만듦
    User createPasswordMember(String email) {
        User user = new User();
        user.setEmail(email);
        user.setPassword(passwords.encode("Keyboard123"));
        user.setName("일반 회원");
        user.setRole(User.RoleType.USER);
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        return users.saveAndFlush(user);
    }

    // ===== 로그인 시작 =====

    @Test
    void startRedirectsToKakaoWithStateCookie() throws Exception {
        MockHttpServletResponse res = mvc.perform(get("/api/auth/kakao"))
                .andExpect(status().isFound())
                .andReturn().getResponse();

        var query = UriComponentsBuilder.fromUriString(res.getRedirectedUrl()).build().getQueryParams();
        assertThat(res.getRedirectedUrl()).startsWith("https://kauth.kakao.com/oauth/authorize");
        assertThat(query.getFirst("client_id")).isEqualTo("test-client-id");
        assertThat(query.getFirst("response_type")).isEqualTo("code");

        // 카카오로 보낸 state와 쿠키에 저장한 state가 같아야 함
        String state = cookieValue(res, "kakao_oauth_state");
        assertThat(query.getFirst("state")).isEqualTo(state);
        String stateCookie = res.getHeaders("Set-Cookie").stream()
                .filter(v -> v.startsWith("kakao_oauth_state=")).findFirst().orElseThrow();
        assertThat(stateCookie).contains("HttpOnly", "Path=/api/auth/kakao", "Max-Age=300");
    }

    // ===== 콜백: 가입·로그인 =====

    @Test
    void newKakaoUserIsSignedUpAndLoggedIn() throws Exception {
        MockHttpServletResponse res = kakaoLogin("valid-code");

        assertThat(res.getRedirectedUrl()).isEqualTo(FRONTEND);
        Cookie[] cookies = authCookies(res);
        assertThat(cookies).hasSize(2);

        // 비밀번호 없는 회원 + 카카오 연결 정보가 함께 저장됨
        User user = users.findByEmail(KAKAO_EMAIL).orElseThrow();
        assertThat(user.getPassword()).isNull();
        assertThat(user.getName()).isEqualTo("카카오닉네임");
        SocialAccount social = socialAccounts
                .findByProviderAndProviderUserId(SocialAccount.Provider.KAKAO, KAKAO_ID).orElseThrow();
        assertThat(social.getUser().getUserId()).isEqualTo(user.getUserId());

        // 발급된 쿠키로 로그인 상태 확인, 비밀번호 회원 아님
        mvc.perform(get("/api/auth/me").cookie(cookies))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user.email").value(KAKAO_EMAIL))
                .andExpect(jsonPath("$.data.user.hasPassword").value(false));
    }

    @Test
    void returningKakaoUserLogsInWithoutNewSignup() throws Exception {
        kakaoLogin("valid-code");
        long userCount = users.count();

        MockHttpServletResponse res = kakaoLogin("valid-code");

        assertThat(res.getRedirectedUrl()).isEqualTo(FRONTEND);
        assertThat(authCookies(res)).hasSize(2);
        assertThat(users.count()).isEqualTo(userCount);
        assertThat(socialAccounts.count()).isEqualTo(1);
    }

    @Test
    void sameEmailPasswordMemberBlocksKakaoSignup() throws Exception {
        createPasswordMember(KAKAO_EMAIL);

        MockHttpServletResponse res = kakaoLogin("valid-code");

        assertThat(res.getRedirectedUrl()).isEqualTo(FRONTEND + "?login_error=email_exists");
        assertThat(authCookies(res)).isEmpty();
        assertThat(socialAccounts.count()).isZero();
    }

    @Test
    void unverifiedKakaoEmailIsNotSignedUp() throws Exception {
        given(kakaoClient.fetchUser("unverified-code"))
                .willReturn(new KakaoUser("4099999999", "someone-else@example.com", false, "미인증"));

        MockHttpServletResponse res = kakaoLogin("unverified-code");

        assertThat(res.getRedirectedUrl()).isEqualTo(FRONTEND + "?login_error=kakao_failed");
        assertThat(authCookies(res)).isEmpty();
        assertThat(users.findByEmail("someone-else@example.com")).isEmpty();
        assertThat(socialAccounts.count()).isZero();
    }

    // ===== 콜백: 거절 =====

    @Test
    void stateMismatchIsRejectedBeforeCallingKakao() throws Exception {
        String state = startAndGetState();

        MockHttpServletResponse res = mvc.perform(get("/api/auth/kakao/callback")
                        .param("code", "valid-code").param("state", "forged-state")
                        .cookie(new Cookie("kakao_oauth_state", state)))
                .andExpect(status().isFound())
                .andReturn().getResponse();

        assertThat(res.getRedirectedUrl()).isEqualTo(FRONTEND + "?login_error=kakao_failed");
        assertThat(authCookies(res)).isEmpty();
        verify(kakaoClient, never()).fetchUser(anyString());
    }

    @Test
    void missingStateCookieIsRejected() throws Exception {
        MockHttpServletResponse res = mvc.perform(get("/api/auth/kakao/callback")
                        .param("code", "valid-code").param("state", "any-state"))
                .andExpect(status().isFound())
                .andReturn().getResponse();

        assertThat(res.getRedirectedUrl()).isEqualTo(FRONTEND + "?login_error=kakao_failed");
        verify(kakaoClient, never()).fetchUser(anyString());
    }

    @Test
    void cancelledConsentIsRejected() throws Exception {
        String state = startAndGetState();

        MockHttpServletResponse res = mvc.perform(get("/api/auth/kakao/callback")
                        .param("error", "access_denied").param("state", state)
                        .cookie(new Cookie("kakao_oauth_state", state)))
                .andExpect(status().isFound())
                .andReturn().getResponse();

        assertThat(res.getRedirectedUrl()).isEqualTo(FRONTEND + "?login_error=kakao_failed");
        verify(kakaoClient, never()).fetchUser(anyString());
    }

    @Test
    void kakaoCommunicationFailureIsRejected() throws Exception {
        given(kakaoClient.fetchUser("expired-code")).willThrow(new KakaoLoginException("카카오 토큰 발급 실패"));

        MockHttpServletResponse res = kakaoLogin("expired-code");

        assertThat(res.getRedirectedUrl()).isEqualTo(FRONTEND + "?login_error=kakao_failed");
        assertThat(users.findByEmail(KAKAO_EMAIL)).isEmpty();
    }

    @Test
    void stateCookieIsExpiredAfterCallback() throws Exception {
        MockHttpServletResponse res = kakaoLogin("valid-code");

        List<String> stateCookies = res.getHeaders("Set-Cookie").stream()
                .filter(v -> v.startsWith("kakao_oauth_state=")).toList();
        assertThat(stateCookies).hasSize(1).allMatch(v -> v.contains("Max-Age=0"));
    }

    // ===== 일반 로그인 =====

    @Test
    void passwordLoginWithKakaoMemberEmailFails() throws Exception {
        kakaoLogin("valid-code");

        mvc.perform(post("/api/auth/login").contentType("application/json")
                        .content("{\"email\":\"" + KAKAO_EMAIL + "\",\"password\":\"Keyboard123\"}"))
                .andExpect(status().isUnauthorized());
    }

    // ===== 카카오 회원 탈퇴 =====

    @Test
    void kakaoMemberWithdrawsAndUnlinks() throws Exception {
        Cookie[] cookies = authCookies(kakaoLogin("valid-code"));
        int userId = users.findByEmail(KAKAO_EMAIL).orElseThrow().getUserId();

        MockHttpServletResponse res = mvc.perform(delete("/api/users/me/social").cookie(cookies)
                        .contentType("application/json").content("{\"agreed\":true}"))
                .andExpect(status().isOk())
                .andReturn().getResponse();

        assertThat(res.getHeaders("Set-Cookie")).hasSize(2).allMatch(v -> v.contains("Max-Age=0"));
        assertThat(users.findById(userId).orElseThrow().isDeleted()).isTrue();
        assertThat(socialAccounts.count()).isZero();
        verify(kakaoClient).unlink(KAKAO_ID);
        mvc.perform(get("/api/auth/me").cookie(cookies)).andExpect(status().isUnauthorized());

        // 같은 카카오 계정으로 다시 로그인하면 새 회원으로 가입됨
        kakaoLogin("valid-code");
        int newUserId = users.findByEmail(KAKAO_EMAIL).orElseThrow().getUserId();
        assertThat(newUserId).isNotEqualTo(userId);
    }

    @Test
    void withdrawalRequiresAgreement() throws Exception {
        Cookie[] cookies = authCookies(kakaoLogin("valid-code"));

        mvc.perform(delete("/api/users/me/social").cookie(cookies)
                        .contentType("application/json").content("{\"agreed\":false}"))
                .andExpect(status().isBadRequest());

        assertThat(users.findByEmail(KAKAO_EMAIL).orElseThrow().isDeleted()).isFalse();
    }

    @Test
    void passwordMemberCannotUseSocialWithdrawal() throws Exception {
        createPasswordMember("password-member@example.com");
        MockHttpServletResponse login = mvc.perform(post("/api/auth/login").contentType("application/json")
                        .content("{\"email\":\"password-member@example.com\",\"password\":\"Keyboard123\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse();

        mvc.perform(delete("/api/users/me/social").cookie(authCookies(login))
                        .contentType("application/json").content("{\"agreed\":true}"))
                .andExpect(status().isForbidden());

        assertThat(users.findByEmail("password-member@example.com").orElseThrow().isDeleted()).isFalse();
    }

    @Test
    void unlinkFailureStillCompletesWithdrawal() throws Exception {
        Cookie[] cookies = authCookies(kakaoLogin("valid-code"));
        int userId = users.findByEmail(KAKAO_EMAIL).orElseThrow().getUserId();
        willThrow(new KakaoLoginException("카카오 연결 끊기 실패")).given(kakaoClient).unlink(KAKAO_ID);

        mvc.perform(delete("/api/users/me/social").cookie(cookies)
                        .contentType("application/json").content("{\"agreed\":true}"))
                .andExpect(status().isOk());

        assertThat(users.findById(userId).orElseThrow().isDeleted()).isTrue();
    }
}
