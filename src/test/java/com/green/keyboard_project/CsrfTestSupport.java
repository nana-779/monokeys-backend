package com.green.keyboard_project;

import jakarta.servlet.http.Cookie;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Arrays;

/** ETC-005 CSRF 토큰을 테스트 요청에 붙이는 도우미 (실제 프론트처럼 쿠키와 헤더에 같은 값을 담음) */
public final class CsrfTestSupport {

    public static final String COOKIE = "XSRF-TOKEN";
    public static final String HEADER = "X-XSRF-TOKEN";
    public static final String TOKEN = "test-csrf-token";

    private CsrfTestSupport() {
    }

    /** 요청에 이미 있는 쿠키(로그인 쿠키 등)는 그대로 두고 XSRF-TOKEN 쿠키와 헤더를 추가 */
    public static RequestPostProcessor csrfToken() {
        return request -> {
            Cookie csrf = new Cookie(COOKIE, TOKEN);
            Cookie[] old = request.getCookies();
            Cookie[] cookies = old == null ? new Cookie[1] : Arrays.copyOf(old, old.length + 1);
            cookies[cookies.length - 1] = csrf;
            request.setCookies(cookies);
            request.addHeader(HEADER, TOKEN);
            return request;
        };
    }

    /** MockMvc 기본 요청: 보안 필터를 붙인 MockMvc의 모든 요청에 CSRF 토큰을 붙임 */
    public static MockHttpServletRequestBuilder withCsrf() {
        return MockMvcRequestBuilders.get("/").with(csrfToken());
    }
}
