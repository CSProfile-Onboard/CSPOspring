package com.open.spring.mvc.person;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.open.spring.mvc.groups.CapstoneMentorGroups;
import com.open.spring.mvc.groups.CapstoneMentorGroups.Outcome;
import com.open.spring.mvc.groups.CapstoneMentorGroups.Status;

/**
 * What the approve route does after a teacher approves a mentor's project: put the mentor in the project's chat
 * and say so, or warn. FAKE TEST DATA: the project, group and accounts are made up.
 */
class CapstoneApprovalChatHookTest {

    private static final String PROJECT = "/capstone/fake-test-project/";

    private final PersonDetailsService details = mock(PersonDetailsService.class);
    private final CapstoneMentorGroups chats = mock(CapstoneMentorGroups.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<CapstoneMentorGroups> provider = mock(ObjectProvider.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        PersonViewController controller = new PersonViewController();
        ReflectionTestUtils.setField(controller, "repository", details);
        ReflectionTestUtils.setField(controller, "capstoneMentorGroups", provider);
        when(provider.getIfAvailable()).thenReturn(chats);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private MockHttpServletResponse decide(String decision, String role) throws Exception {
        var who = UsernamePasswordAuthenticationToken.authenticated("fake-test-teacher", null, List.of(new SimpleGrantedAuthority(role)));
        return mvc.perform(post("/mvc/person/capstones/10/" + decision).header("X-Origin", "client")
                .contentType(MediaType.APPLICATION_JSON).content("{\"project\":\"" + PROJECT + "\"}").principal(who)).andReturn().getResponse();
    }

    @Test
    void anApprovalPutsTheMentorInTheChatAndSaysSo() throws Exception {
        when(chats.addApprovedMentor(10L, PROJECT, "fake-test-teacher")).thenReturn(new Outcome(Status.ADDED, "fake-test-team", null));
        MockHttpServletResponse response = decide("approve", "ROLE_TEACHER");
        assertEquals(200, response.getStatus());
        assertTrue(response.getContentAsString().contains("\"groupChat\":\"added\"") && response.getContentAsString().contains("fake-test-team"));
        assertTrue(!response.getContentAsString().contains("warning"));
        verify(details).decideCapstoneRequest(10L, PROJECT, "fake-test-teacher", true);
    }

    @Test
    void whenTheMentorCouldNotBeAddedTheApprovalStandsAndTheAnswerCarriesAWarning() throws Exception {
        when(chats.addApprovedMentor(10L, PROJECT, "fake-test-teacher"))
                .thenReturn(new Outcome(Status.NOT_ADDED, "fake-test-team", "There is no group named \"fake-test-team\" in Messages yet."));
        MockHttpServletResponse response = decide("approve", "ROLE_ADMIN");
        assertEquals(200, response.getStatus());
        assertTrue(response.getContentAsString().contains("\"warning\":\"Approved. There is no group named"), response.getContentAsString());
        verify(details).decideCapstoneRequest(10L, PROJECT, "fake-test-teacher", true);
    }

    @Test
    void aFailureAddingTheMentorIsAWarningAndNeverUndoesTheApproval() throws Exception {
        when(chats.addApprovedMentor(any(), anyString(), anyString())).thenThrow(new IllegalStateException("fake-test failure"));
        MockHttpServletResponse response = decide("approve", "ROLE_TEACHER");
        assertEquals(200, response.getStatus());
        assertTrue(response.getContentAsString().contains("could not be added to the team chat"), response.getContentAsString());
        verify(details).decideCapstoneRequest(10L, PROJECT, "fake-test-teacher", true);
    }

    @Test
    void aDenialDoesNotTouchAnyChat() throws Exception {
        MockHttpServletResponse response = decide("deny", "ROLE_TEACHER");
        assertEquals(200, response.getStatus());
        assertEquals("", response.getContentAsString());
        verify(chats, never()).addApprovedMentor(any(), anyString(), anyString());
        verify(details).decideCapstoneRequest(10L, PROJECT, "fake-test-teacher", false);
    }

    @Test
    void whoMayDecideIsUnchangedAndNobodyElseTriggersAnAdd() throws Exception {
        assertEquals(403, decide("approve", "ROLE_STUDENT").getStatus());
        verify(chats, never()).addApprovedMentor(any(), anyString(), anyString());
        verify(details, never()).decideCapstoneRequest(any(), anyString(), anyString(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void whereTheGroupServiceIsNotAvailableAnApprovalAnswersAsBefore() throws Exception {
        when(provider.getIfAvailable()).thenReturn(null);
        MockHttpServletResponse response = decide("approve", "ROLE_TEACHER");
        assertEquals(200, response.getStatus());
        assertEquals("", response.getContentAsString());
    }
}
