package com.green.keyboard_project.controller;

import com.green.keyboard_project.config.kakao.KakaoProperties;
import com.green.keyboard_project.security.AuthCookieFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.security.SecureRandom;
import java.util.Base64;

// AUTH-007 카카오 소셜 로그인
@RestController
@RequestMapping("/api/auth/kakao")
public class KakaoAuthController {

    private static final String KAKAO_AUTHORIZE_URL = "https://kauth.kakao.com/oauth/authorize";
    // 카카오 키가 설정되지 않은 환경에서 버튼을 눌렀을 때 프론트에 알려 줄 오류 코드
    public static final String ERROR_UNAVAILABLE = "kakao_unavailable";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final KakaoProperties kakaoProperties;
    private final AuthCookieFactory cookieFactory;
    private final String frontendOrigin;

    public KakaoAuthController(KakaoProperties kakaoProperties,
                               AuthCookieFactory cookieFactory,
                               @Value("${cors.allowed-origin:http://localhost:3000}") String frontendOrigin) {
        this.kakaoProperties = kakaoProperties;
        this.cookieFactory = cookieFactory;
        this.frontendOrigin = frontendOrigin;
    }

    // 카카오 로그인 시작: state를 만들어 쿠키에 저장하고 카카오 로그인 화면으로 이동
    @GetMapping
    public ResponseEntity<Void> start() {
        if (!kakaoProperties.isLoginConfigured()) {
            return redirect(frontendWithError(ERROR_UNAVAILABLE));
        }

        String state = newState();
        URI kakaoLogin = UriComponentsBuilder.fromUriString(KAKAO_AUTHORIZE_URL)
                .queryParam("response_type", "code")
                .queryParam("client_id", kakaoProperties.clientId())
                .queryParam("redirect_uri", kakaoProperties.redirectUri())
                .queryParam("state", state)
                .encode()
                .build()
                .toUri();

        return ResponseEntity.status(HttpStatus.FOUND)
                .location(kakaoLogin)
                .header(HttpHeaders.SET_COOKIE, cookieFactory.kakaoStateCookie(state).toString())
                .build();
    }

    // 다른 사람이 맞힐 수 없는 무작위 값 (32바이트 → URL에 넣을 수 있는 문자열)
    private static String newState() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private URI frontendWithError(String errorCode) {
        return UriComponentsBuilder.fromUriString(frontendOrigin)
                .path("/")
                .queryParam("login_error", errorCode)
                .build()
                .toUri();
    }

    private static ResponseEntity<Void> redirect(URI location) {
        return ResponseEntity.status(HttpStatus.FOUND).location(location).build();
    }
}
