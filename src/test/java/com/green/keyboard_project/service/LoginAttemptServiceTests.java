package com.green.keyboard_project.service;

import com.green.keyboard_project.exceptions.TooManyLoginAttemptsException;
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

// 시간을 직접 움직이며 잠금·해제 규칙을 확인하는 단위 테스트
class LoginAttemptServiceTests {

    // 테스트용 시계: advance()로 시간을 앞으로 보낼 수 있음
    static class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-11-29T00:00:00Z");
        void advance(Duration duration) { now = now.plus(duration); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final MovableClock clock = new MovableClock();
    private final LoginAttemptService service = new LoginAttemptService(clock);
    private static final String EMAIL = "lock@example.com";

    private void failTimes(String email, int times) {
        for (int i = 0; i < times; i++) service.recordFailure(email);
    }

    @Test
    void locksAfterFiveFailures() {
        failTimes(EMAIL, 4);
        assertThatCode(() -> service.checkNotLocked(EMAIL)).doesNotThrowAnyException();

        service.recordFailure(EMAIL); // 5번째
        assertThatThrownBy(() -> service.checkNotLocked(EMAIL))
                .isInstanceOf(TooManyLoginAttemptsException.class)
                .hasMessage(LoginAttemptService.LOCKED_MESSAGE);
    }

    @Test
    void unlocksAfterFiveMinutes() {
        failTimes(EMAIL, 5);
        clock.advance(Duration.ofMinutes(4).plusSeconds(59));
        assertThatThrownBy(() -> service.checkNotLocked(EMAIL)).isInstanceOf(TooManyLoginAttemptsException.class);

        clock.advance(Duration.ofSeconds(1)); // 정확히 5분 경과
        assertThatCode(() -> service.checkNotLocked(EMAIL)).doesNotThrowAnyException();

        // 풀린 뒤에는 처음부터 다시 셈: 한 번 틀려도 바로 잠기지 않음
        service.recordFailure(EMAIL);
        assertThatCode(() -> service.checkNotLocked(EMAIL)).doesNotThrowAnyException();
    }

    @Test
    void failuresOlderThanFifteenMinutesAreForgotten() {
        failTimes(EMAIL, 4);
        clock.advance(Duration.ofMinutes(16));
        service.recordFailure(EMAIL); // 15분이 지났으므로 1번째로 다시 셈
        assertThatCode(() -> service.checkNotLocked(EMAIL)).doesNotThrowAnyException();
    }

    @Test
    void successResetsFailures() {
        failTimes(EMAIL, 4);
        service.reset(EMAIL);
        service.recordFailure(EMAIL);
        assertThatCode(() -> service.checkNotLocked(EMAIL)).doesNotThrowAnyException();
    }

    // ===== tryAttempt: 비밀번호 비교 전에 시도를 미리 세는 방식 =====

    private static final String KEY = "password-confirm:7";

    @Test
    void tryAttemptAllowsFiveThenLocksWithGivenMessage() {
        for (int i = 0; i < LoginAttemptService.MAX_FAILURES; i++) {
            assertThatCode(() -> service.tryAttempt(KEY, "다른 문구")).doesNotThrowAnyException();
        }
        // 5번 시도한 뒤에는 넘긴 문구로 429
        assertThatThrownBy(() -> service.tryAttempt(KEY, "다른 문구"))
                .isInstanceOf(TooManyLoginAttemptsException.class)
                .hasMessage("다른 문구");
        // 다른 키(이메일)에는 영향 없음
        assertThatCode(() -> service.checkNotLocked(EMAIL)).doesNotThrowAnyException();
    }

    @Test
    void tryAttemptReturnsCumulativeCount() {
        assertThat(service.tryAttempt(KEY, "잠김")).isEqualTo(1);
        assertThat(service.tryAttempt(KEY, "잠김")).isEqualTo(2);
        assertThat(service.tryAttempt(KEY, "잠김")).isEqualTo(3);

        service.reset(KEY);                                        // 비밀번호가 맞았을 때
        assertThat(service.tryAttempt(KEY, "잠김")).isEqualTo(1);  // 처음부터 다시

        clock.advance(Duration.ofMinutes(16));                     // 15분 넘게 지나면
        assertThat(service.tryAttempt(KEY, "잠김")).isEqualTo(1);  // 기록이 만료돼 다시 1
    }

    @Test
    void resetAfterSuccessfulAttemptClearsCount() {
        for (int i = 0; i < 4; i++) service.tryAttempt(KEY, "잠김");
        service.reset(KEY); // 비밀번호가 맞았을 때
        for (int i = 0; i < 4; i++) service.tryAttempt(KEY, "잠김");
        assertThatCode(() -> service.tryAttempt(KEY, "잠김")).doesNotThrowAnyException();
    }

    @Test
    void concurrentAttemptsPassAtMostFiveTimes() throws Exception {
        // 요청 20개를 동시에 출발시켜도 비밀번호 비교까지 갈 수 있는 건 정확히 5개
        int requests = 20;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger passed = new AtomicInteger();
        List<Future<?>> results = new ArrayList<>();
        try {
            for (int i = 0; i < requests; i++) {
                results.add(pool.submit(() -> {
                    start.await(); // 모든 스레드가 준비될 때까지 기다렸다가 한꺼번에 출발
                    try {
                        service.tryAttempt(KEY, "잠김");
                        passed.incrementAndGet();
                    } catch (TooManyLoginAttemptsException ignored) {
                        // 잠겨서 거절된 요청
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> result : results) result.get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(passed.get()).isEqualTo(LoginAttemptService.MAX_FAILURES);
    }

    @Test
    void emailIsComparedIgnoringCaseAndSpaces() {
        failTimes("Lock@Example.com ", 5);
        assertThatThrownBy(() -> service.checkNotLocked(EMAIL)).isInstanceOf(TooManyLoginAttemptsException.class);
    }

    @Test
    void keepsAtMostMaxEntriesEvenWithManyFakeEmails() {
        // 가짜 이메일을 상한보다 많이 보내도 기록 수는 상한을 넘지 않음 (메모리 고갈 방지)
        for (int i = 0; i < LoginAttemptService.MAX_ENTRIES + 100; i++) {
            service.recordFailure("fake" + i + "@example.com");
        }
        assertThat(service.size()).isEqualTo(LoginAttemptService.MAX_ENTRIES);
    }

    @Test
    void recentlyUsedEmailSurvivesWhenOldEntriesAreRemoved() {
        // 공격받는 이메일은 계속 시도되어 최근 기록으로 남고, 오래된 가짜 이메일이 먼저 지워짐
        failTimes(EMAIL, 4);
        for (int i = 0; i < LoginAttemptService.MAX_ENTRIES - 1; i++) {
            service.recordFailure("fake" + i + "@example.com");
        }
        service.recordFailure(EMAIL); // 5번째 실패 → 잠금, 가장 최근 기록이 됨
        for (int i = 0; i < 100; i++) {
            service.recordFailure("more" + i + "@example.com");
        }
        assertThatThrownBy(() -> service.checkNotLocked(EMAIL)).isInstanceOf(TooManyLoginAttemptsException.class);
    }
}
