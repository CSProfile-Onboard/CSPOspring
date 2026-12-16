package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.open.spring.mvc.person.Person;

/**
 * Moderators (calls.policy.moderator-roles) pausing, removing and ending, through Spring's
 * connection to the room. A pause sends the person out to the lobby, where they wait until resumed.
 */
class CallModerationHttpTest {

    private static final String ORIGIN = "http://localhost:4500";

    private CallTestStore store;
    private MockMvc mvc;
    private UsernamePasswordAuthenticationToken ada;
    private UsernamePasswordAuthenticationToken teacher;
    private CallRoomEntity room;
    private String roomName;
    private String adaId;
    private String mentorId;

    @BeforeEach
    void setUp() {
        store = new CallTestStore();
        Person adaPerson = store.person(1, "ada", "ROLE_USER", "ROLE_STUDENT");
        Person mentorPerson = store.person(3, "grace", "ROLE_USER", "ROLE_STUDENT", "ROLE_MENTOR");
        ada = CallTestStore.login(adaPerson);
        teacher = CallTestStore.login(store.person(4, "mort", "ROLE_USER", "ROLE_TEACHER"));
        store.group(12, "Binary Beasts", adaPerson, mentorPerson);
        room = store.service.openFor(adaPerson, CallContextType.GROUP, "12", null);
        roomName = room.getRoomName();
        adaId = CallTestStore.identityOf("ada");
        mentorId = CallTestStore.identityOf("grace");
        mvc = MockMvcBuilders.standaloneSetup(store.controller())
                .setControllerAdvice(store.exceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(Jackson2ObjectMapperBuilder.json().build()))
                .build();
    }

    private ResultActions act(UsernamePasswordAuthenticationToken who, String path) throws Exception {
        return mvc.perform(post("/api/calls/" + room.getId() + path).principal(who)
                .header("Origin", ORIGIN).header("X-Origin", "client").contentType(MediaType.APPLICATION_JSON));
    }

    private ResultActions view(UsernamePasswordAuthenticationToken who) throws Exception {
        return mvc.perform(get("/api/calls/" + room.getId()).principal(who)
                .header("Origin", ORIGIN).header("X-Origin", "client"));
    }

    private void connected(String connection, String uid, String... roles) {
        CallParticipant participant = new CallParticipant(CallTestStore.identityOf(uid), uid, Set.of(roles));
        store.presence.rememberPass(participant);
        store.presence.joined(roomName, connection, participant);
    }

    @Test
    void aPausedPersonIsSentToTheLobbyAndGetsNoPassUntilResumed() throws Exception {
        connected("c-ada", "ada", "ROLE_STUDENT");

        act(teacher, "/participants/" + adaId + "/pause").andExpect(status().isNoContent());

        verify(store.galene).kick(roomName, adaId, "PAUSED");
        assertTrue(store.supervisor.isHeld(roomName, adaId));
        verify(store.galene, atLeastOnce()).publish(eq(roomName), any());
        act(ada, "/token")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("PAUSED"));
        view(ada).andExpect(jsonPath("$.paused").value(true));
        view(teacher).andExpect(jsonPath("$.paused").value(false));
    }

    @Test
    void aResumedPersonGetsAPassAgain() throws Exception {
        connected("c-ada", "ada", "ROLE_STUDENT");
        act(teacher, "/participants/" + adaId + "/pause").andExpect(status().isNoContent());
        store.presence.left(roomName, "c-ada"); // Galène sent her out

        act(teacher, "/participants/" + adaId + "/resume").andExpect(status().isNoContent());

        assertFalse(store.supervisor.isHeld(roomName, adaId));
        view(ada).andExpect(jsonPath("$.paused").value(false));
        act(ada, "/token").andExpect(status().isOk());
    }

    @Test
    void resumingSomeoneNobodyPausedIs404() throws Exception {
        act(teacher, "/participants/" + adaId + "/resume")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.reason").value("PARTICIPANT_NOT_FOUND"));
    }

    @Test
    void resumingWhileTheRulesWouldKeepThemWaitingIs409() throws Exception {
        connected("c-ada", "ada", "ROLE_STUDENT");
        connected("c-m", "grace", "ROLE_STUDENT", "ROLE_MENTOR");
        act(teacher, "/participants/" + mentorId + "/pause").andExpect(status().isNoContent());
        store.presence.left(roomName, "c-m");

        act(teacher, "/participants/" + mentorId + "/resume")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("WAITING_FOR_SUPERVISOR"));

        // The moderator's pause is over; the rules keep her in the lobby until a teacher is here.
        assertFalse(store.supervisor.isHeld(roomName, mentorId));
    }

    @Test
    void pausingSomeoneNotInTheCallIs404() throws Exception {
        act(teacher, "/participants/" + adaId + "/pause")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.reason").value("PARTICIPANT_NOT_FOUND"));

        verify(store.galene, never()).kick(anyString(), anyString(), anyString());
        assertFalse(store.supervisor.isHeld(roomName, adaId));
    }

    @Test
    void aPauseSpringCouldNotSendIs503AndHoldsNobody() throws Exception {
        connected("c-ada", "ada", "ROLE_STUDENT");
        when(store.galene.kick(roomName, adaId, "PAUSED")).thenReturn(false);

        act(teacher, "/participants/" + adaId + "/pause")
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "30"))
                .andExpect(jsonPath("$.reason").value("MEDIA_UNAVAILABLE"));

        assertFalse(store.supervisor.isHeld(roomName, adaId));
    }

    @Test
    void aSecondPauseThatCantReachGaleneKeepsTheFirst() throws Exception {
        connected("c-ada", "ada", "ROLE_STUDENT");
        act(teacher, "/participants/" + adaId + "/pause").andExpect(status().isNoContent());
        // Before Galène reports her gone, Spring loses its connection and a second Pause comes in.
        when(store.galene.kick(roomName, adaId, "PAUSED")).thenReturn(false);

        act(teacher, "/participants/" + adaId + "/pause").andExpect(status().isServiceUnavailable());

        assertTrue(store.supervisor.isHeld(roomName, adaId), "the first pause still holds");
    }

    @Test
    void moderatorRemovesAndTheTokenIsThenRefused() throws Exception {
        connected("c-ada", "ada", "ROLE_STUDENT");

        act(teacher, "/participants/" + adaId + "/remove").andExpect(status().isNoContent());

        verify(store.galene).kick(roomName, adaId, "REMOVED");
        act(ada, "/token")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("REMOVED"));
    }

    @Test
    void removingSomeonePausedInTheLobbyEndsTheirPause() throws Exception {
        connected("c-ada", "ada", "ROLE_STUDENT");
        act(teacher, "/participants/" + adaId + "/pause").andExpect(status().isNoContent());
        store.presence.left(roomName, "c-ada");

        act(teacher, "/participants/" + adaId + "/remove").andExpect(status().isNoContent());

        assertFalse(store.supervisor.isHeld(roomName, adaId));
        verify(store.galene, never()).kick(roomName, adaId, "REMOVED");
        act(ada, "/token").andExpect(jsonPath("$.reason").value("REMOVED"));
    }

    @Test
    void nonModeratorCannotRemove() throws Exception {
        act(ada, "/participants/" + mentorId + "/remove")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("NOT_A_MODERATOR"));

        verify(store.galene, never()).kick(anyString(), anyString(), anyString());
        assertTrue(store.presence.removed(roomName).isEmpty());
    }

    @Test
    void galeneDownIs503ButTheRemovalStands() throws Exception {
        connected("c-ada", "ada", "ROLE_STUDENT");
        when(store.galene.kick(roomName, adaId, "REMOVED")).thenReturn(false);

        act(teacher, "/participants/" + adaId + "/remove")
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "30"))
                .andExpect(jsonPath("$.reason").value("MEDIA_UNAVAILABLE"));
        act(ada, "/token").andExpect(jsonPath("$.reason").value("REMOVED"));
    }

    @Test
    void endingSendsEveryoneOutAndEndsTheCall() throws Exception {
        store.presence.rememberPass(new CallParticipant(adaId, "ada", Set.of("ROLE_STUDENT")));
        store.connections.joined(roomName, "c-ada", adaId);
        assertEquals(CallState.LIVE, room.getState());

        act(teacher, "/end").andExpect(status().isNoContent());

        verify(store.galene).end(roomName);
        assertEquals(CallState.IDLE, room.getState());
        assertTrue(store.presence.present(roomName).isEmpty());
        verify(store.messaging).convertAndSend("/topic/group/12", new CallEvent("callServer", room.getId(), "ended", 0));
    }

    @Test
    void galeneNotSetUpIs503() throws Exception {
        connected("c-ada", "ada", "ROLE_STUDENT");
        store.properties.getGalene().setKey("");

        act(teacher, "/participants/" + adaId + "/pause")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.reason").value("MEDIA_UNAVAILABLE"));
    }
}
