package com.green.keyboard_project.service.passwordless;

import com.green.keyboard_project.config.passwordless.PasswordlessException;
import com.green.keyboard_project.exceptions.TooManyRequestsException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

// 패스워드리스 로그인 승인 대기 세션을 서버 메모리에 보관하는 곳
// - 화면에는 추측할 수 없는 랜덤 대기 토큰만 주고, 서빙 API의 sessionId와 이메일은 서버에만 둔다
// - 같은 이메일은 승인 대기를 하나만 허용한다 (새 요청이 오면 기존 대기를 지우고 교체)
// - 승인(Y) 시 consume으로 꺼내면서 바로 지워, 동시에 두 번 요청해도 로그인 토큰은 한 번만 발급된다
// - 같은 이메일은 30초에 한 번만 로그인 요청을 보낼 수 있다 (남의 이메일로 승인 알림을 계속 보내는 공격 방지)
// 구조는 EmailVerificationStore와 같음 (메모리 + 만료 시간 + 최대 개수 + 주기적 정리)
@Component
public class PasswordlessLoginStore {

    static final long DEFAULT_SECONDS = 60;    // 서빙 API가 유효 시간을 주지 않을 때 기본값
    static final long MAX_SECONDS = 180;       // 유효 시간이 비정상적으로 길게 와도 이 이상은 보관하지 않음
    static final long REQUEST_INTERVAL_SECONDS = 30; // 같은 이메일로 로그인 요청을 다시 보낼 수 있는 간격
    static final String REQUEST_TOO_SOON_MESSAGE = "잠시 후 다시 시도해 주세요.";
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    private final Map<String, Pending> byToken = new HashMap<>();
    private final Map<String, String> tokenByEmail = new HashMap<>();
    private final Map<String, Instant> requestedAt = new HashMap<>(); // 이메일별 마지막 로그인 요청 시각
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final int capacity;

    public PasswordlessLoginStore() {
        this(Clock.systemUTC(), 10_000);
    }

    PasswordlessLoginStore(Clock clock, int capacity) {
        this.clock = clock;
        this.capacity = capacity;
    }

    // 승인 대기 중인 로그인 (서버 안에서만 씀)
    public record PendingLogin(String email, String sessionId) {
        // 로그에 이메일과 세션 ID가 그대로 찍히지 않게 함
        @Override
        public String toString() {
            return "PendingLogin[redacted]";
        }
    }

    private record Pending(PendingLogin login, Instant expiresAt) {
    }

    // 서빙 API에 로그인 요청을 보내기 직전에 호출: 같은 이메일로 30초 안에 다시 요청하면 429
    // 확인과 기록을 한 번에(synchronized) 해서, 동시에 들어온 요청도 하나만 통과
    // 대기를 취소해도 이 기록은 남음 (취소 후 바로 재요청하는 방식으로 제한을 피하지 못하게)
    public synchronized void reserveRequest(String email) {
        Instant now = clock.instant();
        String emailKey = emailKey(email);
        Instant last = requestedAt.get(emailKey);
        if (last != null) {
            long elapsed = Duration.between(last, now).getSeconds();
            if (elapsed < REQUEST_INTERVAL_SECONDS) {
                throw new TooManyRequestsException(REQUEST_TOO_SOON_MESSAGE, REQUEST_INTERVAL_SECONDS - elapsed);
            }
        }
        if (requestedAt.size() >= capacity) {
            removeExpired(now);
            if (requestedAt.size() >= capacity) {
                throw new PasswordlessException(PasswordlessException.Kind.UNAVAILABLE, "로그인 요청 기록이 가득 참");
            }
        }
        requestedAt.put(emailKey, now);
    }

    // 서빙 API 요청이 실패했을 때 호출: 기록을 지워 바로 다시 시도할 수 있게 함 (알림이 가지 않았으므로)
    public synchronized void releaseRequest(String email) {
        requestedAt.remove(emailKey(email));
    }

    // 로그인 요청에 성공하면 저장하고, 화면에 줄 대기 토큰을 돌려준다
    public synchronized String save(String email, String sessionId, long termSeconds) {
        Instant now = clock.instant();
        String emailKey = emailKey(email);

        // 같은 이메일의 기존 대기는 지우고 새 요청으로 교체
        String oldToken = tokenByEmail.remove(emailKey);
        if (oldToken != null) byToken.remove(oldToken);

        if (byToken.size() >= capacity) {
            removeExpired(now);
            if (byToken.size() >= capacity) {
                throw new PasswordlessException(PasswordlessException.Kind.UNAVAILABLE, "로그인 대기 저장소가 가득 참");
            }
        }

        long seconds = holdSeconds(termSeconds);
        String token = URL_ENCODER.encodeToString(randomBytes(32));
        byToken.put(token, new Pending(new PendingLogin(email, sessionId), now.plusSeconds(seconds)));
        tokenByEmail.put(emailKey, token);
        return token;
    }

    // 서빙 API가 준 유효 시간으로 실제 보관할 시간(초)을 정함
    // 화면에 알려 줄 남은 시간도 이 값을 써서 저장소와 어긋나지 않게 함
    public static long holdSeconds(long termSeconds) {
        return termSeconds > 0 ? Math.min(termSeconds, MAX_SECONDS) : DEFAULT_SECONDS;
    }

    // 결과 확인용: 지우지 않고 꺼내 본다 (만료됐으면 비어 있음)
    public synchronized Optional<PendingLogin> find(String token) {
        Pending pending = active(token, clock.instant());
        return Optional.ofNullable(pending).map(Pending::login);
    }

    // 승인(Y) 처리용: 꺼내면서 바로 지운다 → 같은 대기 토큰으로 로그인은 한 번만 성공
    public synchronized Optional<PendingLogin> consume(String token) {
        Pending pending = active(token, clock.instant());
        if (pending == null) return Optional.empty();
        delete(token, pending);
        return Optional.of(pending.login());
    }

    // 취소·거절·시간 초과 처리용: 지운다
    public synchronized void remove(String token) {
        if (token == null) return;
        Pending pending = byToken.get(token);
        if (pending != null) delete(token, pending);
    }

    @Scheduled(fixedDelay = 60_000)
    synchronized void removeExpired() {
        removeExpired(clock.instant());
    }

    synchronized int size() {
        return byToken.size();
    }

    // 만료된 대기는 꺼낼 때도 바로 지운다
    private Pending active(String token, Instant now) {
        if (token == null) return null;
        Pending pending = byToken.get(token);
        if (pending == null) return null;
        if (!now.isBefore(pending.expiresAt())) {
            delete(token, pending);
            return null;
        }
        return pending;
    }

    private void delete(String token, Pending pending) {
        byToken.remove(token);
        tokenByEmail.remove(emailKey(pending.login().email()), token);
    }

    private void removeExpired(Instant now) {
        requestedAt.values().removeIf(at -> !now.isBefore(at.plusSeconds(REQUEST_INTERVAL_SECONDS)));
        byToken.entrySet().removeIf(entry -> {
            boolean expired = !now.isBefore(entry.getValue().expiresAt());
            if (expired) tokenByEmail.remove(emailKey(entry.getValue().login().email()), entry.getKey());
            return expired;
        });
    }

    private static String emailKey(String email) {
        // 대소문자만 바꿔 승인 대기를 여러 개 만들 수 없게 묶음
        return email.toLowerCase(Locale.ROOT);
    }

    private byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }
}
