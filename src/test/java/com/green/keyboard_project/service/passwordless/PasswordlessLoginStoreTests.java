package com.green.keyboard_project.service.passwordless;

import com.green.keyboard_project.config.passwordless.PasswordlessException;
import com.green.keyboard_project.exceptions.TooManyRequestsException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.*;

/** 실행 시간을 직접 움직여 만료를 실시간 대기 없이 검증합니다. */
class PasswordlessLoginStoreTests {
    private static final String EMAIL = "owner@example.com";
    private final MutableClock clock = new MutableClock();
    private final PasswordlessLoginStore store = new PasswordlessLoginStore(clock, 3);

    @Test
    void saveReturnsRandomTokenAndKeepsSessionOnServer() {
        String token = store.save(EMAIL, "session-1", 60);

        assertThat(token).matches("[A-Za-z0-9_-]{43}").doesNotContain("session-1");
        assertThat(store.find(token)).hasValueSatisfying(login -> {
            assertThat(login.email()).isEqualTo(EMAIL);
            assertThat(login.sessionId()).isEqualTo("session-1");
            assertThat(login.toString()).doesNotContain(EMAIL).doesNotContain("session-1");
        });
        assertThat(store.find("unknown")).isEmpty();
        assertThat(store.find(null)).isEmpty();
    }

    @Test
    void sameEmailKeepsOnlyLatestPendingLogin() {
        String first = store.save(EMAIL, "session-1", 60);
        String second = store.save("OWNER@example.com", "session-2", 60);

        assertThat(store.find(first)).isEmpty();
        assertThat(store.find(second)).map(PasswordlessLoginStore.PendingLogin::sessionId).hasValue("session-2");
        assertThat(store.size()).isEqualTo(1);
    }

    @Test
    void consumeReturnsLoginOnlyOnce() {
        String token = store.save(EMAIL, "session-1", 60);

        assertThat(store.consume(token)).isPresent();
        assertThat(store.consume(token)).isEmpty();
        assertThat(store.find(token)).isEmpty();
    }

    @Test
    void removeDeletesPendingLoginAndAllowsNewRequest() {
        String token = store.save(EMAIL, "session-1", 60);
        store.remove(token);
        store.remove(null);

        assertThat(store.find(token)).isEmpty();
        assertThat(store.find(store.save(EMAIL, "session-2", 60))).isPresent();
    }

    @Test
    void pendingLoginExpiresAfterTerm() {
        String token = store.save(EMAIL, "session-1", 60);

        clock.advanceSeconds(59);
        assertThat(store.find(token)).isPresent();
        clock.advanceSeconds(1);
        assertThat(store.find(token)).isEmpty();
        assertThat(store.consume(token)).isEmpty();
    }

    @Test
    void termIsDefaultedAndCapped() {
        String noTerm = store.save("a@example.com", "s-a", 0);
        String tooLong = store.save("b@example.com", "s-b", 10_000);

        clock.advanceSeconds(PasswordlessLoginStore.DEFAULT_SECONDS);
        assertThat(store.find(noTerm)).isEmpty();
        assertThat(store.find(tooLong)).isPresent();
        clock.advanceSeconds(PasswordlessLoginStore.MAX_SECONDS - PasswordlessLoginStore.DEFAULT_SECONDS);
        assertThat(store.find(tooLong)).isEmpty();
    }

    @Test
    void scheduledCleanupRemovesExpiredLogins() {
        store.save("a@example.com", "s-a", 30);
        store.save("b@example.com", "s-b", 60);

        clock.advanceSeconds(30);
        store.removeExpired();

        assertThat(store.size()).isEqualTo(1);
    }

    @Test
    void fullStoreRejectsUntilExpiredLoginsAreCleaned() {
        store.save("a@example.com", "s-a", 30);
        store.save("b@example.com", "s-b", 30);
        store.save("c@example.com", "s-c", 30);

        assertThatThrownBy(() -> store.save("d@example.com", "s-d", 30))
                .isInstanceOf(PasswordlessException.class)
                .extracting(e -> ((PasswordlessException) e).getKind())
                .isEqualTo(PasswordlessException.Kind.UNAVAILABLE);

        clock.advanceSeconds(30);
        assertThat(store.find(store.save("d@example.com", "s-d", 30))).isPresent();
    }

    @Test
    void sameEmailCanRequestOnlyOncePerInterval() {
        store.reserveRequest(EMAIL);

        clock.advanceSeconds(10);
        assertThatThrownBy(() -> store.reserveRequest("OWNER@example.com"))
                .isInstanceOf(TooManyRequestsException.class)
                .extracting(e -> ((TooManyRequestsException) e).getRetryAfterSeconds())
                .isEqualTo(20L);
        // 다른 이메일은 영향 없음
        store.reserveRequest("other@example.com");

        clock.advanceSeconds(20);
        assertThatCode(() -> store.reserveRequest(EMAIL)).doesNotThrowAnyException();
    }

    @Test
    void releaseAllowsImmediateRetry() {
        store.reserveRequest(EMAIL);
        store.releaseRequest(EMAIL);

        assertThatCode(() -> store.reserveRequest(EMAIL)).doesNotThrowAnyException();
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advanceSeconds(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
