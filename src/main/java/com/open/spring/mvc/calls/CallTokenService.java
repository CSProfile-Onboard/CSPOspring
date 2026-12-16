package com.open.spring.mvc.calls;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.open.spring.mvc.person.Person;

/**
 * Passes into a call's room: who may join comes from CallRoomService, the safety rules from
 * CallPolicy with who is connected now (CallPresence), and the pass from GaleneTokens for Galène or
 * MeshRelay for the browsers' own calls (calls.media). Spring makes sure it knows who is in the room
 * first (CallMedia.ready), so the rules read who is really there.
 */
@Service
public class CallTokenService {

    /**
     * POST /api/calls/{id}/token's answer: where the video goes and the room's name there (Galène's
     * WebSocket and group, or "mesh" and the call's id), the pass, how long it lasts, whether this
     * person may moderate, which of the two carries the video, and for mesh the STUN and TURN servers
     * the browser uses (null for Galène).
     */
    public record JoinToken(String url, String group, String token, int expiresIn, boolean canModerate, String media,
            List<Map<String, Object>> iceServers) {

        static JoinToken galene(String url, String group, String token, int expiresIn, boolean canModerate) {
            return new JoinToken(url, group, token, expiresIn, canModerate, CallsProperties.GALENE, null);
        }
    }

    private final CallRoomService rooms;
    private final CallPresence presence;
    private final CallSupervisor supervisor;
    private final CallMedia moderators;
    private final CallsProperties properties;
    private final CallPolicySettings policy;

    public CallTokenService(CallRoomService rooms, CallPresence presence, CallSupervisor supervisor,
            CallMedia moderators, CallsProperties properties, CallPolicySettings policy) {
        this.rooms = rooms;
        this.presence = presence;
        this.supervisor = supervisor;
        this.moderators = moderators;
        this.properties = properties;
        this.policy = policy;
    }

    /**
     * A pass, or 403 with why the person waits (PAUSED while a moderator holds them), or 503
     * MEDIA_UNAVAILABLE while Galène isn't set up or doesn't answer.
     */
    public JoinToken tokenFor(Person person, long callId) {
        CallRoomEntity room = rooms.find(person, callId);
        CallsProperties.Galene galene = properties.getGalene();
        if (!properties.isMediaConfigured()) {
            throw new CallException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_UNAVAILABLE");
        }
        String roomName = room.getRoomName();
        CallParticipant joining = participant(person);
        if (supervisor.isHeld(roomName, joining.identity())) {
            throw new CallException(HttpStatus.FORBIDDEN, CallConnectionService.PAUSED);
        }
        moderators.ready(roomName);
        CallDecision decision = CallPolicy.decide(policy, presence.present(roomName), joining,
                presence.removed(roomName));
        if (decision.outcome() != CallDecision.Outcome.ALLOW) {
            throw new CallException(HttpStatus.FORBIDDEN, decision.reason());
        }
        boolean canModerate = CallPolicy.canModerate(policy, joining);
        if (properties.isMesh()) {
            String pass = mesh().issuePass(roomName, joining.identity());
            presence.rememberPass(joining);
            return new JoinToken("mesh", String.valueOf(room.getId()), pass, properties.getTokenTtlSeconds(), canModerate,
                    CallsProperties.MESH, properties.getMesh().iceServers());
        }
        presence.rememberPass(joining);
        String token = GaleneTokens.join(properties, joining.identity(), roomName);
        return JoinToken.galene(galene.endpoint(), galene.groupOf(roomName), token, properties.getTokenTtlSeconds(),
                canModerate);
    }

    /**
     * A pass for a room display: a classroom TV signed in as a moderator, which shows the shared
     * screen a moderator picks (CallModerationService.show). It may only watch (GaleneTokens.watch)
     * and has an identity of its own (CallIdentity.ofDisplay), so it is never the teacher in the
     * call, never counts as a person or a supervisor, and isn't on the room's list of people
     * (CallConnectionService). 403 NOT_A_MODERATOR or NOT_A_MEMBER, or 503 MEDIA_UNAVAILABLE, which is
     * also the answer for mesh calls: a display needs Galène, since browsers in a mesh only send to people.
     */
    public JoinToken displayFor(Person person, long callId) {
        if (policy.getModeratorRoles().stream().noneMatch(person::hasRole)) { // as CallModerationService
            throw new CallException(HttpStatus.FORBIDDEN, "NOT_A_MODERATOR");
        }
        CallRoomEntity room = rooms.find(person, callId);
        CallsProperties.Galene galene = properties.getGalene();
        if (properties.isMesh() || !galene.isConfigured()) {
            throw new CallException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_UNAVAILABLE");
        }
        String roomName = room.getRoomName();
        // Spring joins first: it names the display when it arrives, and Galène's autokick sends out
        // anyone in a room with no operator.
        moderators.ready(roomName);
        String identity = CallIdentity.ofDisplay(person.getUid(), galene.getKey());
        presence.rememberDisplay(identity);
        return JoinToken.galene(galene.endpoint(), galene.groupOf(roomName), GaleneTokens.watch(properties, identity, roomName),
                properties.getTokenTtlSeconds(), false);
    }

    /** Whether a moderator paused this person in this room; the page asks while it waits in the lobby. */
    public boolean isPaused(Person person, CallRoomEntity room) {
        if (!properties.isMediaConfigured()) {
            return false;
        }
        return supervisor.isHeld(room.getRoomName(), participant(person).identity());
    }

    /** The person as the rules see them: their identity in the call and the roles the rules name. */
    CallParticipant participant(Person person) {
        List<String> roles = person.getRoles() == null ? List.of() : person.getRoles();
        return new CallParticipant(CallIdentity.of(person.getUid(), properties.identityKey()), person.getUid(),
                Set.copyOf(CallPolicy.namedRoles(policy, roles)));
    }

    // The browsers' own calls; calls.media=mesh always wires MeshRelay as the CallMedia.
    private MeshRelay mesh() {
        if (moderators instanceof MeshRelay relay) {
            return relay;
        }
        throw new CallException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_UNAVAILABLE");
    }
}
