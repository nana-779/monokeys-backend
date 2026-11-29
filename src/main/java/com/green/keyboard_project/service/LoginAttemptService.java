package com.green.keyboard_project.service;

import com.green.keyboard_project.exceptions.TooManyLoginAttemptsException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// 로그인 시도 횟수 제한: 같은 이메일로 15분 안에 5번 틀리면 5분 동안 로그인 잠금
// - 가입 안 된 이메일도 똑같이 세고 똑같이 잠금 (잠금 여부로 가입 여부를 알 수 없게)
// - 실패 기록은 서버 메모리에 저장 (서버 재시작 시 초기화, 서버 1대 기준)
@Service
public class LoginAttemptService {

    static final int MAX_FAILURES = 5;
    static final Duration FAILURE_WINDOW = Duration.ofMinutes(15);
    static final Duration LOCK_DURATION = Duration.ofMinutes(5);
    // 기록이 너무 많이 쌓이면 지난 기록을 정리하는 기준
    private static final int CLEANUP_THRESHOLD = 10_000;

    public static final String LOCKED_MESSAGE = "로그인 시도가 너무 많습니다. 5분 후 다시 시도해 주세요.";

    // 이메일별 실패 기록: 실패 횟수, 첫 실패 시각, 잠금 해제 시각(잠기지 않았으면 null)
    private record Attempt(int failures, Instant firstFailureAt, Instant lockedUntil) {
    }

    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();
    private final Clock clock;

    @Autowired
    public LoginAttemptService() {
        this(Clock.systemDefaultZone());
    }

    // 테스트에서 시간을 직접 움직이기 위한 생성자
    LoginAttemptService(Clock clock) {
        this.clock = clock;
    }

    // 로그인 전에 호출: 잠겨 있으면 429
    public void checkNotLocked(String email) {
        Attempt attempt = attempts.get(key(email));
        if (attempt != null && attempt.lockedUntil() != null && now().isBefore(attempt.lockedUntil())) {
            throw new TooManyLoginAttemptsException(LOCKED_MESSAGE);
        }
    }

    // 로그인 실패 시 호출: 횟수 +1, 5번째면 5분 잠금
    public void recordFailure(String email) {
        Instant now = now();
        if (attempts.size() > CLEANUP_THRESHOLD) {
            attempts.values().removeIf(attempt -> isExpired(attempt, now));
        }
        attempts.compute(key(email), (k, attempt) -> {
            if (attempt == null || isExpired(attempt, now)) {
                return new Attempt(1, now, null);
            }
            int failures = attempt.failures() + 1;
            if (failures >= MAX_FAILURES) {
                return new Attempt(failures, attempt.firstFailureAt(), now.plus(LOCK_DURATION));
            }
            return new Attempt(failures, attempt.firstFailureAt(), null);
        });
    }

    // 로그인 성공 시 호출: 실패 기록 초기화
    public void reset(String email) {
        attempts.remove(key(email));
    }

    // 잠금이 풀렸거나, 잠기지 않은 채 15분이 지난 기록은 처음부터 다시 셈
    private boolean isExpired(Attempt attempt, Instant now) {
        if (attempt.lockedUntil() != null) {
            return !now.isBefore(attempt.lockedUntil());
        }
        return now.isAfter(attempt.firstFailureAt().plus(FAILURE_WINDOW));
    }

    // 대소문자·앞뒤 공백이 달라도 같은 이메일로 셈
    private String key(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private Instant now() {
        return clock.instant();
    }
}
