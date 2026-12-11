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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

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
    private final PlatformTransactionManager transactionManager;

    // 없는 이메일일 때도 BCrypt 비교를 해서 응답 시간을 비슷하게 맞추기 위한 가짜 해시
    // (응답 속도 차이로 가입된 이메일을 알아내는 타이밍 공격 방지)
    private String dummyHash;

    @PostConstruct
    void initDummyHash() {
        dummyHash = passwordEncoder.encode("dummy-password-for-timing");
    }

    public record LoginResult(User user, String accessToken, String refreshToken) {
    }

    // 재발급 결과: 새 Access Token + 새 Refresh Token (rotation)
    public record RefreshResult(String accessToken, String refreshToken) {
    }

    // AUTH-003 로그인: 잠금 확인 → 회원 조회 → BCrypt 비교(DB 커넥션 미점유) → 탈퇴 여부 확인 → 짧은 쓰기 트랜잭션으로 토큰 발급
    public LoginResult login(String email, String password) {
        // 실패가 너무 많아 잠긴 이메일이면 비밀번호 확인 전에 거절 (429)
        loginAttemptService.checkNotLocked(email);

        User user = userRepository.findByEmail(email).orElse(null);
        if (user == null) {
            passwordEncoder.matches(password, dummyHash); // 결과는 버리고 시간만 맞춤
            loginAttemptService.recordFailure(email);    // 가입 안 된 이메일도 똑같이 셈
            throw new UnauthenticatedException(LOGIN_FAILED);
        }
        // 소셜 회원(비밀번호 없음)도 가짜 해시로 비교해 없는 이메일과 응답 시간을 맞춤
        // (null을 그대로 비교하면 계산 없이 바로 끝나서 응답 속도로 소셜 회원 여부가 드러나고, 경고 로그도 매번 남음)
        String savedPassword = user.getPassword();
        if (savedPassword == null || savedPassword.isBlank()) {
            passwordEncoder.matches(password, dummyHash);
            loginAttemptService.recordFailure(email);
            throw new UnauthenticatedException(LOGIN_FAILED);
        }
        if (!passwordEncoder.matches(password, savedPassword) || user.isDeleted()) {
            loginAttemptService.recordFailure(email);
            throw new UnauthenticatedException(LOGIN_FAILED);
        }
        loginAttemptService.reset(email); // 성공하면 실패 기록 초기화

        return issueTokens(user);
    }

    // 로그인 성공한 회원에게 토큰 발급 (일반 로그인·카카오 로그인 공통)
    // 본인 확인(비밀번호 비교, 카카오 인증)은 호출하는 쪽에서 끝낸 뒤에 불러야 함
    public LoginResult issueTokens(User user) {
        return new TransactionTemplate(transactionManager).execute(status -> {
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
        });
    }

    // 로그인한 사용자 조회 (/me)
    @Transactional(readOnly = true)
    public User getActiveUser(int userId) {
        return userRepository.findById(userId)
                .filter(u -> !u.isDeleted())
                .orElseThrow(() -> new UnauthenticatedException(LOGIN_REQUIRED));
    }

    // AUTH-004 로그아웃: 쿠키의 Refresh Token 해시와 같은 행 삭제
    public void logout(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) return;
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                refreshTokenRepository.deleteByTokenHash(TokenHasher.sha256(refreshToken)));
    }

    // AUTH-005 재발급: 서명·만료 검증(DB 커넥션 미점유) → DB 해시 일치·교체만 짧은 트랜잭션 처리
    // Refresh Token rotation: 재발급할 때마다 Refresh Token도 새로 발급하고 DB 해시를 교체해서
    // 이전 Refresh Token은 더 이상 쓸 수 없게 함 (유출된 토큰을 오래 쓰지 못하게)
    public RefreshResult refresh(String refreshToken) {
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

        return new TransactionTemplate(transactionManager).execute(status -> {
            String oldHash = TokenHasher.sha256(refreshToken);
            RefreshToken saved = refreshTokenRepository.findByTokenHash(oldHash)
                    .orElseThrow(() -> new UnauthenticatedException(LOGIN_REQUIRED));
            if (saved.getExpiresAt().isBefore(LocalDateTime.now())) {
                throw new UnauthenticatedException(LOGIN_REQUIRED);
            }

            User user = getActiveUser(saved.getUser().getUserId());
            String newAccessToken = jwtTokenProvider.createAccessToken(user.getUserId(), user.getRole());
            String newRefreshToken = jwtTokenProvider.createRefreshToken(user.getUserId());

            // 옛 해시일 때만 새 해시로 교체 (확인과 교체를 DB 명령 하나로)
            // → 이전 토큰은 DB 해시와 맞지 않아 재사용 불가, 동시에 들어온 재발급은 하나만 성공
            LocalDateTime newExpiresAt = LocalDateTime.now().plusNanos(jwtTokenProvider.getRefreshExpirationMs() * 1_000_000);
            int updated = refreshTokenRepository.rotate(oldHash, TokenHasher.sha256(newRefreshToken), newExpiresAt);
            if (updated == 0) {
                // 그 사이 다른 요청이 먼저 교체함 → 이 요청이 만든 새 토큰은 못 쓰므로 실패 처리
                throw new UnauthenticatedException(LOGIN_REQUIRED);
            }

            return new RefreshResult(newAccessToken, newRefreshToken);
        });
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
