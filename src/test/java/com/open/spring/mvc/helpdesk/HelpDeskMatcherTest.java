package com.open.spring.mvc.helpdesk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.web.server.ResponseStatusException;

import com.open.spring.mvc.directmessages.DirectMessageConversation;
import com.open.spring.mvc.directmessages.DirectMessageConversationJpaRepository;
import com.open.spring.mvc.directmessages.DirectMessageService;
import com.open.spring.mvc.groups.MentorRules;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

class HelpDeskMatcherTest {

    private HelpDeskService helpDesk;
    private DirectMessageService directMessages;
    private DirectMessageConversationJpaRepository conversations;
    private PersonJpaRepository people;
    private HelpDeskMatcher matcher;
    private Person ana;
    private Person ben;
    private HelpRequestEntity request;

    @BeforeEach
    void setUp() {
        helpDesk = mock(HelpDeskService.class);
        directMessages = mock(DirectMessageService.class);
        conversations = mock(DirectMessageConversationJpaRepository.class);
        people = mock(PersonJpaRepository.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        matcher = new HelpDeskMatcher(helpDesk, directMessages, conversations, people, transactions);

        ana = person(1L, "ana", "Ana Ruiz");
        ben = person(2L, "ben", "Ben Okafor");
        request = new HelpRequestEntity();
        request.setId("r1");
        request.setRequesterUid("ana");
        request.setLessonTitle("Loops");
        request.setPart("Popcorn Hack 1");
        request.setDescription("My while loop never ends.");
        when(helpDesk.find("r1")).thenReturn(request);
        when(helpDesk.claim(ben, "r1")).thenReturn(request);
        when(people.findByUid("ana")).thenReturn(ana);
        when(people.findByUid("ben")).thenReturn(ben);
    }

    @Test
    void volunteeringClaimsOpensTheDirectMessageAndSendsTheHelpersFirstMessage() {
        DirectMessageConversation conversation = new DirectMessageConversation(List.of(ben, ana));
        ReflectionTestUtils.setField(conversation, "id", 42L);
        when(directMessages.getOrCreateConversation(ben, List.of(ana))).thenReturn(conversation);
        when(conversations.findById(42L)).thenReturn(Optional.of(conversation));

        matcher.volunteer(ben, "r1");

        verify(helpDesk).claim(ben, "r1");
        verify(helpDesk).attachConversation("r1", 42L);
        verify(directMessages).postMessage(eq(conversation), eq(ben),
                eq(HelpDeskRules.introMessage("Loops", "Popcorn Hack 1", "My while loop never ends.")));
        verify(helpDesk).view(ben, "r1");
        verify(helpDesk, never()).unclaim(anyString(), anyString());
    }

    @Test
    void aMatchThatWouldIncludeAMentorIsRefusedBeforeAnythingChanges() {
        ben.setRoles(List.of("ROLE_MENTOR"));

        HelpDeskMatcher.RefusedException refused =
                assertThrows(HelpDeskMatcher.RefusedException.class, () -> matcher.volunteer(ben, "r1"));

        assertSame(MentorRules.Refusal.NO_DIRECT_MESSAGES, refused.refusal());
        verify(helpDesk, never()).claim(any(), anyString());
    }

    @Test
    void whenTheConversationCannotOpenTheClaimIsUndone() {
        when(directMessages.getOrCreateConversation(any(), anyList())).thenThrow(new IllegalStateException("db down"));

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> matcher.volunteer(ben, "r1"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE.value(), error.getStatusCode().value());
        assertTrue(error.getReason().contains("Try again"));
        verify(helpDesk).unclaim("r1", "ben");
    }

    @Test
    void aRequesterWhoseAccountIsGoneCannotBeHelped() {
        when(people.findByUid("ana")).thenReturn(null);

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> matcher.volunteer(ben, "r1"));

        assertEquals(HttpStatus.CONFLICT.value(), error.getStatusCode().value());
        verify(helpDesk, never()).claim(any(), anyString());
    }

    private static Person person(Long id, String uid, String name) {
        Person person = new Person();
        ReflectionTestUtils.setField(person, "id", id);
        person.setUid(uid);
        person.setName(name);
        person.setRoles(List.of("ROLE_USER", "ROLE_STUDENT"));
        return person;
    }
}
