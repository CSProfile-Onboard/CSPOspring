package com.open.spring.mvc.groups;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;

import com.open.spring.mvc.person.Person;

/**
 * "Who is typing" for a group chat, sent over REST so the name comes from the signed-in account rather than
 * from whatever a socket client claims (see the known issue about typingStart in docs/group-chat-architecture.md).
 * The frames are the typingStartServer and typingStopServer ones the socket path already sends, on
 * /topic/group/{id}, so every page that follows the group hears them the same way.
 *
 * Nothing is stored. A person's start signals are let through at most once per THROTTLE_MILLIS per group,
 * the same window direct messages use; a stop goes out only after a start that went out, so a stop with
 * nothing before it tells nobody anything.
 */
@Service
public class GroupChatTypingService {

    /** Start signals: at most one per person per group in this window. Matches DirectMessageService. */
    public static final long THROTTLE_MILLIS = 2000;
    private static final long ENTRY_MAX_AGE_MILLIS = 60_000;
    private static final int PRUNE_THRESHOLD = 1000;

    private final GroupChatRealtimeService realtimeService;
    /** "groupId:personId" -> millis of the last start signal let through. In memory only. */
    private final ConcurrentHashMap<String, Long> lastStart = new ConcurrentHashMap<>();
    private Clock clock = Clock.systemUTC();

    public GroupChatTypingService(GroupChatRealtimeService realtimeService) {
        this.realtimeService = realtimeService;
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** Tells the group {@code person} is typing. Returns whether the signal was broadcast. */
    public boolean started(Long groupId, Person person) {
        long now = clock.millis();
        boolean[] allowed = {false};
        lastStart.compute(key(groupId, person), (key, last) -> {
            if (last == null || now - last >= THROTTLE_MILLIS) {
                allowed[0] = true;
                return now;
            }
            return last;
        });
        if (!allowed[0]) {
            return false;
        }
        prune(now);
        realtimeService.publishTyping(groupId, person.getName(), true);
        return true;
    }

    /**
     * Tells the group {@code person} stopped typing (cleared the box, sent, or went idle). Forgets their last
     * start, so typing again shows at once. Returns whether the signal was broadcast.
     */
    public boolean stopped(Long groupId, Person person) {
        if (lastStart.remove(key(groupId, person)) == null) {
            return false;
        }
        realtimeService.publishTyping(groupId, person.getName(), false);
        return true;
    }

    private static String key(Long groupId, Person person) {
        return groupId + ":" + person.getId();
    }

    /** Keeps the throttle map from growing forever: drops stale entries once it is large. */
    private void prune(long now) {
        if (lastStart.size() > PRUNE_THRESHOLD) {
            lastStart.values().removeIf(last -> now - last > ENTRY_MAX_AGE_MILLIS);
        }
    }
}
