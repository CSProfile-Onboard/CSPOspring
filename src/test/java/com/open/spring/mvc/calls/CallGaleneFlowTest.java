package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.open.spring.mvc.calls.GaleneModeratorsTest.FakeGalene;
import com.open.spring.mvc.person.Person;

/**
 * The call services over Spring's real connection to a stand-in Galène: a pass puts Spring in the
 * room, what Galène reports reaches presence, and kicks and the room's people go back over the socket.
 */
class CallGaleneFlowTest {

    private FakeGalene galene;
    private CallTestStore store;
    private Person ada;
    private Person teacher;
    private CallRoomEntity room;
    private String roomName;
    private String adaId;

    @BeforeEach
    void setUp() {
        galene = new FakeGalene();
        store = new CallTestStore(galene);
        ada = store.person(1, "ada", "ROLE_USER", "ROLE_STUDENT");
        ada.setName("Ada Lovelace");
        teacher = store.person(4, "mort", "ROLE_USER", "ROLE_TEACHER");
        store.group(12, "Binary Beasts", ada);
        room = store.service.openFor(ada, CallContextType.GROUP, "12", null);
        roomName = room.getRoomName();
        adaId = CallTestStore.identityOf("ada");
    }

    private List<JsonNode> sent(String type) {
        return galene.lastSocket().ofType(type);
    }

    private JsonNode lastPeople() {
        List<JsonNode> lists = sent("groupaction");
        return lists.get(lists.size() - 1).path("value").path("people");
    }

    @Test
    void aPassPutsSpringInTheRoomAndEveryPageLearnsWhoJoined() {
        CallTokenService.JoinToken pass = store.tokens.tokenFor(ada, room.getId());
        assertEquals("ocs/" + roomName, pass.group());
        assertEquals(List.of("wss://galene.example.test/ws"), galene.endpoints);

        galene.join(roomName, "c1", adaId);

        assertTrue(store.presence.isPresent(roomName, adaId));
        assertEquals(CallState.LIVE, room.getState());
        assertEquals("Ada Lovelace", lastPeople().path(adaId).path("name").asText());
        assertEquals("ROLE_STUDENT", lastPeople().path(adaId).path("roles").get(0).asText());
    }

    @Test
    void aRemovedPersonReusingTheirPassIsSentOutAgain() {
        store.tokens.tokenFor(ada, room.getId());
        galene.join(roomName, "c1", adaId);

        store.moderation.remove(teacher, room.getId(), adaId);
        assertEquals("REMOVED", sent("useraction").get(0).path("value").asText());
        galene.leave(roomName, "c1");

        galene.join(roomName, "c2", adaId);

        JsonNode second = sent("useraction").get(1);
        assertEquals("c2", second.path("dest").asText());
        assertEquals("REMOVED", second.path("value").asText());
        assertTrue(store.presence.present(roomName).isEmpty());
    }

    @Test
    void aPausedPersonIsSentOutAndStaysListedAsPaused() {
        store.tokens.tokenFor(ada, room.getId());
        galene.join(roomName, "c1", adaId);

        store.moderation.pause(teacher, room.getId(), adaId);
        galene.leave(roomName, "c1");

        assertEquals("PAUSED", sent("useraction").get(0).path("value").asText());
        assertTrue(lastPeople().path(adaId).path("paused").asBoolean());
        assertTrue(store.presence.present(roomName).isEmpty());
    }
}
