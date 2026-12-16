package com.open.spring.mvc.calls;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.open.spring.mvc.person.Person;

/**
 * What a moderator (a role in calls.policy.moderator-roles) can do in a call, through Spring's
 * connection to the room: pause someone, which sends them to the lobby until a moderator resumes
 * them; remove them; pick whose shared screen the room's display shows; or end the call. Galène can't take back a pass, so a pause or removal is kept
 * first, and Spring sends out anyone who joins with an old pass while it lasts (CallConnectionService).
 */
@Service
public class CallModerationService {

    private final CallRoomService rooms;
    private final CallPresence presence;
    private final CallSupervisor supervisor;
    private final CallDirectory directory;
    private final CallMedia moderators;
    private final CallConnectionService connections;
    private final CallsProperties properties;
    private final CallPolicySettings policy;

    public CallModerationService(CallRoomService rooms, CallPresence presence, CallSupervisor supervisor,
            CallDirectory directory, CallMedia moderators, CallConnectionService connections,
            CallsProperties properties, CallPolicySettings policy) {
        this.rooms = rooms;
        this.presence = presence;
        this.supervisor = supervisor;
        this.directory = directory;
        this.moderators = moderators;
        this.connections = connections;
        this.properties = properties;
        this.policy = policy;
    }

    /** 404 PARTICIPANT_NOT_FOUND unless they are connected; 503 MEDIA_UNAVAILABLE when Spring can't send them out. */
    public void pause(Person moderator, long callId, String identity) {
        String room = roomFor(moderator, callId).getRoomName();
        CallParticipant participant = presence.present(room).stream()
                .filter(present -> present.identity().equals(identity))
                .findFirst()
                .orElseThrow(() -> new CallException(HttpStatus.NOT_FOUND, "PARTICIPANT_NOT_FOUND"));
        boolean newHold = supervisor.hold(room, participant);
        if (!moderators.kick(room, identity, CallConnectionService.PAUSED)) {
            if (newHold) {
                supervisor.release(room, identity); // only this request's hold: an earlier pause stands
            }
            throw new CallException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_UNAVAILABLE");
        }
        directory.publish(room);
    }

    /**
     * Ends a moderator's pause, so the person's page gets a pass again: 404 PARTICIPANT_NOT_FOUND
     * when nobody paused them, or 409 with the reason (WAITING_FOR_SUPERVISOR) when the safety
     * rules would still keep them waiting; their pause is over either way.
     */
    public void resume(Person moderator, long callId, String identity) {
        String room = roomFor(moderator, callId).getRoomName();
        CallParticipant participant = supervisor.release(room, identity);
        if (participant == null) {
            throw new CallException(HttpStatus.NOT_FOUND, "PARTICIPANT_NOT_FOUND");
        }
        directory.publish(room);
        CallDecision decision = CallPolicy.decide(policy, presence.present(room), participant, presence.removed(room));
        if (decision.outcome() != CallDecision.Outcome.ALLOW) {
            throw new CallException(HttpStatus.CONFLICT, decision.reason());
        }
    }

    /** The person gets no new pass for this call; 503 MEDIA_UNAVAILABLE when Spring can't send them out, though the removal stands. */
    public void remove(Person moderator, long callId, String identity) {
        String room = roomFor(moderator, callId).getRoomName();
        presence.markRemoved(room, identity); // first, so it holds even while Galène is down
        supervisor.release(room, identity);
        boolean sentOut = !presence.isPresent(room, identity) || moderators.kick(room, identity, "REMOVED");
        directory.publish(room);
        if (!sentOut) {
            throw new CallException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_UNAVAILABLE");
        }
    }

    /**
     * Puts this person's shared screen on the room's display, in place of anyone's before: 404
     * PARTICIPANT_NOT_FOUND unless they are connected. The display shows it whenever they share,
     * until a moderator changes it or the call ends; nothing reaches the display until one picks.
     */
    public void show(Person moderator, long callId, String identity) {
        String room = roomFor(moderator, callId).getRoomName();
        if (!presence.showIfPresent(room, identity)) {
            throw new CallException(HttpStatus.NOT_FOUND, "PARTICIPANT_NOT_FOUND");
        }
        directory.publish(room);
    }

    /**
     * Takes this person's shared screen off the room's display, if it is the one on it. The room's
     * list goes out either way, so pressing again repairs a list that didn't reach the pages.
     */
    public void hide(Person moderator, long callId, String identity) {
        String room = roomFor(moderator, callId).getRoomName();
        presence.hide(room, identity);
        directory.publish(room);
    }

    /** Everyone in the room is sent out with ENDED, and the call ends. */
    public void end(Person moderator, long callId) {
        CallRoomEntity room = roomFor(moderator, callId);
        moderators.end(room.getRoomName());
        connections.finished(room);
    }

    private CallRoomEntity roomFor(Person moderator, long callId) {
        if (policy.getModeratorRoles().stream().noneMatch(moderator::hasRole)) {
            throw new CallException(HttpStatus.FORBIDDEN, "NOT_A_MODERATOR");
        }
        CallRoomEntity room = rooms.find(moderator, callId);
        if (!properties.isMediaConfigured()) {
            throw new CallException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_UNAVAILABLE");
        }
        return room;
    }
}
