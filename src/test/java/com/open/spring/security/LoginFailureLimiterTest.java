package com.open.spring.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

/** Wrong passwords are capped per account and IP, without locking the student out elsewhere. */
class LoginFailureLimiterTest {

    private static final String IP = "10.0.0.1";

    /** A clock the test moves by hand. */
    private static final class TestClock extends Clock {
        private Instant now = Instant.parse("2026-12-15T08:00:00Z");

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private final TestClock clock = new TestClock();

    private LoginFailureLimiter limiter() {
        return new LoginFailureLimiter(3, 15, clock);
    }

    @Test
    void blocksAfterTheLastAllowedFailure() {
        LoginFailureLimiter limiter = limiter();
        for (int i = 0; i < 2; i++) limiter.recordFailure("toby", IP);
        assertFalse(limiter.isBlocked("toby", IP), "two of three failures still allows a try");
        limiter.recordFailure("toby", IP);
        assertTrue(limiter.isBlocked("toby", IP), "the third failure blocks");
    }

    @Test
    void uidCaseDoesNotDodgeTheCap() {
        LoginFailureLimiter limiter = limiter();
        limiter.recordFailure("Toby", IP);
        limiter.recordFailure("TOBY", IP);
        limiter.recordFailure("toby", IP);
        assertTrue(limiter.isBlocked("tObY", IP));
    }

    @Test
    void anotherIpOrAccountIsNotBlocked() {
        LoginFailureLimiter limiter = limiter();
        for (int i = 0; i < 3; i++) limiter.recordFailure("toby", IP);
        assertFalse(limiter.isBlocked("toby", "10.0.0.2"), "the student on their own machine can still log in");
        assertFalse(limiter.isBlocked("hop", IP), "other accounts from the same school IP are unaffected");
    }

    @Test
    void successClearsTheCount() {
        LoginFailureLimiter limiter = limiter();
        for (int i = 0; i < 2; i++) limiter.recordFailure("toby", IP);
        limiter.recordSuccess("toby", IP);
        limiter.recordFailure("toby", IP);
        assertFalse(limiter.isBlocked("toby", IP));
    }

    @Test
    void theLockLastsTheWholeWindow() {
        LoginFailureLimiter limiter = limiter();
        for (int i = 0; i < 3; i++) limiter.recordFailure("toby", IP);
        assertEquals(Duration.ofMinutes(15), limiter.lockRemaining("toby", IP));
        clock.advance(Duration.ofMinutes(14));
        assertTrue(limiter.isBlocked("toby", IP), "no wrong password comes back before the window ends");
        assertEquals(Duration.ofMinutes(1), limiter.lockRemaining("toby", IP));
        clock.advance(Duration.ofMinutes(1));
        assertFalse(limiter.isBlocked("toby", IP), "the lock ends with the window");
        assertEquals(Duration.ZERO, limiter.lockRemaining("toby", IP));
    }

    @Test
    void afterTheLockTheCountStartsOver() {
        LoginFailureLimiter limiter = limiter();
        for (int i = 0; i < 3; i++) limiter.recordFailure("toby", IP);
        clock.advance(Duration.ofMinutes(15));
        limiter.recordFailure("toby", IP);
        assertFalse(limiter.isBlocked("toby", IP), "one failure after the lock is not a new lock");
    }

    @Test
    void failuresOlderThanTheWindowAreForgotten() {
        LoginFailureLimiter limiter = limiter();
        for (int i = 0; i < 2; i++) limiter.recordFailure("toby", IP);
        clock.advance(Duration.ofMinutes(15));
        limiter.recordFailure("toby", IP);
        assertFalse(limiter.isBlocked("toby", IP), "two old failures and one new one do not lock");
    }

    @Test
    void notLockedHasNothingRemaining() {
        assertEquals(Duration.ZERO, limiter().lockRemaining("toby", IP));
    }
}
