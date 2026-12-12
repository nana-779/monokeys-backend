package com.green.keyboard_project.controller;

import com.green.keyboard_project.config.passwordless.PasswordlessRegistration;
import com.green.keyboard_project.dto.ApiResponse;
import com.green.keyboard_project.dto.passwordless.PasswordlessLoginRequest;
import com.green.keyboard_project.dto.passwordless.PasswordlessLoginResponse;
import com.green.keyboard_project.dto.passwordless.PasswordlessRegisterResponse;
import com.green.keyboard_project.dto.passwordless.PasswordlessStatusResponse;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.service.passwordless.PasswordlessService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

// AUTH-009 패스워드리스
// 등록 여부·등록·해제는 로그인한 회원만 (/api/users/me/** 는 SecurityConfig에서 이미 인증 필요)
// 로그인 요청은 로그인 전에 쓰므로 SecurityConfig에서 누구나 접근하게 열어 둠 (CSRF 검사는 그대로)
@RestController
public class PasswordlessController {

    private final PasswordlessService passwordless;

    public PasswordlessController(PasswordlessService passwordless) {
        this.passwordless = passwordless;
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
                .body(ApiResponse.ok(new PasswordlessRegisterResponse(registration.qr(), registration.terms())));
    }

    // 등록 해제
    @DeleteMapping("/api/users/me/passwordless")
    public ApiResponse<Void> unregister(@AuthenticationPrincipal Integer userId) {
        passwordless.unregister(userId(userId));
        return ApiResponse.ok();
    }

    // 로그인 요청: 회원 앱으로 승인 요청을 보내고, 화면에는 대기 토큰·인증번호·대기 시간을 줌
    // 사용자 IP는 직접 받은 X-Forwarded-For 값을 믿지 않고 실제 연결 IP를 사용 (이메일 인증 발송과 같은 방식)
    @PostMapping("/api/auth/passwordless/login")
    public ResponseEntity<ApiResponse<PasswordlessLoginResponse>> requestLogin(
            @Valid @RequestBody PasswordlessLoginRequest body, HttpServletRequest request) {
        PasswordlessLoginResponse response = passwordless.requestLogin(body.email(), request.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(response));
    }

    // 로그인한 회원 번호 확인
    private int userId(Integer userId) {
        if (userId == null) {
            throw new UnauthenticatedException("로그인 정보를 다시 확인해 주세요.");
        }
        return userId;
    }
}
