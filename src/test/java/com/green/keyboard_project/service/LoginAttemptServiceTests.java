package com.green.keyboard_project.service;

import com.green.keyboard_project.exceptions.TooManyLoginAttemptsException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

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

    @Test
    void emailIsComparedIgnoringCaseAndSpaces() {
        failTimes("Lock@Example.com ", 5);
        assertThatThrownBy(() -> service.checkNotLocked(EMAIL)).isInstanceOf(TooManyLoginAttemptsException.class);
    }
}
