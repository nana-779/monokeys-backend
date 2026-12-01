package com.green.keyboard_project;

import com.green.keyboard_project.config.SecurityConfig;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** ETC-005 CSRF 토큰 발급과 검증 */
@SpringBootTest
class CsrfProtectionIntegrationTests {

    private static final String LOGIN_BODY = "{\"email\":\"nobody@example.com\",\"password\":\"Wrong12345\"}";

    @Autowired WebApplicationContext context;
    MockMvc mvc;

    @BeforeEach
    void setup() {
        // CSRF 토큰을 자동으로 붙이지 않는 MockMvc (토큰이 없을 때를 확인하기 위해 defaultRequest 없음)
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class)).build();
    }

    @Test
    void issuesTokenInReadableCookieAndBody() throws Exception {
        var result = mvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.headerName").value(CsrfTestSupport.HEADER))
                .andReturn();

        Cookie cookie = result.getResponse().getCookie(CsrfTestSupport.COOKIE);
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isFalse(); // 프론트가 읽어서 헤더에 복사해야 함
        assertThat(cookie.getPath()).isEqualTo("/");
        // 쿠키 값과 본문 토큰이 같아야 프론트가 어느 쪽을 써도 통과
        assertThat(result.getResponse().getContentAsString()).contains(cookie.getValue());
    }

    @Test
    void rejectsStateChangingRequestWithoutToken() throws Exception {
        mvc.perform(post("/api/auth/login").contentType("application/json").content(LOGIN_BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.data.code").value(SecurityConfig.CSRF_TOKEN_INVALID));
    }

    @Test
    void rejectsHeaderThatDoesNotMatchCookie() throws Exception {
        mvc.perform(post("/api/auth/login").contentType("application/json").content(LOGIN_BODY)
                        .cookie(new Cookie(CsrfTestSupport.COOKIE, "cookie-token"))
                        .header(CsrfTestSupport.HEADER, "different-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data.code").value(SecurityConfig.CSRF_TOKEN_INVALID));
    }

    @Test
    void rejectsCookieWithoutHeader() throws Exception {
        // 다른 사이트는 쿠키는 자동으로 실려 와도 헤더에 같은 값을 넣을 수 없음
        mvc.perform(post("/api/auth/login").contentType("application/json").content(LOGIN_BODY)
                        .cookie(new Cookie(CsrfTestSupport.COOKIE, "cookie-token")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data.code").value(SecurityConfig.CSRF_TOKEN_INVALID));
    }

    @Test
    void passesCsrfCheckWhenCookieAndHeaderMatch() throws Exception {
        // CSRF 검사를 통과하면 그다음 단계인 로그인 검증에서 401
        mvc.perform(post("/api/auth/login").contentType("application/json").content(LOGIN_BODY)
                        .with(CsrfTestSupport.csrfToken()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void doesNotRequireTokenForReadOnlyRequest() throws Exception {
        // GET은 CSRF 검사 대상이 아니라 403이 아닌 로그인 검사 결과(401)가 나옴
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
    }
}
