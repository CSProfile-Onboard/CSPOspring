package com.open.spring.mvc.calls;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.stereotype.Component;

import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * The room's people, which Spring hands every page in the room through Galène, as the room's group
 * data: only its operator (Spring) can set that. Each person, by identity, has their name, the
 * roles the rules name, whether a moderator paused them, and whether a moderator put their shared
 * screen on the room's display (onDisplay). A display isn't a person, so it is never listed.
 * Galène itself names a person only by
 * identity, so pages read names and labels from this list and never from what a browser says about
 * itself. People a moderator paused stay on the list while they wait in the lobby, so a moderator
 * can resume or remove them. Uids stay in Spring.
 */
@Component
public class CallDirectory {

    private final CallPresence presence;
    private final CallSupervisor supervisor;
    private final CallMedia moderators;
    private final PersonJpaRepository people;
    private final CallPolicySettings policy;
    private final Map<String, Sends> sends = new ConcurrentHashMap<>();

    public CallDirectory(CallPresence presence, CallSupervisor supervisor, CallMedia moderators,
            PersonJpaRepository people, CallPolicySettings policy) {
        this.presence = presence;
        this.supervisor = supervisor;
        this.moderators = moderators;
        this.people = people;
        this.policy = policy;
    }

    /**
     * Sends the room's list to every page in it. Spring not being in the room is fine: it sends the
     * list when it joins. Galène's events and moderators' requests build lists on different threads,
     * and a slow one could go out after a newer one, so each list takes a number before it reads
     * anything, and a list numbered before one already sent is dropped: that one read newer state.
     */
    public void publish(String room) {
        Sends order = sends.computeIfAbsent(room, key -> new Sends());
        long number = order.taken.incrementAndGet();
        Map<String, Object> list = new LinkedHashMap<>();
        String shown = presence.shown(room);
        presence.present(room).forEach(participant -> list.put(participant.identity(), entry(participant, false, shown)));
        supervisor.held(room).forEach(participant -> list.put(participant.identity(), entry(participant, true, shown)));
        synchronized (order) {
            if (number < order.sent) {
                return;
            }
            order.sent = number;
            moderators.publish(room, list);
        }
    }

    private Map<String, Object> entry(CallParticipant participant, boolean paused, String shown) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", nameOf(participant.uid()));
        entry.put("roles", CallPolicy.namedRoles(policy, participant.roles()));
        entry.put("paused", paused);
        entry.put("onDisplay", participant.identity().equals(shown));
        return entry;
    }

    private String nameOf(String uid) {
        Person person = uid == null ? null : people.findByUid(uid);
        return person == null || person.getName() == null ? "" : person.getName();
    }

    /** One room's lists: the last number a list took, and the number of the newest list sent. */
    private static final class Sends {
        private final AtomicLong taken = new AtomicLong();
        private long sent; // guarded by this
    }
}
