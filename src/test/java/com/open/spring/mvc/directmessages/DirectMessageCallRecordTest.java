package com.open.spring.mvc.directmessages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.userdetails.User;
import org.springframework.test.util.ReflectionTestUtils;

import com.open.spring.mvc.directmessages.DirectMessageApiController.SendMessageRequest;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;
import com.open.spring.mvc.push.PushNotificationService;
import com.open.spring.mvc.reactions.MessageReactionService;

/**
 * A call's record in a DM (postRecord, for CallRecords): saved and sent as from the person who
 * started the call, without marking the conversation read for them, and pushed to the others only
 * for a call's start. Nobody else can write one: a person's message or edit that holds one is
 * refused, and a record can't be edited or deleted.
 */
class DirectMessageCallRecordTest {

    private static final String STARTED = "[[call:started|5|DM|9]]";

    private DirectMessageConversationJpaRepository conversations;
    private DirectMessageJpaRepository messages;
    private DirectMessageReadStateJpaRepository readStates;
    private SimpMessagingTemplate messaging;
    private PushNotificationService push;
    private DirectMessageService service;
    private DirectMessageConversation conversation;
    private Person alice;
    private Person bob;
    private final List<DirectMessage> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        alice = person(1L, "alice");
        bob = person(2L, "bob");
        conversation = new DirectMessageConversation(new ArrayList<>(List.of(alice, bob)));
        ReflectionTestUtils.setField(conversation, "id", 9L);
        conversations = mock(DirectMessageConversationJpaRepository.class);
        when(conversations.findById(9L)).thenReturn(Optional.of(conversation));
        messages = mock(DirectMessageJpaRepository.class);
        when(messages.save(any(DirectMessage.class))).thenAnswer(call -> {
            DirectMessage message = call.getArgument(0);
            if (message.getId() == null) {
                ReflectionTestUtils.setField(message, "id", (long) (saved.size() + 1));
                saved.add(message);
            }
            return message;
        });
        when(messages.findByIdAndConversation(any(), any())).thenAnswer(call -> saved.stream()
                .filter(message -> message.getId().equals(call.getArgument(0)) && message.getConversation() == call.getArgument(1))
                .findFirst());
        readStates = mock(DirectMessageReadStateJpaRepository.class);
        messaging = mock(SimpMessagingTemplate.class);
        push = mock(PushNotificationService.class);
        service = new DirectMessageService(conversations, messages, readStates, messaging, push,
                mock(MessageReactionService.class));
    }

    private static Person person(long id, String uid) {
        Person person = new Person();
        ReflectionTestUtils.setField(person, "id", id);
        person.setUid(uid);
        person.setName(uid);
        person.setRoles(new ArrayList<>(List.of("ROLE_USER", "ROLE_STUDENT")));
        return person;
    }

    private DirectMessage recordFromAlice() {
        service.postRecord(9L, alice, STARTED, false);
        return saved.get(saved.size() - 1);
    }

    @Test
    void aCallsStartIsSavedAndSentAsFromWhoStartedItAndPushedToTheOthers() {
        DirectMessageEvent event = service.postRecord(9L, alice, STARTED, true);

        assertEquals(STARTED, saved.get(0).getBody());
        assertEquals(alice, saved.get(0).getSender());
        assertEquals("alice", event.getSenderUid());
        verify(messaging).convertAndSend(eq(DirectMessageService.DM_TOPIC_PREFIX + 9), any(Object.class));
        verify(push).notifyPerson(eq(bob), eq("alice"), eq(STARTED), anyString(), anyString());
        verify(push, never()).notifyPerson(eq(alice), anyString(), anyString(), anyString(), anyString());
        verify(readStates, never()).save(any());
    }

    @Test
    void aCallsEndIsSavedButNotPushed() {
        service.postRecord(9L, alice, "[[call:ended|5|DM|9|2026-12-09T18:00:00Z|2026-12-09T18:23:00Z|alice:|0]]", false);

        assertEquals(1, saved.size());
        verify(push, never()).notifyPerson(any(), anyString(), anyString(), anyString(), anyString());
        verify(readStates, never()).save(any());
    }

    @Test
    void aPersonCantSendACallsRecord() {
        assertThrows(IllegalArgumentException.class, () -> service.postMessage(conversation, alice, STARTED));
        assertTrue(saved.isEmpty());
        verify(messaging, never()).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    void theRouteAnswers400ForACallsRecordInAMessage() {
        PersonJpaRepository people = mock(PersonJpaRepository.class);
        when(people.findByUid("alice")).thenReturn(alice);
        DirectMessageApiController controller = new DirectMessageApiController(service, conversations, messages, people,
                mock(MessageReactionService.class));

        ResponseEntity<Object> response = controller.postMessage(User.withUsername("alice").password("x").build(), 9L,
                new SendMessageRequest("look " + STARTED, null));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertTrue(saved.isEmpty());
    }

    @Test
    void aCallsRecordCantBeEditedOrDeletedEvenByThePersonItWasWrittenFor() {
        DirectMessage record = recordFromAlice();

        assertThrows(SecurityException.class, () -> service.editMessage(conversation, alice, record.getId(), "no call"));
        assertThrows(SecurityException.class, () -> service.deleteMessage(conversation, alice, record.getId()));
        assertEquals(STARTED, record.getBody());
    }

    @Test
    void anEditCantTurnAMessageIntoACallsRecord() {
        service.postMessage(conversation, alice, "hi");
        DirectMessage hi = saved.get(0);

        assertThrows(IllegalArgumentException.class, () -> service.editMessage(conversation, alice, hi.getId(), STARTED));
        assertEquals("hi", hi.getBody());
    }
}
