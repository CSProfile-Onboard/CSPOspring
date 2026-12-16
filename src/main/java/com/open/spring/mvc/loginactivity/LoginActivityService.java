package com.open.spring.mvc.loginactivity;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Records sign-in attempts on an account and reads them back for its owner. Recording never
 * stops a sign-in: a database error is only logged. Events older than KEEP are dropped when the
 * account's next one is recorded, so the table holds a few months per account at most.
 */
@Service
public class LoginActivityService {

    static final Duration KEEP = Duration.ofDays(90);
    static final int USER_AGENT_MAX = 255;

    private static final Logger logger = LoggerFactory.getLogger(LoginActivityService.class);

    private final LoginEventJpaRepository repository;
    private final Clock clock;

    @Autowired
    public LoginActivityService(LoginEventJpaRepository repository) {
        this(repository, Clock.systemUTC());
    }

    LoginActivityService(LoginEventJpaRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /** Records one attempt on uid (an account that exists) with outcome, one of LoginEventEntity's. */
    public void record(String uid, String outcome, String userAgent) {
        try {
            Instant now = clock.instant();
            repository.save(new LoginEventEntity(uid, now, outcome, trim(userAgent)));
            repository.deleteByUidAndHappenedAtBefore(uid, now.minus(KEEP));
        } catch (RuntimeException e) {
            logger.warn("Could not record a sign-in attempt: {}", e.getMessage());
        }
    }

    /**
     * The account's latest attempts, newest first, and how many failures its owner has not seen:
     * {"events": [{"at", "outcome", "userAgent"}], "unseenFailures": n}.
     */
    public Map<String, Object> activity(String uid) {
        List<Map<String, Object>> events = repository.findTop20ByUidOrderByHappenedAtDesc(uid).stream()
                .map(LoginActivityService::describe)
                .toList();
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("events", events);
        answer.put("unseenFailures", repository.countByUidAndSeenFalse(uid));
        return answer;
    }

    /** Marks every failure on the account as seen. */
    public void markSeen(String uid) {
        repository.markSeen(uid);
    }

    private static Map<String, Object> describe(LoginEventEntity event) {
        Map<String, Object> described = new LinkedHashMap<>();
        described.put("at", event.getHappenedAt().toString());
        described.put("outcome", event.getOutcome());
        described.put("userAgent", event.getUserAgent());
        return described;
    }

    private static String trim(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) return null;
        return userAgent.length() > USER_AGENT_MAX ? userAgent.substring(0, USER_AGENT_MAX) : userAgent;
    }
}
