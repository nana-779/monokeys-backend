package com.green.keyboard_project.service;

import com.green.keyboard_project.exceptions.TooManyRequestsException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

// 이메일 중복 확인 요청 횟수 제한 (계정 열거 완화)
// - 같은 IP에서 1분 안에 20번까지만 허용하고, 넘으면 그 1분이 끝날 때까지 429
// - 결과(사용 가능/중복)와 상관없이 모든 요청을 셈 (결과에 따라 다르게 세면 그 차이로 가입 여부가 드러남)
// - 기록은 서버 메모리에 저장 (서버 재시작 시 초기화, 서버 1대 기준)
// - 기록은 최대 MAX_ENTRIES개까지만 보관하고, 넘으면 가장 오래 안 쓰인 기록부터 지움 (메모리 고갈 방지)
@Service
public class EmailCheckRateLimiter {

    static final int MAX_REQUESTS = 20;
    static final Duration WINDOW = Duration.ofMinutes(1);
    // 보관할 수 있는 IP 기록의 최대 개수
    static final int MAX_ENTRIES = 10_000;

    public static final String LIMITED_MESSAGE = "이메일 확인 요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.";

    // IP별 기록: 1분 구간 안의 요청 횟수, 구간 시작 시각
    private record Window(int count, Instant startedAt) {
    }

    // accessOrder=true: 최근에 요청한 IP가 뒤로 감 → 넘치면 맨 앞(가장 오래 안 쓰인 것)을 지움
    private final Map<String, Window> windows = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Window> eldest) {
            return size() > MAX_ENTRIES;
        }
    };
    private final Clock clock;

    @Autowired
    public EmailCheckRateLimiter() {
        this(Clock.systemDefaultZone());
    }

    // 테스트에서 시간을 직접 움직이기 위한 생성자
    EmailCheckRateLimiter(Clock clock) {
        this.clock = clock;
    }

    // 중복 확인 직전에 호출: 한도 안이면 이번 요청을 1회 기록, 한도를 넘으면 남은 시간과 함께 429
    // - 확인과 기록을 한 번에(synchronized) 처리해서, 동시에 요청이 몰려도 20번까지만 통과하게 함
    public synchronized void acquire(String ip) {
        Instant now = clock.instant();
        String key = ip == null ? "" : ip;
        Window window = windows.get(key);

        // 처음 요청했거나 1분 구간이 끝났으면 새 구간을 1회부터 시작
        if (window == null || !now.isBefore(window.startedAt().plus(WINDOW))) {
            windows.put(key, new Window(1, now));
            return;
        }
        if (window.count() >= MAX_REQUESTS) {
            throw new TooManyRequestsException(LIMITED_MESSAGE, retryAfterSeconds(window, now));
        }
        windows.put(key, new Window(window.count() + 1, window.startedAt()));
    }

    // 구간이 끝날 때까지 남은 시간을 초 단위로 올림 (0초로 안내하지 않도록 최소 1초)
    private long retryAfterSeconds(Window window, Instant now) {
        long millis = Duration.between(now, window.startedAt().plus(WINDOW)).toMillis();
        return Math.max(1, (millis + 999) / 1000);
    }

    // 테스트에서 보관 중인 기록 수를 확인하기 위한 메서드
    synchronized int size() {
        return windows.size();
    }
}
