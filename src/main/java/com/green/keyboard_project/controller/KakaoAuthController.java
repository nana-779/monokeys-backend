package com.green.keyboard_project.controller;

import com.green.keyboard_project.config.kakao.KakaoClient;
import com.green.keyboard_project.config.kakao.KakaoLoginException;
import com.green.keyboard_project.config.kakao.KakaoProperties;
import com.green.keyboard_project.config.kakao.KakaoUser;
import com.green.keyboard_project.security.AuthCookieFactory;
import com.green.keyboard_project.service.AuthService;
import com.green.keyboard_project.service.KakaoAuthService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

// AUTH-007 카카오 소셜 로그인
@Slf4j
@RestController
@RequestMapping("/api/auth/kakao")
public class KakaoAuthController {

    private static final String KAKAO_AUTHORIZE_URL = "https://kauth.kakao.com/oauth/authorize";
    // 카카오 키가 설정되지 않은 환경에서 버튼을 눌렀을 때 프론트에 알려 줄 오류 코드
    public static final String ERROR_UNAVAILABLE = "kakao_unavailable";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final KakaoProperties kakaoProperties;
    private final AuthCookieFactory cookieFactory;
    private final KakaoClient kakaoClient;
    private final KakaoAuthService kakaoAuthService;
    private final String frontendOrigin;

    public KakaoAuthController(KakaoProperties kakaoProperties,
                               AuthCookieFactory cookieFactory,
                               KakaoClient kakaoClient,
                               KakaoAuthService kakaoAuthService,
                               @Value("${cors.allowed-origin:http://localhost:3000}") String frontendOrigin) {
        this.kakaoProperties = kakaoProperties;
        this.cookieFactory = cookieFactory;
        this.kakaoClient = kakaoClient;
        this.kakaoAuthService = kakaoAuthService;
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

    // 카카오 로그인 콜백: 카카오가 로그인을 마친 사용자를 이 주소로 돌려보냄 (code, state를 붙여서)
    // state 확인 → code로 카카오 회원 정보 조회 → 회원 찾기/가입 → 토큰 쿠키 발급 → 프론트 메인으로 이동
    // 어떤 경우든 state 쿠키는 지움 (한 번 쓴 state는 다시 쓰지 못하게)
    @GetMapping("/callback")
    public ResponseEntity<Void> callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String error,  // 사용자가 동의를 취소하면 카카오가 error를 붙여 보냄
            @CookieValue(name = AuthCookieFactory.KAKAO_STATE_COOKIE, required = false) String savedState) {
        String expiredState = cookieFactory.expiredKakaoStateCookie().toString();

        if (!kakaoProperties.isLoginConfigured()) {
            return redirect(frontendWithError(ERROR_UNAVAILABLE), expiredState);
        }
        // 시작할 때 쿠키에 저장한 state와 돌아온 state가 다르면 위조된 요청으로 보고 거절 (로그인 CSRF 방지)
        // error보다 먼저 확인해서, 우리 사이트에서 시작하지 않은 요청의 값은 로그에 남기지 않음
        if (!sameState(savedState, state)) {
            log.warn("카카오 로그인 state 불일치");
            return redirect(frontendWithError(KakaoLoginException.FAILED), expiredState);
        }
        if (error != null) {
            // 주소로 들어온 값이라 줄바꿈 등을 지우고 길이를 제한해 기록 (로그에 가짜 줄을 끼워 넣는 것 방지)
            log.info("카카오 로그인 취소 또는 실패: {}", forLog(error));
            return redirect(frontendWithError(KakaoLoginException.FAILED), expiredState);
        }
        if (code == null || code.isBlank()) {
            return redirect(frontendWithError(KakaoLoginException.FAILED), expiredState);
        }

        try {
            KakaoUser kakaoUser = kakaoClient.fetchUser(code);
            AuthService.LoginResult result = kakaoAuthService.login(kakaoUser);
            return redirect(frontendHome(), expiredState,
                    cookieFactory.accessCookie(result.accessToken()).toString(),
                    cookieFactory.refreshCookie(result.refreshToken()).toString());
        } catch (KakaoLoginException e) {
            log.warn("카카오 로그인 실패: {}", e.getMessage());
            return redirect(frontendWithError(e.getErrorCode()), expiredState);
        }
    }

    // 두 값을 비교하는 시간이 일치 정도에 따라 달라지지 않도록 MessageDigest.isEqual 사용
    private static boolean sameState(String saved, String received) {
        if (saved == null || saved.isBlank() || received == null || received.isBlank()) return false;
        return MessageDigest.isEqual(saved.getBytes(StandardCharsets.UTF_8), received.getBytes(StandardCharsets.UTF_8));
    }

    // 외부에서 들어온 값을 로그에 남길 때: 영문·숫자·_·- 이외의 문자를 지우고 50자로 자름
    // (카카오 오류 코드는 access_denied처럼 이 문자들로만 이루어짐)
    private static String forLog(String value) {
        String cleaned = value.replaceAll("[^A-Za-z0-9_-]", "");
        return cleaned.length() > 50 ? cleaned.substring(0, 50) : cleaned;
    }

    // 다른 사람이 맞힐 수 없는 무작위 값 (32바이트 → URL에 넣을 수 있는 문자열)
    private static String newState() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private URI frontendHome() {
        // replacePath: 설정한 주소 끝에 /가 붙어 있어도 //가 되지 않게 경로를 "/"로 바꿔 끼움
        return UriComponentsBuilder.fromUriString(frontendOrigin).replacePath("/").build().toUri();
    }

    private URI frontendWithError(String errorCode) {
        return UriComponentsBuilder.fromUriString(frontendOrigin)
                .replacePath("/")
                .queryParam("login_error", errorCode)
                .build()
                .toUri();
    }

    // location으로 이동시키면서 쿠키(있으면)도 함께 내려보냄
    private static ResponseEntity<Void> redirect(URI location, String... cookies) {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(location)
                .header(HttpHeaders.SET_COOKIE, cookies)
                .build();
    }
}
