package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.person.Person;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

/**
 * A room display: a classroom TV signed in as a teacher joins a call watch-only, and a moderator
 * picks whose shared screen it shows. The display itself is never a person in the call
 * (CallConnectionServiceTest).
 */
class CallDisplayHttpTest {

    private static final String ORIGIN = "http://localhost:4500";

    private CallTestStore store;
    private MockMvc mvc;
    private UsernamePasswordAuthenticationToken ada;
    private UsernamePasswordAuthenticationToken teacher;
    private CallRoomEntity room;
    private String roomName;
    private String adaId;
    private String graceId;

    @BeforeEach
    void setUp() {
        store = new CallTestStore();
        Person adaPerson = store.person(1, "ada", "ROLE_USER", "ROLE_STUDENT");
        Person gracePerson = store.person(2, "grace", "ROLE_USER", "ROLE_STUDENT");
        ada = CallTestStore.login(adaPerson);
        teacher = CallTestStore.login(store.person(4, "mort", "ROLE_USER", "ROLE_TEACHER"));
        store.group(12, "Binary Beasts", adaPerson, gracePerson);
        room = store.service.openFor(adaPerson, CallContextType.GROUP, "12", null);
        roomName = room.getRoomName();
        adaId = CallTestStore.identityOf("ada");
        graceId = CallTestStore.identityOf("grace");
        mvc = MockMvcBuilders.standaloneSetup(store.controller())
                .setControllerAdvice(store.exceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(Jackson2ObjectMapperBuilder.json().build()))
                .build();
    }

    private ResultActions act(UsernamePasswordAuthenticationToken who, String path) throws Exception {
        return mvc.perform(post("/api/calls/" + room.getId() + path).principal(who)
                .header("Origin", ORIGIN).header("X-Origin", "client").contentType(MediaType.APPLICATION_JSON));
    }

    private void connected(String connection, String uid) {
        CallParticipant participant = new CallParticipant(CallTestStore.identityOf(uid), uid, Set.of("ROLE_STUDENT"));
        store.presence.rememberPass(participant);
        store.presence.joined(roomName, connection, participant);
    }

    // Whether the room's people list Spring last handed the pages marks this person's share as on the display.
    @SuppressWarnings("unchecked")
    private Object onDisplay(String identity) {
        ArgumentCaptor<Map<String, Object>> people = ArgumentCaptor.forClass(Map.class);
        verify(store.galene, atLeastOnce()).publish(eq(roomName), people.capture());
        return ((Map<String, Object>) people.getValue().get(identity)).get("onDisplay");
    }

    @Test
    void aTeacherGetsAPassThatMayOnlyWatch() throws Exception {
        String response = act(teacher, "/display")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("wss://galene.example.test/ws"))
                .andExpect(jsonPath("$.group").value("ocs/" + roomName))
                .andExpect(jsonPath("$.expiresIn").value(60))
                .andExpect(jsonPath("$.canModerate").value(false))
                .andReturn().getResponse().getContentAsString();

        Claims claims = Jwts.parser()
                .verifyWith(Keys.hmacShaKeyFor(Base64.getUrlDecoder().decode(CallTestStore.GALENE_KEY)))
                .build().parseSignedClaims(new ObjectMapper().readTree(response).get("token").asText()).getPayload();
        String display = CallIdentity.ofDisplay("mort", CallTestStore.GALENE_KEY);
        // The display has a name of its own in Galène, never the teacher's, and may send nothing.
        assertEquals(display, claims.getSubject());
        assertNotEquals(CallTestStore.identityOf("mort"), display);
        assertEquals(List.of(), claims.get("permissions"));
        verify(store.galene).ready(roomName);
        assertTrue(store.presence.isDisplay(display));
        assertNull(store.presence.holderOf(display), "a display's pass is nobody's pass");
    }

    @Test
    void onlyAModeratorGetsADisplayPass() throws Exception {
        act(ada, "/display")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("NOT_A_MODERATOR"));

        verify(store.galene, never()).ready(anyString());
    }

    @Test
    void aModeratorWhoCantJoinTheRoomGetsNoDisplayPass() throws Exception {
        // A moderator role that isn't a supervisor joins only the rooms they belong to.
        store.policy.setModeratorRoles(List.of("ROLE_TEACHER", "ROLE_ADMIN", "ROLE_HELPER"));
        UsernamePasswordAuthenticationToken helper = CallTestStore.login(store.person(5, "linus", "ROLE_USER", "ROLE_HELPER"));

        act(helper, "/display")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("NOT_A_MEMBER"));
    }

    @Test
    void aDisplayPassNeedsGalene() throws Exception {
        store.properties.getGalene().setKey("");

        act(teacher, "/display")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.reason").value("MEDIA_UNAVAILABLE"));
    }

    @Test
    void aModeratorPutsSomeonesShareOnTheDisplay() throws Exception {
        connected("c-ada", "ada");
        connected("c-grace", "grace");

        act(teacher, "/participants/" + adaId + "/show").andExpect(status().isNoContent());

        assertEquals(adaId, store.presence.shown(roomName));
        assertEquals(true, onDisplay(adaId));
        assertEquals(false, onDisplay(graceId));
    }

    @Test
    void theDisplayShowsOneShareAtATime() throws Exception {
        connected("c-ada", "ada");
        connected("c-grace", "grace");
        act(teacher, "/participants/" + adaId + "/show").andExpect(status().isNoContent());

        act(teacher, "/participants/" + graceId + "/show").andExpect(status().isNoContent());

        assertEquals(graceId, store.presence.shown(roomName));
        assertEquals(false, onDisplay(adaId));
        assertEquals(true, onDisplay(graceId));
    }

    @Test
    void aModeratorTakesAShareOffTheDisplay() throws Exception {
        connected("c-ada", "ada");
        act(teacher, "/participants/" + adaId + "/show").andExpect(status().isNoContent());

        // Someone else's share isn't on it, so nothing changes.
        act(teacher, "/participants/" + graceId + "/hide").andExpect(status().isNoContent());
        assertEquals(adaId, store.presence.shown(roomName));

        act(teacher, "/participants/" + adaId + "/hide").andExpect(status().isNoContent());

        assertNull(store.presence.shown(roomName));
        assertEquals(false, onDisplay(adaId));
    }

    @Test
    void takingAShareOffAgainHandsThePagesTheListAgain() throws Exception {
        connected("c-ada", "ada");
        act(teacher, "/participants/" + adaId + "/show").andExpect(status().isNoContent());
        // The list didn't reach the pages (Spring's connection to Galène dropped just then), so the
        // TV may still show Ada's screen, and the teacher presses again.
        when(store.galene.publish(eq(roomName), any())).thenReturn(false);
        act(teacher, "/participants/" + adaId + "/hide").andExpect(status().isNoContent());
        clearInvocations(store.galene);
        when(store.galene.publish(eq(roomName), any())).thenReturn(true);

        act(teacher, "/participants/" + adaId + "/hide").andExpect(status().isNoContent());

        assertNull(store.presence.shown(roomName));
        assertEquals(false, onDisplay(adaId));
    }

    @Test
    void showingSomeoneNotInTheCallIs404() throws Exception {
        act(teacher, "/participants/" + adaId + "/show")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.reason").value("PARTICIPANT_NOT_FOUND"));

        assertNull(store.presence.shown(roomName));
    }

    @Test
    void onlyAModeratorPicksWhatTheDisplayShows() throws Exception {
        connected("c-ada", "ada");

        act(ada, "/participants/" + adaId + "/show")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("NOT_A_MODERATOR"));
        act(ada, "/participants/" + adaId + "/hide")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("NOT_A_MODERATOR"));

        assertNull(store.presence.shown(roomName));
    }

    @Test
    void thePickStaysWhileThePersonReloads() throws Exception {
        store.presence.rememberPass(new CallParticipant(adaId, "ada", Set.of("ROLE_STUDENT")));
        store.connections.joined(roomName, "c-ada", adaId);
        act(teacher, "/participants/" + adaId + "/show").andExpect(status().isNoContent());

        store.connections.left(roomName, "c-ada", adaId);
        store.connections.joined(roomName, "c-ada-2", adaId);

        assertEquals(adaId, store.presence.shown(roomName));
        assertEquals(true, onDisplay(adaId));
    }

    @Test
    void thePickEndsWithTheCall() throws Exception {
        store.presence.rememberPass(new CallParticipant(adaId, "ada", Set.of("ROLE_STUDENT")));
        store.connections.joined(roomName, "c-ada", adaId);
        act(teacher, "/participants/" + adaId + "/show").andExpect(status().isNoContent());

        act(teacher, "/end").andExpect(status().isNoContent());

        assertNull(store.presence.shown(roomName));
    }
}
