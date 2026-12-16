package com.open.spring.mvc.calls;

import java.util.Map;

/**
 * What carries a call's video, as the call services see it: Galène (GaleneModerators), or the
 * browsers themselves with Spring passing their connection messages (MeshRelay). calls.media picks
 * one. Either way Spring is the only one that may send someone out or name the room's people, and
 * what it hears about joins and leaves goes to GaleneEvents (CallConnectionService).
 */
public interface CallMedia {

    /**
     * Spring is about to give out a pass for this room: make sure it knows who is in the room, since
     * the safety rules read that. 503 MEDIA_UNAVAILABLE when it can't.
     */
    void ready(String room);

    /** A room Spring thinks is live after a restart: catch up with who is in it, without waiting. */
    void watch(String room);

    /** Sends every connection of this person out of the room with Spring's reason. False when it can't. */
    boolean kick(String room, String identity, String reason);

    /** Sends one connection out of the room with Spring's reason. False when it can't. */
    boolean kickConnection(String room, String connection, String reason);

    /** Hands every page in the room Spring's list of its people. False when it can't. */
    boolean publish(String room, Map<String, Object> people);

    /** Ends the call: everyone in the room is sent out with ENDED. */
    void end(String room);
}
