package com.green.keyboard_project;

import com.green.keyboard_project.config.passwordless.PasswordlessClient;
import com.green.keyboard_project.config.passwordless.PasswordlessException;
import com.green.keyboard_project.config.passwordless.PasswordlessRegistration;
import com.green.keyboard_project.entity.SocialAccount;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.repository.SocialAccountRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.security.AuthCookieFactory;
import com.green.keyboard_project.security.JwtTokenProvider;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDateTime;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * AUTH-009 패스워드리스 등록 여부 조회·등록·해제 통합 테스트
 * 실제 서빙 API에는 요청하지 않고, PasswordlessClient를 가짜(Mock)로 바꿔 응답을 가정함
 */
@SpringBootTest
@Transactional
class PasswordlessRegistrationIntegrationTests {

    static final String URL = "/api/users/me/passwordless";
    static final String EMAIL = "pwless-member@example.com";

    @Autowired WebApplicationContext context;
    @Autowired UserRepository users;
    @Autowired SocialAccountRepository socialAccounts;
    @Autowired JwtTokenProvider jwtTokenProvider;
    @Autowired AuthCookieFactory cookieFactory;
    @MockitoBean PasswordlessClient client;

    MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class))
                .defaultRequest(CsrfTestSupport.withCsrf())
                .build();
    }

    // ===== 도우미 =====

    User createMember(String email) {
        User user = new User();
        user.setEmail(email);
        user.setPassword("encoded-password");
        user.setName("테스트 회원");
        user.setRole(User.RoleType.USER);
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        return users.saveAndFlush(user);
    }

    Cookie loginCookie(User user) {
        String token = jwtTokenProvider.createAccessToken(user.getUserId(), User.RoleType.USER);
        return new Cookie(cookieFactory.accessCookie(token).getName(), token);
    }

    // ===== 등록 여부 조회 =====

    @Test
    void statusReturnsRegisteredFlag() throws Exception {
        User member = createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willReturn(true);

        mvc.perform(get(URL).cookie(loginCookie(member)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.registered").value(true));
    }

    @Test
    void anonymousCannotUsePasswordlessSettings() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(post(URL)).andExpect(status().isUnauthorized());
        mvc.perform(delete(URL)).andExpect(status().isUnauthorized());
        verifyNoInteractions(client);
    }

    // ===== 등록 =====

    @Test
    void registerReturnsQrWhenNotRegistered() throws Exception {
        User member = createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willReturn(false);
        given(client.register(EMAIL)).willReturn(new PasswordlessRegistration(
                "data:image/png;base64,AAA", 180, "auth.example.com", "reg-key-1"));

        mvc.perform(post(URL).cookie(loginCookie(member)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.data.qr").value("data:image/png;base64,AAA"))
                .andExpect(jsonPath("$.data.expiresIn").value(180))
                .andExpect(jsonPath("$.data.serverUrl").value("auth.example.com"))
                .andExpect(jsonPath("$.data.registerKey").value("reg-key-1"));
    }

    @Test
    void registerIsRejectedWhenAlreadyRegistered() throws Exception {
        User member = createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willReturn(true);

        mvc.perform(post(URL).cookie(loginCookie(member)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false));
        verify(client, never()).register(anyString());
    }

    @Test
    void registerRequiresCsrfToken() throws Exception {
        User member = createMember(EMAIL);
        MockMvc withoutCsrf = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class))
                .build();

        withoutCsrf.perform(post(URL).cookie(loginCookie(member))).andExpect(status().isForbidden());
        verifyNoInteractions(client);
    }

    // ===== 해제 =====

    @Test
    void unregisterWithdrawsWhenRegistered() throws Exception {
        User member = createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willReturn(true);

        mvc.perform(delete(URL).cookie(loginCookie(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
        verify(client).withdraw(EMAIL);
    }

    @Test
    void unregisterIsRejectedWhenNotRegistered() throws Exception {
        User member = createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willReturn(false);

        mvc.perform(delete(URL).cookie(loginCookie(member)))
                .andExpect(status().isConflict());
        verify(client, never()).withdraw(anyString());
    }

    // ===== 사용할 수 없는 회원 =====

    @Test
    void kakaoMemberCannotUsePasswordless() throws Exception {
        User member = createMember("kakao-pwless@example.com");
        SocialAccount account = new SocialAccount();
        account.setUser(member);
        account.setProvider(SocialAccount.Provider.KAKAO);
        account.setProviderUserId("4099999999");
        account.setCreatedAt(LocalDateTime.now());
        socialAccounts.saveAndFlush(account);

        mvc.perform(get(URL).cookie(loginCookie(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("이메일 또는 비밀번호가 올바르지 않습니다."));
        mvc.perform(post(URL).cookie(loginCookie(member))).andExpect(status().isForbidden());
        mvc.perform(delete(URL).cookie(loginCookie(member))).andExpect(status().isForbidden());
        verifyNoInteractions(client);
    }

    @Test
    void adminCannotUsePasswordless() throws Exception {
        User admin = createMember("admin-pwless@example.com");
        admin.setRole(User.RoleType.ADMIN);
        users.saveAndFlush(admin);
        String token = jwtTokenProvider.createAccessToken(admin.getUserId(), User.RoleType.ADMIN);
        Cookie cookie = new Cookie(cookieFactory.accessCookie(token).getName(), token);

        mvc.perform(post(URL).cookie(cookie))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("이메일 또는 비밀번호가 올바르지 않습니다."));
        verifyNoInteractions(client);
    }

    @Test
    void deletedMemberCannotUsePasswordless() throws Exception {
        User member = createMember(EMAIL);
        Cookie cookie = loginCookie(member);
        member.setDeleted(true);
        member.setDeletedAt(LocalDateTime.now());
        users.saveAndFlush(member);

        mvc.perform(post(URL).cookie(cookie)).andExpect(status().isUnauthorized());
        verifyNoInteractions(client);
    }

    // ===== 서빙 API 실패 =====

    @Test
    void servingApiUnavailableReturns503WithFixedMessage() throws Exception {
        User member = createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willThrow(
                new PasswordlessException(PasswordlessException.Kind.UNAVAILABLE, "등록 여부 조회 실패: HttpTimeoutException"));

        mvc.perform(get(URL).cookie(loginCookie(member)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("잠시 후 다시 시도해 주세요."));
    }

    @Test
    void servingApiFailureReturns502WithoutDetail() throws Exception {
        User member = createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willReturn(false);
        given(client.register(EMAIL)).willThrow(
                new PasswordlessException(PasswordlessException.Kind.FAILED, "등록 요청 실패: code=999.9"));

        mvc.perform(post(URL).cookie(loginCookie(member)))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(containsString("999.9"))));
    }
}
