package com.green.keyboard_project.controller;

import com.green.keyboard_project.config.passwordless.PasswordlessRegistration;
import com.green.keyboard_project.dto.ApiResponse;
import com.green.keyboard_project.dto.auth.UserResponse;
import com.green.keyboard_project.dto.passwordless.PasswordlessLoginResultResponse;
import com.green.keyboard_project.dto.passwordless.PasswordlessLoginRequest;
import com.green.keyboard_project.dto.passwordless.PasswordlessLoginResponse;
import com.green.keyboard_project.dto.passwordless.PasswordlessRegisterResponse;
import com.green.keyboard_project.dto.passwordless.PasswordlessStatusResponse;
import com.green.keyboard_project.dto.passwordless.PasswordlessTokenRequest;
import com.green.keyboard_project.entity.Address;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.repository.AddressRepository;
import com.green.keyboard_project.security.AuthCookieFactory;
import com.green.keyboard_project.service.AuthService;
import com.green.keyboard_project.service.passwordless.PasswordlessService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

// AUTH-009 패스워드리스
// 등록 여부·등록·해제는 로그인한 회원만 (/api/users/me/** 는 SecurityConfig에서 이미 인증 필요)
// 로그인 요청·결과 확인·취소는 로그인 전에 쓰므로 SecurityConfig에서 누구나 접근하게 열어 둠 (CSRF 검사는 그대로)
@RestController
public class PasswordlessController {

    private final PasswordlessService passwordless;
    private final AuthCookieFactory cookieFactory;
    private final AddressRepository addressRepository;

    public PasswordlessController(PasswordlessService passwordless, AuthCookieFactory cookieFactory,
                                  AddressRepository addressRepository) {
        this.passwordless = passwordless;
        this.cookieFactory = cookieFactory;
        this.addressRepository = addressRepository;
    }

    // 등록 여부 조회 (등록 화면 표시, QR 등록 완료 확인 폴링)
    @GetMapping("/api/users/me/passwordless")
    public ResponseEntity<ApiResponse<PasswordlessStatusResponse>> status(@AuthenticationPrincipal Integer userId) {
        boolean registered = passwordless.isRegistered(userId(userId));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(new PasswordlessStatusResponse(registered)));
    }

    // 등록 QR 발급
    // QR에는 등록 키가 들어 있어 브라우저·중간 서버에 저장되지 않게 함
    @PostMapping("/api/users/me/passwordless")
    public ResponseEntity<ApiResponse<PasswordlessRegisterResponse>> register(@AuthenticationPrincipal Integer userId) {
        PasswordlessRegistration registration = passwordless.register(userId(userId));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(new PasswordlessRegisterResponse(
                        registration.qr(), registration.terms(), registration.serverUrl(), registration.registerKey())));
    }

    // 등록 해제
    @DeleteMapping("/api/users/me/passwordless")
    public ApiResponse<Void> unregister(@AuthenticationPrincipal Integer userId) {
        passwordless.unregister(userId(userId));
        return ApiResponse.ok();
    }

    // 로그인 요청: 회원 앱으로 승인 요청을 보내고, 화면에는 대기 토큰·인증번호·대기 시간을 줌
    // 사용자 IP는 요청 헤더를 직접 읽지 않고 getRemoteAddr()를 사용 (서버 설정이 신뢰 경로에서만 반영한 IP, 이메일 인증 발송과 같은 방식)
    @PostMapping("/api/auth/passwordless/login")
    public ResponseEntity<ApiResponse<PasswordlessLoginResponse>> requestLogin(
            @Valid @RequestBody PasswordlessLoginRequest body, HttpServletRequest request) {
        PasswordlessLoginResponse response = passwordless.requestLogin(body.email(), request.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(response));
    }

    // 승인 결과 확인: 승인되면 일반 로그인과 같은 쿠키 2개와 사용자 정보를 응답
    // 대기 토큰은 주소(쿼리)에 남지 않게 본문으로 받음
    @PostMapping("/api/auth/passwordless/login/result")
    public ResponseEntity<ApiResponse<PasswordlessLoginResultResponse>> loginResult(
            @Valid @RequestBody PasswordlessTokenRequest body) {
        PasswordlessService.LoginCheck check = passwordless.checkLogin(body.pendingToken());
        if (check.status() != PasswordlessService.LoginStatus.APPROVED) {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(ApiResponse.ok(new PasswordlessLoginResultResponse(check.status().name(), null)));
        }

        AuthService.LoginResult login = check.login();
        Address defaultAddress = addressRepository.findByUser_UserIdAndIsDefaultTrue(login.user().getUserId()).orElse(null);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookieFactory.accessCookie(login.accessToken()).toString())
                .header(HttpHeaders.SET_COOKIE, cookieFactory.refreshCookie(login.refreshToken()).toString())
                .body(ApiResponse.ok(new PasswordlessLoginResultResponse(
                        check.status().name(), UserResponse.from(login.user(), defaultAddress))));
    }

    // 승인 대기 취소
    @PostMapping("/api/auth/passwordless/login/cancel")
    public ApiResponse<Void> cancelLogin(@Valid @RequestBody PasswordlessTokenRequest body) {
        passwordless.cancelLogin(body.pendingToken());
        return ApiResponse.ok();
    }

    // 로그인한 회원 번호 확인
    private int userId(Integer userId) {
        if (userId == null) {
            throw new UnauthenticatedException("로그인 정보를 다시 확인해 주세요.");
        }
        return userId;
    }
}
