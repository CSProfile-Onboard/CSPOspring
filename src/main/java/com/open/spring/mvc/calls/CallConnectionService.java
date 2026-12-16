package com.open.spring.mvc.calls;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What a change in a call's room means, as what carries its video (CallMedia: GaleneModerators or MeshRelay) hears
 * it: presence, attendance and the room's state, the group chat's notice, the room's people
 * (CallDirectory), and then the safety rules (CallSupervisor, on its own thread). A call's start
 * and end are recorded in its chat (CallRecords). Each new
 * connection is checked first. Someone Spring gave no pass to is sent out to ask for one (REJOIN);
 * someone removed, paused, or whom the rules would make wait is sent out with that reason, so a
 * pass reused after things changed gets nobody in. A call ends a short while after its last person
 * leaves, so reloading the page doesn't end it. Rooms Spring didn't make are ignored. Attendance is a
 * record, not part of the rules: when it can't be written, the room carries on. A room display
 * (CallTokenService.displayFor) only watches: it is never counted, recorded, listed or checked, so
 * a classroom TV signed in as a teacher never stands in for the teacher.
 */
@Service
public class CallConnectionService implements GaleneEvents {

    /** How long an empty room stays live, so someone reloading the page doesn't end the call. */
    static final Duration FINISH_AFTER = Duration.ofSeconds(10);

    static final String REJOIN = "REJOIN";
    static final String PAUSED = "PAUSED";

    private static final Logger logger = LoggerFactory.getLogger(CallConnectionService.class);

    private final CallRoomJpaRepository rooms;
    private final CallPresence presence;
    private final CallAttendanceService attendance;
    private final CallSupervisor supervisor;
    private final CallDirectory directory;
    private final CallMedia moderators;
    private final CallEvents events;
    private final CallPolicySettings policy;
    private final CallsProperties properties;
    private final CallScheduler scheduler;
    private final CallRecords records;

    public CallConnectionService(CallRoomJpaRepository rooms, CallPresence presence, CallAttendanceService attendance,
            CallSupervisor supervisor, CallDirectory directory, CallMedia moderators, CallEvents events,
            CallPolicySettings policy, CallsProperties properties, CallScheduler scheduler, CallRecords records) {
        this.rooms = rooms;
        this.presence = presence;
        this.attendance = attendance;
        this.supervisor = supervisor;
        this.directory = directory;
        this.moderators = moderators;
        this.events = events;
        this.policy = policy;
        this.properties = properties;
        this.scheduler = scheduler;
        this.records = records;
    }

    /**
     * Spring caught up with the room: whoever it thought was here and isn't left, and whoever is new
     * arrives. A connection id Galène now gives to someone else counts as one leaving and one arriving.
     */
    @Override
    @Transactional
    public void synced(String roomName, Map<String, String> connections) {
        Optional<CallRoomEntity> found = rooms.findByRoomName(roomName);
        if (found.isEmpty()) {
            return;
        }
        CallRoomEntity room = found.get();
        Map<String, CallParticipant> known = presence.connections(roomName);
        boolean changed = false;
        for (Map.Entry<String, CallParticipant> was : known.entrySet()) {
            if (!was.getValue().identity().equals(connections.get(was.getKey()))) {
                changed |= depart(room, was.getKey(), was.getValue().identity());
            }
        }
        for (Map.Entry<String, String> now : connections.entrySet()) {
            CallParticipant was = known.get(now.getKey());
            if (was == null || !was.identity().equals(now.getValue())) {
                changed |= arrive(room, now.getKey(), now.getValue());
            }
        }
        if (changed) {
            announce(room);
        } else if (!presence.present(roomName).isEmpty()) {
            directory.publish(roomName); // a Galène that restarted has lost the room's list
        } else if (room.getState() == CallState.LIVE) {
            scheduleFinish(roomName); // live when Spring restarted, and nobody is there now
        }
    }

    @Override
    @Transactional
    public void joined(String roomName, String connection, String identity) {
        rooms.findByRoomName(roomName).ifPresent(room -> {
            if (arrive(room, connection, identity)) {
                announce(room);
            }
        });
    }

    @Override
    @Transactional
    public void left(String roomName, String connection, String identity) {
        rooms.findByRoomName(roomName).ifPresent(room -> {
            if (depart(room, connection, identity)) {
                announce(room);
            }
        });
    }

    /** A moderator ended the call: its people, holds and attendance end with it. */
    @Transactional
    public void finished(CallRoomEntity room) {
        presence.clear(room.getRoomName());
        endCall(room);
    }

    // What ending a call does once its people are cleared: holds, attendance, the room's state, the chat's notice and its record.
    private void endCall(CallRoomEntity room) {
        String roomName = room.getRoomName();
        supervisor.forget(roomName);
        attendance.roomFinished(room);
        if (room.getState() == CallState.LIVE) {
            room.setState(CallState.IDLE);
            room.setEndedAt(Instant.now());
            rooms.save(room);
            events.ended(room);
            records.ended(room);
        }
    }

    /** After Spring starts, it connects to every room it thinks is live, to catch up with who is in it. */
    @EventListener(ApplicationReadyEvent.class)
    public void watchLiveRooms() {
        if (!properties.isEnabled() || !properties.isMediaConfigured()) {
            return;
        }
        try {
            rooms.findByState(CallState.LIVE).forEach(room -> moderators.watch(room.getRoomName()));
        } catch (DataAccessException e) {
            logger.warn("Could not read the live call rooms to catch up with Galène: {}", e.getMessage());
        }
    }

    // A new connection: true when it counts as in the room, false when Spring sent it out or it is a display.
    private boolean arrive(CallRoomEntity room, String connection, String identity) {
        if (presence.isDisplay(identity)) {
            return false; // it only watches: the call, its people and its rules stay as they were
        }
        String roomName = room.getRoomName();
        CallParticipant who = presence.holderOf(identity);
        if (who == null) {
            who = recordedParticipant(room, identity); // in the room before Spring restarted
        }
        String refusal = refusal(roomName, identity, who);
        if (refusal != null) {
            moderators.kickConnection(roomName, connection, refusal);
            return false;
        }
        presence.joined(roomName, connection, who);
        CallParticipant joining = who;
        record(() -> attendance.joined(room, joining), roomName);
        if (room.getState() != CallState.LIVE) {
            room.setState(CallState.LIVE);
            room.setStartedAt(Instant.now());
            room.setEndedAt(null);
            rooms.save(room);
            records.started(room, joining);
        }
        return true;
    }

    // Who an open attendance row says this is. When it can't be read, nobody: they are sent out to ask for a pass.
    private CallParticipant recordedParticipant(CallRoomEntity room, String identity) {
        try {
            return attendance.openParticipant(room, identity).orElse(null);
        } catch (RuntimeException e) {
            logger.error("Attendance for call room {} could not be read", room.getRoomName(), e);
            return null;
        }
    }

    // Writes attendance; a failure is logged, and the rules and the room's people still hear about the change.
    private static void record(Runnable write, String roomName) {
        try {
            write.run();
        } catch (RuntimeException e) {
            logger.error("Attendance for call room {} could not be recorded", roomName, e);
        }
    }

    // Why this connection may not be in the room, or null when it may.
    private String refusal(String roomName, String identity, CallParticipant who) {
        if (who == null) {
            return REJOIN;
        }
        if (supervisor.isHeld(roomName, identity)) {
            return PAUSED;
        }
        CallDecision decision = CallPolicy.decide(policy, presence.present(roomName), who, presence.removed(roomName));
        return decision.outcome() == CallDecision.Outcome.ALLOW ? null : decision.reason();
    }

    // A connection that ended: true when it was counted, so something changed.
    private boolean depart(CallRoomEntity room, String connection, String identity) {
        String roomName = room.getRoomName();
        if (!presence.left(roomName, connection)) {
            return false;
        }
        if (!presence.isPresent(roomName, identity)) {
            record(() -> attendance.left(room, identity), roomName);
        }
        return true;
    }

    // Tells the rules, the group chat and the pages in the room who is here now.
    private void announce(CallRoomEntity room) {
        String roomName = room.getRoomName();
        int count = presence.present(roomName).size();
        supervisor.onPresenceChanged(roomName);
        events.live(room, count);
        directory.publish(roomName);
        if (count == 0) {
            scheduleFinish(roomName);
        }
    }

    private void scheduleFinish(String roomName) {
        long emptied = presence.version(roomName);
        scheduler.schedule(() -> finishIfEmpty(roomName, emptied), FINISH_AFTER);
    }

    // Runs on the scheduler: if nobody has joined or left since the room emptied, the call is over.
    private void finishIfEmpty(String roomName, long emptied) {
        try {
            Optional<CallRoomEntity> live = rooms.findByRoomName(roomName).filter(room -> room.getState() == CallState.LIVE);
            if (live.isPresent() && presence.clearIfEmptySince(roomName, emptied)) {
                endCall(live.get());
            }
        } catch (RuntimeException e) {
            logger.error("Call room {} could not be marked as ended", roomName, e);
        }
    }
}
