package com.open.spring.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Caps wrong passwords per account per IP. RateLimitFilter caps /authenticate per IP only
 * (300 a minute, so a class behind one school IP can log in at once), which still lets one
 * machine try hundreds of passwords a minute on a single account.
 *
 * The key is uid plus IP, so someone guessing from another machine cannot lock the real
 * student out. Failures count for one window from the first of them; the last allowed failure
 * locks the account on that IP for a whole window, and lockRemaining() says how long is left so
 * the login page can show it. A successful login clears the count.
 */
@Component
public class LoginFailureLimiter {

    // Bounds memory when uids that do not exist are tried; clearing only forgets old failures.
    private static final int MAX_TRACKED = 10_000;

    private final int maxFailures;
    private final Duration window;
    private final Clock clock;
    private final Map<String, Failures> failures = new ConcurrentHashMap<>();

    // The wrong passwords counted since `since`, and when set, the end of the lock they caused.
    private record Failures(int count, Instant since, Instant lockedUntil) {
        boolean over(Instant now, Duration window) {
            Instant end = lockedUntil != null ? lockedUntil : since.plus(window);
            return !now.isBefore(end);
        }
    }

    @Autowired
    public LoginFailureLimiter(
            @Value("${security.rate-limit.login-failures-per-account:10}") int maxFailures,
            @Value("${security.rate-limit.login-failure-window-minutes:15}") int windowMinutes) {
        this(maxFailures, windowMinutes, Clock.systemUTC());
    }

    LoginFailureLimiter(int maxFailures, int windowMinutes, Clock clock) {
        this.maxFailures = maxFailures;
        this.window = Duration.ofMinutes(windowMinutes);
        this.clock = clock;
    }

    /** True when this uid has used up its wrong passwords from this IP; skip the password check. */
    public boolean isBlocked(String uid, String ip) {
        return !lockRemaining(uid, ip).isZero();
    }

    /** How long this uid stays locked on this IP; zero when it is not locked. */
    public Duration lockRemaining(String uid, String ip) {
        String key = key(uid, ip);
        Failures entry = failures.get(key);
        if (entry == null || entry.lockedUntil() == null) return Duration.ZERO;
        Duration left = Duration.between(clock.instant(), entry.lockedUntil());
        if (left.isNegative() || left.isZero()) {
            failures.remove(key, entry);
            return Duration.ZERO;
        }
        return left;
    }

    public void recordFailure(String uid, String ip) {
        if (failures.size() >= MAX_TRACKED) {
            failures.clear();
        }
        Instant now = clock.instant();
        failures.compute(key(uid, ip), (key, entry) -> {
            if (entry == null || entry.over(now, window)) entry = new Failures(0, now, null);
            if (entry.lockedUntil() != null) return entry;  // already locked: the lock is not extended
            int count = entry.count() + 1;
            return new Failures(count, entry.since(), count >= maxFailures ? now.plus(window) : null);
        });
    }

    public void recordSuccess(String uid, String ip) {
        failures.remove(key(uid, ip));
    }

    private static String key(String uid, String ip) {
        return uid.toLowerCase(Locale.ROOT) + "|" + ip;
    }
}
