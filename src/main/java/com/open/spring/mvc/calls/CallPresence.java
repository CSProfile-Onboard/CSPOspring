package com.open.spring.mvc.calls;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

/**
 * Who is connected to each room right now, and who was removed from it, in memory (like
 * GroupChatPresenceService), filled from what Spring's connection to each room hears
 * (CallConnectionService). Galène names each connection (one browser tab) by its client id, and
 * one person can have two, so people are counted once by identity. It also remembers who each pass
 * Spring gave out was made for, since Galène names a person only by their identity, which can't be
 * turned back into a uid. A room display (a classroom TV) watches with a pass of its own and is
 * never one of the room's people; a moderator picks whose shared screen it shows.
 */
@Component
public class CallPresence {

    private final Map<String, Map<String, CallParticipant>> connections = new HashMap<>();
    private final Map<String, Set<String>> removedIdentities = new HashMap<>();
    private final Map<String, CallParticipant> passHolders = new HashMap<>();
    private final Map<String, Long> versions = new HashMap<>(); // goes up with every join and leave, never reset
    private final Set<String> displays = new HashSet<>(); // identities of room displays' passes
    private final Map<String, String> shown = new HashMap<>(); // room -> whose shared screen is on its display

    public synchronized void joined(String room, String connection, CallParticipant participant) {
        connections.computeIfAbsent(room, key -> new LinkedHashMap<>()).put(connection, participant);
        changed(room);
    }

    /** True when the connection was counted; false for one Spring sent out on joining, or one already gone. */
    public synchronized boolean left(String room, String connection) {
        Map<String, CallParticipant> inRoom = connections.get(room);
        boolean counted = inRoom != null && inRoom.remove(connection) != null;
        if (counted) {
            changed(room);
        }
        return counted;
    }

    /** A number that goes up whenever someone joins or leaves the room, to tell later whether anyone did. */
    public synchronized long version(String room) {
        return versions.getOrDefault(room, 0L);
    }

    /** Everyone connected to the room, once each however many connections they have. */
    public synchronized Collection<CallParticipant> present(String room) {
        Map<String, CallParticipant> byIdentity = new LinkedHashMap<>();
        connections.getOrDefault(room, Map.of()).values()
                .forEach(participant -> byIdentity.putIfAbsent(participant.identity(), participant));
        return List.copyOf(byIdentity.values());
    }

    public synchronized boolean isPresent(String room, String identity) {
        return connections.getOrDefault(room, Map.of()).values().stream()
                .anyMatch(participant -> participant.identity().equals(identity));
    }

    /** The room's connections, connection id to person, to compare with Galène's list when Spring catches up. */
    public synchronized Map<String, CallParticipant> connections(String room) {
        return Map.copyOf(connections.getOrDefault(room, Map.of()));
    }

    public synchronized void markRemoved(String room, String identity) {
        removedIdentities.computeIfAbsent(room, key -> new HashSet<>()).add(identity);
    }

    public synchronized Set<String> removed(String room) {
        return Set.copyOf(removedIdentities.getOrDefault(room, Set.of()));
    }

    /** Spring gave this person a pass: remember whose identity it is and the roles the rules name. */
    public synchronized void rememberPass(CallParticipant participant) {
        passHolders.put(participant.identity(), participant);
    }

    /** Who the latest pass with this identity was made for, or null if Spring restarted since. */
    public synchronized CallParticipant holderOf(String identity) {
        return passHolders.get(identity);
    }

    /** The call ended: its connections, removals and the share on its display end with it. */
    public synchronized void clear(String room) {
        connections.remove(room);
        removedIdentities.remove(room);
        shown.remove(room);
    }

    /**
     * Clears the room as clear does, but only while nobody is in it and nobody has joined or left
     * since version. It checks and clears in one step, so someone joining just then isn't wiped.
     */
    public synchronized boolean clearIfEmptySince(String room, long version) {
        if (!connections.getOrDefault(room, Map.of()).isEmpty() || version(room) != version) {
            return false;
        }
        clear(room);
        return true;
    }

    private void changed(String room) {
        versions.merge(room, 1L, Long::sum);
    }

    /** Spring gave a room display (a classroom TV) a watch-only pass with this identity. */
    public synchronized void rememberDisplay(String identity) {
        displays.add(identity);
    }

    /** Whether this identity is a room display's: it watches the call without being a person in it. */
    public synchronized boolean isDisplay(String identity) {
        return displays.contains(identity);
    }

    /**
     * A moderator put this person's shared screen on the room's display, in place of anyone's before:
     * true when they are connected. It checks and picks in one step, so a pick that comes just as the
     * call ends (clear) isn't kept for the room's next call.
     */
    public synchronized boolean showIfPresent(String room, String identity) {
        if (!isPresent(room, identity)) {
            return false;
        }
        shown.put(room, identity);
        return true;
    }

    /** Takes this person's shared screen off the room's display: true when it was the one on it. */
    public synchronized boolean hide(String room, String identity) {
        return shown.remove(room, identity);
    }

    /** Whose shared screen a moderator put on the room's display, or null. */
    public synchronized String shown(String room) {
        return shown.get(room);
    }
}
