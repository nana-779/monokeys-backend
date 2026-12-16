
package com.green.keyboard_project.controller;

import com.green.keyboard_project.config.kakao.KakaoClient;
import com.green.keyboard_project.config.kakao.KakaoLoginException;
import com.green.keyboard_project.dto.*;
import com.green.keyboard_project.dto.auth.UserResponse;
import com.green.keyboard_project.service.EmailCheckRateLimiter;
import com.green.keyboard_project.service.KakaoAuthService;
import com.green.keyboard_project.service.UserService;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.security.AuthCookieFactory;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Optional;

@Slf4j
@RestController
public class UserController {

    private final UserService users;
    private final AuthCookieFactory cookies;
    private final KakaoAuthService kakaoAuth;
    private final KakaoClient kakaoClient;
    private final EmailCheckRateLimiter emailCheckLimiter;

    public UserController(
            UserService users,
            AuthCookieFactory cookies,
            KakaoAuthService kakaoAuth,
            KakaoClient kakaoClient,
            EmailCheckRateLimiter emailCheckLimiter
    ) {
        this.users = users;
        this.cookies = cookies;
        this.kakaoAuth = kakaoAuth;
        this.kakaoClient = kakaoClient;
        this.emailCheckLimiter = emailCheckLimiter;
    }

    // 회원가입
    @PostMapping("/api/users/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<SignupResponse> signup(
            @Valid @RequestBody SignupRequest request
    ) {
        return ApiResponse.ok(users.signup(request));
    }

    // 이메일 중복 확인
    // - DB 조회 전에 IP별 요청 횟수부터 확인 (가입 여부 대량 조회 방지, 초과 시 429)
    @GetMapping("/api/auth/check-email")
    public ApiResponse<EmailAvailabilityResponse> checkEmail(
            @Valid @ModelAttribute SignupEmailRequest request,
            HttpServletRequest httpRequest
    ) {
        // 요청 헤더를 직접 읽지 않고 getRemoteAddr()를 사용 (서버 설정이 신뢰 경로에서만 반영한 IP, 이메일 인증 발송과 같은 방식)
        emailCheckLimiter.acquire(httpRequest.getRemoteAddr());
        return ApiResponse.ok(
                new EmailAvailabilityResponse(
                        users.isEmailAvailable(request.email())
                )
        );
    }

    // 로그인한 회원 번호 확인
    private int userId(Integer userId) {
        if (userId == null) {
            throw new UnauthenticatedException(
                    "로그인 정보를 다시 확인해 주세요."
            );
        }

        return userId;
    }

    // 회원탈퇴 전 비밀번호 재확인
    @PostMapping("/api/users/me/verify-password")
    public ApiResponse<WithdrawalPasswordResponse> verifyPassword(
            @AuthenticationPrincipal Integer userId,
            @Valid @RequestBody WithdrawalPasswordRequest request
    ) {
        var check = users.verifyPasswordWithAttempts(userId(userId), request.password());
        return ApiResponse.ok(
                new WithdrawalPasswordResponse(
                        check.matched(),
                        check.failedCount(),
                        check.remainingAttempts(),
                        check.maxAttempts()
                )
        );
    }

    // 회원탈퇴
    @DeleteMapping("/api/users/me")
    public ResponseEntity<ApiResponse<Void>> withdraw(
            @AuthenticationPrincipal Integer userId,
            @CookieValue(name = AuthCookieFactory.ACCESS_COOKIE, required = false) String accessToken,
            @Valid @RequestBody WithdrawalPasswordRequest request
    ) {
        // 회원탈퇴 처리 (지금 쓰던 Access Token 블랙리스트 등록까지 한 트랜잭션)
        users.withdraw(
                userId(userId),
                request.password(),
                accessToken
        );

        // 탈퇴 성공 시 Access / Refresh 쿠키 만료
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.SET_COOKIE,
                        cookies.expiredAccessCookie().toString()
                )
                .header(
                        HttpHeaders.SET_COOKIE,
                        cookies.expiredRefreshCookie().toString()
                )
                .body(ApiResponse.ok());
    }

    // 소셜(카카오) 회원 탈퇴: 비밀번호 대신 탈퇴 안내 동의를 받음 (AUTH-007)
    @DeleteMapping("/api/users/me/social")
    public ResponseEntity<ApiResponse<Void>> withdrawSocial(
            @AuthenticationPrincipal Integer userId,
            @CookieValue(name = AuthCookieFactory.ACCESS_COOKIE, required = false) String accessToken,
            @Valid @RequestBody SocialWithdrawalRequest request
    ) {
        // 우리 쪽 탈퇴 처리 + 카카오 연결 정보 삭제 (한 트랜잭션)
        Optional<String> kakaoUserId = kakaoAuth.withdraw(userId(userId), accessToken);

        // 탈퇴가 확정된 뒤 카카오 연결 끊기 요청
        // 연결 끊기가 실패해도(어드민 키 없음, 카카오 서버 응답 없음 등) 우리 쪽 탈퇴는 이미 끝났으므로 그대로 두고,
        // 나중에 다시 요청할 수 있도록 카카오 회원번호를 로그에 남김 (자동 재시도는 이후 보완)
        kakaoUserId.ifPresent(id -> {
            try {
                kakaoClient.unlink(id);
            } catch (KakaoLoginException e) {
                log.warn("카카오 연결 끊기 실패 (탈퇴는 완료, 카카오 회원번호={}): {}", id, e.getMessage());
            }
        });

        // 탈퇴 성공 시 Access / Refresh 쿠키 만료
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookies.expiredAccessCookie().toString())
                .header(HttpHeaders.SET_COOKIE, cookies.expiredRefreshCookie().toString())
                .body(ApiResponse.ok());
    }

    // 회원정보 수정 (이름·전화번호·기본 배송지)
    @PatchMapping("/api/users/me")
    public ApiResponse<UserResponse> updateProfile(
            @AuthenticationPrincipal Integer userId,
            @Valid @RequestBody ProfileUpdateRequest request
    ) {
        return ApiResponse.ok(
                users.updateProfile(
                        userId(userId),
                        request
                )
        );
    }

    // 비밀번호 변경
    @PatchMapping("/api/users/me/password")
    public ResponseEntity<ApiResponse<Void>> changePassword(
            @AuthenticationPrincipal Integer userId,
            @CookieValue(name = AuthCookieFactory.ACCESS_COOKIE, required = false) String accessToken,
            @Valid @RequestBody PasswordChangeRequest request
    ) {
        // 비밀번호 변경 처리 (지금 쓰던 Access Token 블랙리스트 등록까지 한 트랜잭션)
        users.changePassword(
                userId(userId),
                request,
                accessToken
        );

        // 변경 성공 시 Access / Refresh 쿠키 만료 (새 비밀번호로 다시 로그인)
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.SET_COOKIE,
                        cookies.expiredAccessCookie().toString()
                )
                .header(
                        HttpHeaders.SET_COOKIE,
                        cookies.expiredRefreshCookie().toString()
                )
                .body(ApiResponse.ok());
    }
}
