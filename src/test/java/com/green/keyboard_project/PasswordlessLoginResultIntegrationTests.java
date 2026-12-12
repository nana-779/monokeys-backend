package com.green.keyboard_project;

import com.green.keyboard_project.config.passwordless.PasswordlessAuthResult;
import com.green.keyboard_project.config.passwordless.PasswordlessClient;
import com.green.keyboard_project.config.passwordless.PasswordlessException;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.security.AuthCookieFactory;
import com.green.keyboard_project.service.passwordless.PasswordlessLoginStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * AUTH-009 패스워드리스 승인 결과 확인·취소 통합 테스트
 * 실제 서빙 API에는 요청하지 않고, PasswordlessClient를 가짜(Mock)로 바꿔 응답을 가정함
 * 대기 토큰은 로그인 요청 API 대신 저장소에 직접 넣어 만듦 (로그인 요청은 PasswordlessLoginIntegrationTests에서 확인)
 */
@SpringBootTest
@Transactional
class PasswordlessLoginResultIntegrationTests {

    static final String RESULT_URL = "/api/auth/passwordless/login/result";
    static final String CANCEL_URL = "/api/auth/passwordless/login/cancel";
    static final String EMAIL = "pwless-result@example.com";
    static final String SESSION = "session-result";

    @Autowired WebApplicationContext context;
    @Autowired UserRepository users;
    @Autowired PasswordlessLoginStore loginStore;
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

    // 로그인 요청에 성공한 상태를 만듦
    String pendingToken() {
        return loginStore.save(EMAIL, SESSION, 60);
    }

    ResultActions send(MockMvc target, String url, String token) throws Exception {
        return target.perform(MockMvcRequestBuilders.post(url)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"pendingToken\":\"" + token + "\"}"));
    }

    ResultActions checkResult(String token) throws Exception {
        return send(mvc, RESULT_URL, token);
    }

    ResultActions cancel(String token) throws Exception {
        return send(mvc, CANCEL_URL, token);
    }

    // ===== 결과 확인 =====

    @Test
    void pendingKeepsWaitingWithoutCookies() throws Exception {
        createMember(EMAIL);
        String token = pendingToken();
        given(client.checkResult(EMAIL, SESSION)).willReturn(PasswordlessAuthResult.PENDING);

        MockHttpServletResponse response = checkResult(token)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.user").value(nullValue()))
                .andReturn().getResponse();

        assertThat(response.getHeaders("Set-Cookie")).isEmpty();
        assertThat(loginStore.find(token)).isPresent();
    }

    @Test
    void approvedIssuesLoginCookiesOnlyOnce() throws Exception {
        User member = createMember(EMAIL);
        String token = pendingToken();
        given(client.checkResult(EMAIL, SESSION)).willReturn(PasswordlessAuthResult.APPROVED);

        MockHttpServletResponse response = checkResult(token)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.user.id").value(member.getUserId()))
                .andExpect(jsonPath("$.data.user.email").value(EMAIL))
                .andReturn().getResponse();

        // 일반 로그인과 같은 쿠키 2개 (HttpOnly)
        assertThat(response.getHeaders("Set-Cookie")).hasSize(2)
                .anyMatch(v -> v.startsWith(AuthCookieFactory.ACCESS_COOKIE + "="))
                .anyMatch(v -> v.startsWith(AuthCookieFactory.REFRESH_COOKIE + "="))
                .allMatch(v -> v.contains("HttpOnly"));
        // 대기는 바로 지워져 같은 토큰으로 다시 로그인할 수 없음
        assertThat(loginStore.find(token)).isEmpty();
        MockHttpServletResponse again = checkResult(token)
                .andExpect(jsonPath("$.data.status").value("EXPIRED"))
                .andReturn().getResponse();
        assertThat(again.getHeaders("Set-Cookie")).isEmpty();
        verify(client, times(1)).checkResult(EMAIL, SESSION);
    }

    @Test
    void rejectedInAppRemovesPendingLogin() throws Exception {
        createMember(EMAIL);
        String token = pendingToken();
        given(client.checkResult(EMAIL, SESSION)).willReturn(PasswordlessAuthResult.CANCELLED);

        checkResult(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));
        assertThat(loginStore.find(token)).isEmpty();
    }

    @Test
    void expiredOnServingApiRemovesPendingLogin() throws Exception {
        createMember(EMAIL);
        String token = pendingToken();
        given(client.checkResult(EMAIL, SESSION)).willReturn(PasswordlessAuthResult.EXPIRED);

        checkResult(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("EXPIRED"));
        assertThat(loginStore.find(token)).isEmpty();
    }

    @Test
    void unknownTokenIsExpiredWithoutCallingServingApi() throws Exception {
        checkResult("unknown-token")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("EXPIRED"));
        verifyNoInteractions(client);
    }

    @Test
    void memberDeletedWhileWaitingCannotLogIn() throws Exception {
        User member = createMember(EMAIL);
        String token = pendingToken();
        member.setDeleted(true);
        member.setDeletedAt(LocalDateTime.now());
        users.saveAndFlush(member);
        given(client.checkResult(EMAIL, SESSION)).willReturn(PasswordlessAuthResult.APPROVED);

        MockHttpServletResponse response = checkResult(token)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("이메일 또는 비밀번호가 올바르지 않습니다."))
                .andReturn().getResponse();
        assertThat(response.getHeaders("Set-Cookie")).isEmpty();
    }

    @Test
    void servingApiFailureKeepsPendingForNextCheck() throws Exception {
        createMember(EMAIL);
        String token = pendingToken();
        given(client.checkResult(EMAIL, SESSION)).willThrow(
                new PasswordlessException(PasswordlessException.Kind.UNAVAILABLE, "결과 확인 실패: HttpTimeoutException"));

        checkResult(token)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("잠시 후 다시 시도해 주세요."));
        assertThat(loginStore.find(token)).isPresent();
    }

    @Test
    void resultRequiresCsrfToken() throws Exception {
        MockMvc withoutCsrf = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class))
                .build();

        send(withoutCsrf, RESULT_URL, pendingToken()).andExpect(status().isForbidden());
        send(withoutCsrf, CANCEL_URL, pendingToken()).andExpect(status().isForbidden());
        verifyNoInteractions(client);
    }

    @Test
    void blankOrTooLongTokenIsRejected() throws Exception {
        checkResult("").andExpect(status().isBadRequest());
        cancel("x".repeat(65)).andExpect(status().isBadRequest());
        verifyNoInteractions(client);
    }

    // ===== 취소 =====

    @Test
    void cancelRemovesPendingAndCancelsOnServingApi() throws Exception {
        String token = pendingToken();

        cancel(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
        assertThat(loginStore.find(token)).isEmpty();
        verify(client).cancel(EMAIL, SESSION);
    }

    @Test
    void cancelWithUnknownTokenStillSucceeds() throws Exception {
        cancel("unknown-token").andExpect(status().isOk());
        verify(client, never()).cancel(anyString(), anyString());
    }

    @Test
    void servingApiCancelFailureIsOnlyLogged() throws Exception {
        String token = pendingToken();
        willThrow(new PasswordlessException(PasswordlessException.Kind.FAILED, "취소 요청 실패: code=999.9"))
                .given(client).cancel(EMAIL, SESSION);

        cancel(token).andExpect(status().isOk());
        // 우리 쪽 대기는 지워졌으므로 나중에 앱에서 승인해도 로그인되지 않음
        assertThat(loginStore.find(token)).isEmpty();
    }
}
