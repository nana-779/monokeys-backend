package com.green.keyboard_project.service;

import com.green.keyboard_project.exceptions.TooManyLoginAttemptsException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

// 로그인 시도 횟수 제한: 같은 이메일로 15분 안에 5번 틀리면 5분 동안 로그인 잠금
// - 가입 안 된 이메일도 똑같이 세고 똑같이 잠금 (잠금 여부로 가입 여부를 알 수 없게)
// - 실패 기록은 서버 메모리에 저장 (서버 재시작 시 초기화, 서버 1대 기준)
// - 기록은 최대 MAX_ENTRIES개까지만 보관하고, 넘으면 가장 오래 안 쓰인 기록부터 지움 (메모리 고갈 방지)
// - 로그인뿐 아니라 비밀번호 재확인·변경·탈퇴에서도 이 횟수 제한을 사용
//   (이때는 이메일 대신 회원 번호로 실패 횟수를 셈, UserService 참고)
@Service
public class LoginAttemptService {

    public static final int MAX_FAILURES = 5;
    static final Duration FAILURE_WINDOW = Duration.ofMinutes(15);
    static final Duration LOCK_DURATION = Duration.ofMinutes(5);
    // 보관할 수 있는 이메일 기록의 최대 개수 (가짜 이메일을 대량으로 보내도 메모리가 일정 이상 늘지 않게)
    static final int MAX_ENTRIES = 10_000;

    public static final String LOCKED_MESSAGE = "로그인 시도가 너무 많습니다. 5분 후 다시 시도해 주세요.";

    // 이메일별 실패 기록: 실패 횟수, 첫 실패 시각, 잠금 해제 시각(잠기지 않았으면 null)
    private record Attempt(int failures, Instant firstFailureAt, Instant lockedUntil) {
    }

    // accessOrder=true: 최근에 조회·기록된 이메일이 뒤로 감 → 넘치면 맨 앞(가장 오래 안 쓰인 것)을 지움
    // 실제로 공격받는 계정은 계속 조회되어 뒤쪽에 남고, 한 번 쓰고 버린 가짜 이메일이 먼저 지워짐
    private final Map<String, Attempt> attempts = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Attempt> eldest) {
            return size() > MAX_ENTRIES;
        }
    };
    private final Clock clock;

    @Autowired
    public LoginAttemptService() {
        this(Clock.systemDefaultZone());
    }

    // 테스트에서 시간을 직접 움직이기 위한 생성자
    LoginAttemptService(Clock clock) {
        this.clock = clock;
    }

    // LinkedHashMap은 동시 접근에 안전하지 않아서, 기록을 읽고 쓰는 메서드는 한 번에 하나씩만 실행(synchronized)

    // 로그인 전에 호출: 잠겨 있으면 429
    public synchronized void checkNotLocked(String email) {
        if (isLocked(email)) {
            throw new TooManyLoginAttemptsException(LOCKED_MESSAGE);
        }
    }

    // 비밀번호를 비교하기 직전에 호출: 잠겨 있으면 429(lockedMessage), 아니면 이번 시도를 실패로 미리 1회 기록하고 누적 횟수를 반환
    // - 확인과 기록을 한 번에(synchronized) 처리해서, 여러 요청이 동시에 와도 5번까지만 비밀번호 비교로 넘어가게 함
    //   (기록을 비교 뒤로 미루면, 비교하는 사이 동시에 들어온 요청들이 기록 전이라 모두 통과할 수 있음)
    // - 반환값: 이번 시도까지 포함한 누적 횟수. 비밀번호가 틀리면 이 값이 그대로 누적 실패 횟수가 됨
    // - 비밀번호가 맞으면 호출하는 쪽에서 reset()으로 기록을 지움 (이때 반환값은 쓰지 않음)
    public synchronized int tryAttempt(String key, String lockedMessage) {
        if (isLocked(key)) {
            throw new TooManyLoginAttemptsException(lockedMessage);
        }
        recordFailure(key);
        return attempts.get(key(key)).failures();
    }

    // 지금 잠겨 있는지 (synchronized 메서드 안에서만 호출)
    private boolean isLocked(String email) {
        Attempt attempt = attempts.get(key(email));
        return attempt != null && attempt.lockedUntil() != null && now().isBefore(attempt.lockedUntil());
    }

    // 로그인 실패 시 호출: 횟수 +1, 5번째면 5분 잠금
    public synchronized void recordFailure(String email) {
        Instant now = now();
        String key = key(email);
        Attempt attempt = attempts.get(key);
        if (attempt == null || isExpired(attempt, now)) {
            attempts.put(key, new Attempt(1, now, null));
            return;
        }
        int failures = attempt.failures() + 1;
        Instant lockedUntil = failures >= MAX_FAILURES ? now.plus(LOCK_DURATION) : null;
        attempts.put(key, new Attempt(failures, attempt.firstFailureAt(), lockedUntil));
    }

    // 로그인 성공 시 호출: 실패 기록 초기화
    public synchronized void reset(String email) {
        attempts.remove(key(email));
    }

    // 테스트에서 보관 중인 기록 수를 확인하기 위한 메서드
    synchronized int size() {
        return attempts.size();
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
