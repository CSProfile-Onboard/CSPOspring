package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/**
 * Who is connected to each room, by Galène connection (one browser tab). One person can connect
 * twice (two tabs), so presence counts people by identity.
 */
class CallPresenceTest {

    private static final CallParticipant ADA = new CallParticipant("id-ada", "ada", Set.of("ROLE_STUDENT"));
    private static final CallParticipant NIKO = new CallParticipant("id-niko", "niko", Set.of("ROLE_STUDENT"));

    private final CallPresence presence = new CallPresence();

    private Set<String> present(String room) {
        return presence.present(room).stream().map(CallParticipant::identity).collect(Collectors.toSet());
    }

    @Test
    void joinedPeopleArePresent() {
        presence.joined("room-1", "c1", ADA);
        presence.joined("room-1", "c2", NIKO);

        assertEquals(Set.of("id-ada", "id-niko"), present("room-1"));
        assertEquals(Set.of(), present("room-2"));
        assertTrue(presence.isPresent("room-1", "id-ada"));
        assertFalse(presence.isPresent("room-2", "id-ada"));
    }

    @Test
    void duplicateJoinIsIdempotent() {
        presence.joined("room-1", "c1", ADA);
        presence.joined("room-1", "c1", ADA);

        assertEquals(1, presence.present("room-1").size());
    }

    @Test
    void sameIdentityTwoConnectionsCountsOnceUntilBothLeave() {
        presence.joined("room-1", "c1", ADA);
        presence.joined("room-1", "c2", ADA);
        assertEquals(1, presence.present("room-1").size());

        presence.left("room-1", "c1");
        assertEquals(Set.of("id-ada"), present("room-1"));

        presence.left("room-1", "c2");
        assertEquals(Set.of(), present("room-1"));
    }

    @Test
    void leftSaysWhetherTheConnectionWasCounted() {
        presence.joined("room-1", "c1", ADA);

        assertTrue(presence.left("room-1", "c1"));
        assertFalse(presence.left("room-1", "c1"));
        assertFalse(presence.left("room-1", "c-refused"));
    }

    @Test
    void theRoomsConnectionsAreListedForCatchingUp() {
        presence.joined("room-1", "c1", ADA);
        presence.joined("room-1", "c2", NIKO);

        assertEquals(Map.of("c1", ADA, "c2", NIKO), presence.connections("room-1"));
        assertEquals(Map.of(), presence.connections("room-2"));
    }

    @Test
    void aPassRemembersWhoItWasMadeFor() {
        presence.rememberPass(ADA);

        assertEquals(ADA, presence.holderOf("id-ada"));
        assertNull(presence.holderOf("id-nobody"));
    }

    @Test
    void aFinishedRoomForgetsWhoWasInIt() {
        presence.joined("room-1", "c1", ADA);
        presence.markRemoved("room-1", "id-niko");

        presence.clear("room-1");

        assertEquals(Set.of(), present("room-1"));
        assertTrue(presence.removed("room-1").isEmpty());
    }

    @Test
    void anEmptyRoomIsClearedOnlyIfNobodyCameOrWentSinceItEmptied() {
        presence.joined("room-1", "c1", ADA);
        presence.left("room-1", "c1");
        long emptied = presence.version("room-1");
        presence.markRemoved("room-1", "id-niko");
        presence.joined("room-1", "c2", ADA);
        presence.left("room-1", "c2");

        assertFalse(presence.clearIfEmptySince("room-1", emptied), "Ada came and went since");
        assertEquals(Set.of("id-niko"), presence.removed("room-1"));

        assertTrue(presence.clearIfEmptySince("room-1", presence.version("room-1")));
        assertEquals(Set.of(), presence.removed("room-1"));
    }

    @Test
    void aRoomSomeoneIsInIsNeverClearedAsEmpty() {
        presence.joined("room-1", "c1", ADA);

        assertFalse(presence.clearIfEmptySince("room-1", presence.version("room-1")));
        assertTrue(presence.isPresent("room-1", "id-ada"));
    }

    @Test
    void removalIsPerRoom() {
        presence.markRemoved("room-1", "id-ada");

        assertEquals(Set.of("id-ada"), presence.removed("room-1"));
        assertTrue(presence.removed("room-2").isEmpty());
    }

    @Test
    void aDisplaysPassIsRememberedApartFromPeoplesPasses() {
        presence.rememberDisplay("id-display");

        assertTrue(presence.isDisplay("id-display"));
        assertFalse(presence.isDisplay("id-ada"));
        assertNull(presence.holderOf("id-display"));
    }

    @Test
    void theDisplayShowsOnePersonsShareUntilAModeratorChangesItOrTheCallEnds() {
        presence.joined("room-1", "c1", ADA);
        presence.joined("room-1", "c2", NIKO);
        assertTrue(presence.showIfPresent("room-1", "id-ada"));
        assertTrue(presence.showIfPresent("room-1", "id-niko"));
        assertEquals("id-niko", presence.shown("room-1"));
        assertNull(presence.shown("room-2"));

        assertFalse(presence.hide("room-1", "id-ada"), "Ada's share wasn't on it");
        assertEquals("id-niko", presence.shown("room-1"));
        assertTrue(presence.hide("room-1", "id-niko"));
        assertNull(presence.shown("room-1"));

        presence.showIfPresent("room-1", "id-ada");
        presence.clear("room-1");
        assertNull(presence.shown("room-1"));
    }

    @Test
    void aPickIsKeptOnlyForSomeoneInTheCall() {
        assertFalse(presence.showIfPresent("room-1", "id-ada"), "Ada isn't connected");
        assertNull(presence.shown("room-1"));

        // A pick that comes just after the call ended isn't kept for the room's next call.
        presence.joined("room-1", "c1", ADA);
        presence.clear("room-1");
        assertFalse(presence.showIfPresent("room-1", "id-ada"));
        assertNull(presence.shown("room-1"));
    }
}
