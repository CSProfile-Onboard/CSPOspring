package com.open.spring.mvc.generic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Who may change what through /api/events: an account its own events, a manager role anyone's. */
class GenericEventOwnershipTest {

    private static final String SCORE = "{\"payload\": {\"user\": \"Ada\", \"score\": 7}}";

    private final AlgorithmicEventRepository events = mock(AlgorithmicEventRepository.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        GenericEventController controller = new GenericEventController();
        ReflectionTestUtils.setField(controller, "eventRepository", events);
        ReflectionTestUtils.setField(controller, "managerRoles", List.of("ROLE_TEACHER", "ROLE_ADMIN"));
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();
        when(events.save(any(AlgorithmicEvent.class))).thenAnswer(call -> call.getArgument(0));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(String uid, String... roles) {
        List<SimpleGrantedAuthority> held = Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList();
        User user = new User(uid, "x", held);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, held));
    }

    private AlgorithmicEvent stored(long id, String owner) {
        AlgorithmicEvent event = new AlgorithmicEvent(id, owner, EventType.SCORE_COUNTER, new HashMap<>(Map.of("score", 1)));
        when(events.findById(id)).thenReturn(Optional.of(event));
        return event;
    }

    private AlgorithmicEvent saved() {
        ArgumentCaptor<AlgorithmicEvent> captor = ArgumentCaptor.forClass(AlgorithmicEvent.class);
        verify(events).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void aNewEventBelongsToTheAccountThatLogsIt() throws Exception {
        signIn("ada", "ROLE_STUDENT");
        mvc.perform(post("/api/events/SCORE_COUNTER").contentType(MediaType.APPLICATION_JSON).content(SCORE))
                .andExpect(status().isCreated());
        assertEquals("ada", saved().getUserId());
    }

    @Test
    void aUserIdOrAnIdInTheBodyOfANewEventIsIgnored() throws Exception {
        signIn("ada", "ROLE_STUDENT");
        mvc.perform(post("/api/events/SCORE_COUNTER").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\": 42, \"userId\": \"grace\", \"payload\": {}}"))
                .andExpect(status().isCreated());
        AlgorithmicEvent event = saved();
        assertEquals("ada", event.getUserId());
        assertNull(event.getId(), "logging an event must never write over one that is there");
    }

    @Test
    void anOwnerMayChangeAndDeleteTheirOwnEvent() throws Exception {
        stored(5, "ada");
        signIn("ada", "ROLE_STUDENT");
        mvc.perform(put("/api/events/5").contentType(MediaType.APPLICATION_JSON).content(SCORE)).andExpect(status().isOk());
        assertEquals(7, saved().getPayload().get("score"));
        mvc.perform(delete("/api/events/5")).andExpect(status().isNoContent());
        verify(events).deleteById(5L);
    }

    @Test
    void aChangeNeverMovesTheEventToAnotherOwner() throws Exception {
        stored(5, "ada");
        signIn("ada", "ROLE_STUDENT");
        mvc.perform(put("/api/events/5").contentType(MediaType.APPLICATION_JSON).content("{\"userId\": \"grace\", \"payload\": {}}"))
                .andExpect(status().isOk());
        assertEquals("ada", saved().getUserId());
    }

    @Test
    void anotherAccountMayNotChangeOrDeleteIt() throws Exception {
        stored(5, "ada");
        signIn("grace", "ROLE_STUDENT");
        mvc.perform(put("/api/events/5").contentType(MediaType.APPLICATION_JSON).content(SCORE)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/events/5")).andExpect(status().isForbidden());
        verify(events, never()).save(any(AlgorithmicEvent.class));
        verify(events, never()).deleteById(anyLong());
    }

    @Test
    void aTeacherOrAnAdminMayChangeAnyonesEventAndTheOwnerStays() throws Exception {
        for (String role : new String[] {"ROLE_TEACHER", "ROLE_ADMIN"}) {
            AlgorithmicEvent event = stored(5, "ada");
            signIn("staff", role);
            mvc.perform(put("/api/events/5").contentType(MediaType.APPLICATION_JSON).content(SCORE)).andExpect(status().isOk());
            assertEquals("ada", event.getUserId());
            mvc.perform(delete("/api/events/5")).andExpect(status().isNoContent());
        }
    }

    @Test
    void anEventWithNoOwnerIsAManagersToChange() throws Exception {
        stored(6, null);
        signIn("ada", "ROLE_STUDENT");
        mvc.perform(delete("/api/events/6")).andExpect(status().isForbidden());
        verify(events, never()).deleteById(anyLong());
        signIn("staff", "ROLE_TEACHER");
        mvc.perform(delete("/api/events/6")).andExpect(status().isNoContent());
    }

    @Test
    void anEventThatIsNotThereIsNotFound() throws Exception {
        signIn("ada", "ROLE_STUDENT");
        mvc.perform(put("/api/events/99").contentType(MediaType.APPLICATION_JSON).content(SCORE)).andExpect(status().isNotFound());
        mvc.perform(delete("/api/events/99")).andExpect(status().isNotFound());
    }

    @Test
    void withNoLoginNothingIsLoggedChangedOrDeleted() throws Exception {
        stored(5, "ada");
        mvc.perform(post("/api/events/SCORE_COUNTER").contentType(MediaType.APPLICATION_JSON).content(SCORE)).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/events/5").contentType(MediaType.APPLICATION_JSON).content(SCORE)).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/events/5")).andExpect(status().isUnauthorized());
        verify(events, never()).save(any(AlgorithmicEvent.class));
        verify(events, never()).deleteById(anyLong());
    }

    @Test
    void theApplicationNamesTeachersAndAdminsAsManagers() throws Exception {
        Properties properties = new Properties();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("application.properties")) {
            properties.load(in);
        }
        assertEquals("ROLE_TEACHER,ROLE_ADMIN", properties.getProperty("events.manager-roles"));
    }
}
