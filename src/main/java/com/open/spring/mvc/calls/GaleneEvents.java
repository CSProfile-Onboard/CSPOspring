package com.open.spring.mvc.calls;

import java.util.Map;

/**
 * What Spring hears from Galène about a call's room, through its moderator connection
 * (GaleneModerators); CallConnectionService acts on it. A connection is one browser tab, named by
 * Galène's client id; an identity is the person (CallIdentity), the sub of their pass.
 */
public interface GaleneEvents {

    /**
     * Spring is in the room and knows everyone in it, connection id to identity: after it first
     * joins, after a dropped connection is made again, or empty when Spring gave up reaching it.
     */
    void synced(String room, Map<String, String> connections);

    void joined(String room, String connection, String identity);

    void left(String room, String connection, String identity);
}
