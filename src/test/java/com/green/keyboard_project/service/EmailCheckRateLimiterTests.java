package com.green.keyboard_project.service;

import com.green.keyboard_project.exceptions.TooManyRequestsException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 시간을 직접 움직이며 이메일 중복 확인 요청 제한 규칙을 확인하는 단위 테스트
class EmailCheckRateLimiterTests {

    // 테스트용 시계: advance()로 시간을 앞으로 보낼 수 있음
    static class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-12-10T00:00:00Z");
        void advance(Duration duration) { now = now.plus(duration); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final MovableClock clock = new MovableClock();
    private final EmailCheckRateLimiter limiter = new EmailCheckRateLimiter(clock);
    private static final String IP = "203.0.113.1";

    private void requestTimes(String ip, int times) {
        for (int i = 0; i < times; i++) limiter.acquire(ip);
    }

    @Test
    void allowsUpToMaxRequestsThenRejects() {
        requestTimes(IP, EmailCheckRateLimiter.MAX_REQUESTS); // 20번까지는 통과

        // 21번째는 429 예외, 같은 시각이므로 1분(60초)을 기다려야 함
        assertThatThrownBy(() -> limiter.acquire(IP))
                .isInstanceOf(TooManyRequestsException.class)
                .hasMessage(EmailCheckRateLimiter.LIMITED_MESSAGE)
                .extracting(e -> ((TooManyRequestsException) e).getRetryAfterSeconds())
                .isEqualTo(60L);
    }

    @Test
    void retryAfterCountsDownAndUnlocksWhenWindowEnds() {
        requestTimes(IP, EmailCheckRateLimiter.MAX_REQUESTS);

        // 구간 시작 40초 뒤: 남은 시간 20초
        clock.advance(Duration.ofSeconds(40));
        assertThatThrownBy(() -> limiter.acquire(IP))
                .extracting(e -> ((TooManyRequestsException) e).getRetryAfterSeconds())
                .isEqualTo(20L);

        // 구간 시작 1분 뒤: 새 구간이 시작되어 다시 허용
        clock.advance(Duration.ofSeconds(20));
        assertThatCode(() -> limiter.acquire(IP)).doesNotThrowAnyException();
    }

    @Test
    void retryAfterIsRoundedUpToAtLeastOneSecond() {
        requestTimes(IP, EmailCheckRateLimiter.MAX_REQUESTS);

        // 0.5초 남았을 때 0초가 아니라 1초로 안내
        clock.advance(Duration.ofMillis(59_500));
        assertThatThrownBy(() -> limiter.acquire(IP))
                .extracting(e -> ((TooManyRequestsException) e).getRetryAfterSeconds())
                .isEqualTo(1L);
    }

    @Test
    void countsEachIpSeparately() {
        requestTimes(IP, EmailCheckRateLimiter.MAX_REQUESTS);
        assertThatThrownBy(() -> limiter.acquire(IP)).isInstanceOf(TooManyRequestsException.class);

        // 다른 IP는 영향을 받지 않음
        assertThatCode(() -> limiter.acquire("203.0.113.2")).doesNotThrowAnyException();
    }

    @Test
    void concurrentRequestsPassOnlyUpToLimit() throws Exception {
        // 같은 IP로 100개 요청이 동시에 와도 20개만 통과해야 함 (확인과 기록을 한 번에 처리)
        int threads = 100;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger passed = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        limiter.acquire(IP);
                        passed.incrementAndGet();
                    } catch (TooManyRequestsException ignored) {
                        // 한도를 넘은 요청
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) future.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(passed.get()).isEqualTo(EmailCheckRateLimiter.MAX_REQUESTS);
    }

    @Test
    void keepsAtMostMaxEntriesEvenWithManyIps() {
        // IP를 상한보다 많이 바꿔 보내도 기록 수는 상한을 넘지 않음 (메모리 고갈 방지)
        for (int i = 0; i < EmailCheckRateLimiter.MAX_ENTRIES + 100; i++) {
            limiter.acquire("ip-" + i);
        }
        assertThat(limiter.size()).isEqualTo(EmailCheckRateLimiter.MAX_ENTRIES);
    }
}
