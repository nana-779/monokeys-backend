package com.green.keyboard_project;

import com.green.keyboard_project.config.passwordless.PasswordlessClient;
import com.green.keyboard_project.config.passwordless.PasswordlessException;
import com.green.keyboard_project.config.passwordless.PasswordlessLoginTicket;
import com.green.keyboard_project.entity.SocialAccount;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.repository.SocialAccountRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.service.LoginAttemptService;
import com.green.keyboard_project.service.passwordless.PasswordlessLoginStore;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * AUTH-009 패스워드리스 로그인 요청 통합 테스트
 * 실제 서빙 API에는 요청하지 않고, PasswordlessClient를 가짜(Mock)로 바꿔 응답을 가정함
 */
@SpringBootTest
@Transactional
class PasswordlessLoginIntegrationTests {

    static final String URL = "/api/auth/passwordless/login";
    static final String EMAIL = "pwless-login@example.com";
    static final String UNKNOWN_EMAIL = "pwless-nobody@example.com";
    static final String LOGIN_FAILED = "이메일 또는 비밀번호가 올바르지 않습니다.";
    static final String CLIENT_IP = "127.0.0.1"; // MockMvc 요청의 연결 IP

    @Autowired WebApplicationContext context;
    @Autowired UserRepository users;
    @Autowired SocialAccountRepository socialAccounts;
    @Autowired PasswordlessLoginStore loginStore;
    @Autowired LoginAttemptService loginAttempts;
    @MockitoBean PasswordlessClient client;

    MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class))
                .defaultRequest(CsrfTestSupport.withCsrf())
                .build();
        resetAttempts();
    }

    // 실패 횟수·요청 시각 기록은 서버 메모리(싱글톤)에 남으므로 다른 테스트에 영향이 없게 지움
    @AfterEach
    void resetAttempts() {
        List.of(EMAIL, UNKNOWN_EMAIL, "kakao-pwless-login@example.com", "admin-pwless-login@example.com")
                .forEach(email -> {
                    loginAttempts.reset(email);
                    loginStore.releaseRequest(email);
                });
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

    ResultActions requestLogin(MockMvc target, String email) throws Exception {
        return target.perform(post(URL)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\"}"));
    }

    ResultActions requestLogin(String email) throws Exception {
        return requestLogin(mvc, email);
    }

    // ===== 로그인 요청 성공 =====

    @Test
    void registeredMemberGetsPendingTokenWithoutLoginCookie() throws Exception {
        createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willReturn(true);
        given(client.requestLogin(EMAIL, CLIENT_IP)).willReturn(new PasswordlessLoginTicket("session-abc", 60, "42"));

        String body = requestLogin(EMAIL)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.servicePassword").value("42"))
                .andExpect(jsonPath("$.data.expiresIn").value(60))
                // 서빙 API 세션 ID는 화면에 보내지 않음
                .andExpect(content().string(not(containsString("session-abc"))))
                .andReturn().getResponse().getContentAsString();

        String pendingToken = JsonPath.read(body, "$.data.pendingToken");
        assertThat(pendingToken).hasSize(43);
        // 대기 토큰으로 서버에 저장된 세션 ID를 찾을 수 있음
        assertThat(loginStore.find(pendingToken))
                .hasValueSatisfying(pending -> assertThat(pending.sessionId()).isEqualTo("session-abc"));
    }

    @Test
    void expiresInIsCappedToStoreLimit() throws Exception {
        createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willReturn(true);
        given(client.requestLogin(EMAIL, CLIENT_IP)).willReturn(new PasswordlessLoginTicket("session-long", 3600, "42"));

        requestLogin(EMAIL)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.expiresIn").value(180));
    }

    // ===== 같은 이메일 요청 간격 (30초) =====

    @Test
    void sameEmailCannotRequestAgainWithinInterval() throws Exception {
        createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willReturn(true);
        given(client.requestLogin(EMAIL, CLIENT_IP)).willReturn(new PasswordlessLoginTicket("session-1", 60, "11"));

        requestLogin(EMAIL).andExpect(status().isOk());
        requestLogin(EMAIL)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.message").value("잠시 후 다시 시도해 주세요."));
        // 승인 알림(로그인 요청)은 한 번만 감
        verify(client, times(1)).requestLogin(anyString(), anyString());
    }

    // ===== 요청 검사 =====

    @Test
    void requestLoginRequiresCsrfToken() throws Exception {
        createMember(EMAIL);
        MockMvc withoutCsrf = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class))
                .build();

        requestLogin(withoutCsrf, EMAIL).andExpect(status().isForbidden());
        verifyNoInteractions(client);
    }

    @Test
    void invalidEmailIsRejectedBeforeCallingServingApi() throws Exception {
        requestLogin("not-an-email").andExpect(status().isBadRequest());
        verifyNoInteractions(client);
    }

    // ===== 쓸 수 없는 경우: 모두 일반 로그인 실패와 같은 401 문구 =====

    @Test
    void notRegisteredMemberGetsLoginFailedMessage() throws Exception {
        createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willReturn(false);

        requestLogin(EMAIL)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(LOGIN_FAILED));
        verify(client, never()).requestLogin(anyString(), anyString());
    }

    @Test
    void unknownEmailGetsSameMessageAfterSameStatusCheck() throws Exception {
        requestLogin(UNKNOWN_EMAIL)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(LOGIN_FAILED));
        // 가입 안 된 이메일도 등록 여부를 똑같이 물어봄 (응답 시간으로 가입 여부가 드러나지 않게)
        verify(client).isRegistered(UNKNOWN_EMAIL);
        verify(client, never()).requestLogin(anyString(), anyString());
    }

    @Test
    void kakaoMemberCannotRequestLogin() throws Exception {
        String email = "kakao-pwless-login@example.com";
        User member = createMember(email);
        SocialAccount account = new SocialAccount();
        account.setUser(member);
        account.setProvider(SocialAccount.Provider.KAKAO);
        account.setProviderUserId("4099999998");
        account.setCreatedAt(LocalDateTime.now());
        socialAccounts.saveAndFlush(account);
        given(client.isRegistered(email)).willReturn(true);

        requestLogin(email)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(LOGIN_FAILED));
        verify(client, never()).requestLogin(anyString(), anyString());
    }

    @Test
    void adminCannotRequestLogin() throws Exception {
        String email = "admin-pwless-login@example.com";
        User admin = createMember(email);
        admin.setRole(User.RoleType.ADMIN);
        users.saveAndFlush(admin);
        given(client.isRegistered(email)).willReturn(true);

        requestLogin(email)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(LOGIN_FAILED));
        verify(client, never()).requestLogin(anyString(), anyString());
    }

    @Test
    void deletedMemberCannotRequestLogin() throws Exception {
        User member = createMember(EMAIL);
        member.setDeleted(true);
        member.setDeletedAt(LocalDateTime.now());
        users.saveAndFlush(member);
        // 탈퇴할 때 서빙 API 해제가 실패해 등록 기록이 남아 있는 경우도 막음
        given(client.isRegistered(EMAIL)).willReturn(true);

        requestLogin(EMAIL)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(LOGIN_FAILED));
        verify(client, never()).requestLogin(anyString(), anyString());
    }

    // ===== 일반 로그인 잠금과의 관계 =====

    @Test
    void failuresDoNotLockPasswordLogin() throws Exception {
        for (int i = 0; i <= LoginAttemptService.MAX_FAILURES; i++) {
            requestLogin(UNKNOWN_EMAIL).andExpect(status().isUnauthorized());
        }
        // 패스워드리스 실패는 세지 않으므로 비밀번호 로그인은 잠기지 않음
        assertThatCode(() -> loginAttempts.checkNotLocked(UNKNOWN_EMAIL)).doesNotThrowAnyException();
    }

    @Test
    void emailLockedByPasswordFailuresIsRejected() throws Exception {
        createMember(EMAIL);
        for (int i = 0; i < LoginAttemptService.MAX_FAILURES; i++) {
            loginAttempts.recordFailure(EMAIL);
        }

        requestLogin(EMAIL)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.message").value(LoginAttemptService.LOCKED_MESSAGE));
        verifyNoInteractions(client);
    }

    // ===== 서빙 API 실패 =====

    @Test
    void servingApiUnavailableReturns503WithFixedMessage() throws Exception {
        createMember(EMAIL);
        given(client.isRegistered(EMAIL)).willReturn(true);
        given(client.requestLogin(EMAIL, CLIENT_IP)).willThrow(
                new PasswordlessException(PasswordlessException.Kind.UNAVAILABLE, "로그인 요청 실패: HttpTimeoutException"));

        requestLogin(EMAIL)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("잠시 후 다시 시도해 주세요."));
        // 실패한 요청은 30초 제한에 걸리지 않아 바로 다시 시도할 수 있음 (429가 아니라 다시 서빙 API 호출)
        requestLogin(EMAIL).andExpect(status().isServiceUnavailable());
        verify(client, times(2)).requestLogin(EMAIL, CLIENT_IP);
    }
}
