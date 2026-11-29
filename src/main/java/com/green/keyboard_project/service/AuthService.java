package com.green.keyboard_project.service;

import com.green.keyboard_project.entity.RefreshToken;
import com.green.keyboard_project.entity.User;
import com.green.keyboard_project.exceptions.UnauthenticatedException;
import com.green.keyboard_project.repository.RefreshTokenRepository;
import com.green.keyboard_project.repository.UserRepository;
import com.green.keyboard_project.security.JwtTokenProvider;
import com.green.keyboard_project.security.TokenHasher;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class AuthService {

    // 이메일 없음·비밀번호 불일치·탈퇴 회원 모두 같은 메시지 (어떤 이유로 실패했는지 노출하지 않음)
    public static final String LOGIN_FAILED = "이메일 또는 비밀번호가 올바르지 않습니다.";
    public static final String LOGIN_REQUIRED = "로그인이 필요합니다.";

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final LoginAttemptService loginAttemptService;

    // 없는 이메일일 때도 BCrypt 비교를 해서 응답 시간을 비슷하게 맞추기 위한 가짜 해시
    // (응답 속도 차이로 가입된 이메일을 알아내는 타이밍 공격 방지)
    private String dummyHash;

    @PostConstruct
    void initDummyHash() {
        dummyHash = passwordEncoder.encode("dummy-password-for-timing");
    }

    public record LoginResult(User user, String accessToken, String refreshToken) {
    }

    // AUTH-003 로그인: 잠금 확인 → 회원 조회 → BCrypt 비교 → 탈퇴 여부 확인 → 토큰 발급
    @Transactional
    public LoginResult login(String email, String password) {
        // 실패가 너무 많아 잠긴 이메일이면 비밀번호 확인 전에 거절 (429)
        loginAttemptService.checkNotLocked(email);

        User user = userRepository.findByEmail(email).orElse(null);
        if (user == null) {
            passwordEncoder.matches(password, dummyHash); // 결과는 버리고 시간만 맞춤
            loginAttemptService.recordFailure(email);    // 가입 안 된 이메일도 똑같이 셈
            throw new UnauthenticatedException(LOGIN_FAILED);
        }
        if (!passwordEncoder.matches(password, user.getPassword()) || user.isDeleted()) {
            loginAttemptService.recordFailure(email);
            throw new UnauthenticatedException(LOGIN_FAILED);
        }
        loginAttemptService.reset(email); // 성공하면 실패 기록 초기화

        String accessToken = jwtTokenProvider.createAccessToken(user.getUserId(), user.getRole());
        String refreshToken = jwtTokenProvider.createRefreshToken(user.getUserId());

        // 회원당 1개: 기존 토큰 삭제 후 새 토큰 해시 저장
        refreshTokenRepository.deleteByUser(user);
        refreshTokenRepository.flush();

        LocalDateTime now = LocalDateTime.now();
        RefreshToken saved = new RefreshToken();
        saved.setUser(user);
        saved.setTokenHash(TokenHasher.sha256(refreshToken));
        saved.setExpiresAt(now.plusNanos(jwtTokenProvider.getRefreshExpirationMs() * 1_000_000));
        saved.setCreatedAt(now);
        refreshTokenRepository.save(saved);

        return new LoginResult(user, accessToken, refreshToken);
    }

    // 로그인한 사용자 조회 (/me)
    @Transactional(readOnly = true)
    public User getActiveUser(int userId) {
        return userRepository.findById(userId)
                .filter(u -> !u.isDeleted())
                .orElseThrow(() -> new UnauthenticatedException(LOGIN_REQUIRED));
    }

    // AUTH-004 로그아웃: 쿠키의 Refresh Token 해시와 같은 행 삭제
    @Transactional
    public void logout(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) return;
        refreshTokenRepository.deleteByTokenHash(TokenHasher.sha256(refreshToken));
    }

    // AUTH-005 재발급: 서명·만료 → DB 해시 일치 → 탈퇴 여부 확인 → 새 Access Token
    @Transactional(readOnly = true)
    public String refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) throw new UnauthenticatedException(LOGIN_REQUIRED);

        Claims claims;
        try {
            claims = jwtTokenProvider.parse(refreshToken);
        } catch (JwtException | IllegalArgumentException e) {
            throw new UnauthenticatedException(LOGIN_REQUIRED);
        }
        if (!JwtTokenProvider.TYPE_REFRESH.equals(claims.get("type", String.class))) {
            throw new UnauthenticatedException(LOGIN_REQUIRED);
        }

        RefreshToken saved = refreshTokenRepository.findByTokenHash(TokenHasher.sha256(refreshToken))
                .orElseThrow(() -> new UnauthenticatedException(LOGIN_REQUIRED));
        if (saved.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new UnauthenticatedException(LOGIN_REQUIRED);
        }

        User user = getActiveUser(saved.getUser().getUserId());
        return jwtTokenProvider.createAccessToken(user.getUserId(), user.getRole());
    }

    // 회원탈퇴 연동: 비밀번호로 가입한 회원인지 확인 (현재는 이메일·비밀번호 가입만 있음)
    @Transactional(readOnly = true)
    public boolean isPasswordMember(int userId) {
        return userRepository.findById(userId)
                .map(u -> u.getPassword() != null && !u.getPassword().isBlank())
                .orElse(false);
    }

    // 회원탈퇴 연동: 해당 회원의 Refresh Token 전부 삭제
    // 탈퇴 트랜잭션 안에서 호출되므로, 삭제가 실패하면 탈퇴 전체가 롤백됨
    @Transactional
    public void revokeAllRefreshTokens(int userId) {
        refreshTokenRepository.deleteByUser(userRepository.getReferenceById(userId));
    }
}
