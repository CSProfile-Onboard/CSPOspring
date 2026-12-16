package com.open.spring.mvc.calls;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Keeps the safety rules during a call. After each change in who is connected it sends out the
 * people CallPolicy.mustPause names (a mentor left with students and no teacher), at once or after
 * calls.policy.supervisor-grace-seconds, with the reason WAITING_FOR_SUPERVISOR: their page goes
 * back to the lobby and waits for a teacher, as a mentor asking to join would. It also keeps who a
 * moderator paused (held): they wait in the lobby and get no pass until a moderator resumes them.
 * The work runs on CallScheduler, and a kick Spring couldn't send is tried again in a few seconds.
 */
@Service
public class CallSupervisor {

    static final Duration RETRY_AFTER_FAILURE = Duration.ofSeconds(5);
    static final String WAITING_FOR_SUPERVISOR = "WAITING_FOR_SUPERVISOR";

    private static final Logger logger = LoggerFactory.getLogger(CallSupervisor.class);

    /** What Spring keeps about one room. */
    private static final class Watch {
        final Map<String, CallParticipant> held = new LinkedHashMap<>();
        Instant unsupervisedSince;
    }

    private final CallPresence presence;
    private final CallPolicySettings policy;
    private final CallMedia moderators;
    private final CallScheduler scheduler;
    private final Clock clock;
    private final Map<String, Watch> watches = new HashMap<>();

    @Autowired
    public CallSupervisor(CallPresence presence, CallPolicySettings policy, CallMedia moderators,
            CallScheduler scheduler) {
        this(presence, policy, moderators, scheduler, Clock.systemUTC());
    }

    CallSupervisor(CallPresence presence, CallPolicySettings policy, CallMedia moderators,
            CallScheduler scheduler, Clock clock) {
        this.presence = presence;
        this.policy = policy;
        this.moderators = moderators;
        this.scheduler = scheduler;
        this.clock = clock;
    }

    /** Called after a join or leave changes who is in the room; the kicks run on the scheduler. */
    public void onPresenceChanged(String room) {
        scheduler.schedule(() -> reconcile(room), Duration.ZERO);
    }

    /**
     * A moderator paused this person: they get no pass for the room until release. True unless an
     * earlier pause already held them.
     */
    public synchronized boolean hold(String room, CallParticipant participant) {
        return watch(room).held.put(participant.identity(), participant) == null;
    }

    /** Ends a moderator's pause: the person who was held, or null if nobody was. */
    public synchronized CallParticipant release(String room, String identity) {
        Watch watch = watches.get(room);
        return watch == null ? null : watch.held.remove(identity);
    }

    public synchronized boolean isHeld(String room, String identity) {
        Watch watch = watches.get(room);
        return watch != null && watch.held.containsKey(identity);
    }

    /** Everyone a moderator paused in this room; they wait in the lobby. */
    public synchronized List<CallParticipant> held(String room) {
        Watch watch = watches.get(room);
        return watch == null ? List.of() : List.copyOf(watch.held.values());
    }

    /** The call ended, so nobody in it needs watching or holding. */
    public synchronized void forget(String room) {
        watches.remove(room);
    }

    void reconcile(String room) {
        List<String> due = due(room);
        // The kicks go out without the lock, so a slow socket holds up only this thread, not a pass
        // request or a moderator.
        boolean failed = false;
        for (String identity : due) {
            if (!moderators.kick(room, identity, WAITING_FOR_SUPERVISOR)) {
                failed = true;
            }
        }
        if (failed) {
            logger.warn("Spring isn't in call room {} right now, so it will send a mentor out again in {} s", room,
                    RETRY_AFTER_FAILURE.toSeconds());
            scheduler.schedule(() -> reconcile(room), RETRY_AFTER_FAILURE);
        }
    }

    // Who the rules send out now: nobody while the grace lasts, with a check scheduled for its end.
    private synchronized List<String> due(String room) {
        Set<String> byRules = CallPolicy.mustPause(policy, presence.present(room));
        Watch watch = watch(room);
        if (byRules.isEmpty()) {
            watch.unsupervisedSince = null;
            return List.of();
        }
        Instant now = clock.instant();
        if (watch.unsupervisedSince == null) {
            watch.unsupervisedSince = now;
        }
        Instant graceEnds = watch.unsupervisedSince.plusSeconds(policy.getSupervisorGraceSeconds());
        if (now.isBefore(graceEnds)) {
            scheduler.schedule(() -> reconcile(room), Duration.between(now, graceEnds));
            return List.of();
        }
        return byRules.stream().sorted().toList();
    }

    private Watch watch(String room) {
        return watches.computeIfAbsent(room, key -> new Watch());
    }
}
