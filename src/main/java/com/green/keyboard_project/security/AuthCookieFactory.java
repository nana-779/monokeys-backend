package com.green.keyboard_project.security;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;

// 인증 쿠키 생성·만료 (HttpOnly, SameSite=Lax)
@Component
@RequiredArgsConstructor
public class AuthCookieFactory {

    public static final String ACCESS_COOKIE = "access_token";
    public static final String REFRESH_COOKIE = "refresh_token";
    // 카카오 로그인 요청 위조 방지용 state 값 (카카오 로그인 경로에서만 쓰여서 경로를 좁힘)
    public static final String KAKAO_STATE_COOKIE = "kakao_oauth_state";
    private static final String KAKAO_STATE_PATH = "/api/auth/kakao";
    private static final Duration KAKAO_STATE_MAX_AGE = Duration.ofMinutes(5);

    private final JwtTokenProvider jwtTokenProvider;

    // 쿠키를 HTTPS에서만 보낼지 여부. 설정이 없으면 true(안전한 쪽)
    @Value("${auth.cookie.secure:true}")
    private boolean secureCookie;

    public ResponseCookie accessCookie(String token) {
        return build(ACCESS_COOKIE, token, Duration.ofMillis(jwtTokenProvider.getAccessExpirationMs()));
    }

    public ResponseCookie refreshCookie(String token) {
        return build(REFRESH_COOKIE, token, Duration.ofMillis(jwtTokenProvider.getRefreshExpirationMs()));
    }

    public ResponseCookie expiredAccessCookie() {
        return build(ACCESS_COOKIE, "", Duration.ZERO);
    }

    public ResponseCookie expiredRefreshCookie() {
        return build(REFRESH_COOKIE, "", Duration.ZERO);
    }

    // 카카오 로그인 시작 시 만든 state를 잠깐(5분) 저장 → 콜백에서 돌아온 state와 비교
    public ResponseCookie kakaoStateCookie(String state) {
        return build(KAKAO_STATE_COOKIE, state, KAKAO_STATE_MAX_AGE, KAKAO_STATE_PATH);
    }

    // 콜백에서 한 번 비교한 뒤에는 바로 지움 (같은 state 재사용 방지)
    public ResponseCookie expiredKakaoStateCookie() {
        return build(KAKAO_STATE_COOKIE, "", Duration.ZERO, KAKAO_STATE_PATH);
    }

    private ResponseCookie build(String name, String value, Duration maxAge) {
        return build(name, value, maxAge, "/");
    }

    private ResponseCookie build(String name, String value, Duration maxAge, String path) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)   // 자바스크립트에서 읽을 수 없음 (XSS 방지)
                .sameSite("Lax")  // 다른 사이트 요청에는 미전송 (CSRF 방지)
                .secure(secureCookie)  // 로컬은 false, 배포는 true (설정 파일에서 정함)
                .path(path)
                .maxAge(maxAge)
                .build();
    }
}
