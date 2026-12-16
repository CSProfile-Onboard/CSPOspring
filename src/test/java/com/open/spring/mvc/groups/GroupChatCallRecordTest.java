package com.open.spring.mvc.groups;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.S3uploads.S3FileHandler;
import com.open.spring.mvc.groups.GroupChatIdentityService.AuthenticatedIdentity;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

/**
 * Only Spring writes a call's record into a group's chat (publishRecord, for CallRecords). A
 * person's message or edit that holds one is refused, and a record can't be edited or deleted,
 * even by the person it was written for, so a chat's record of its calls is Spring's.
 */
class GroupChatCallRecordTest {

    private static final String MESSAGES_KEY = "CSA/messages-images/messages.jsonl";
    private static final String RECORD = "[[call:started|5|GROUP|7]]";
    private static final String GRACE_LINES =
            "{\"id\":\"m1\",\"author\":\"Grace Hopper\",\"author_uid\":\"grace\",\"message\":\"" + RECORD + "\","
                    + "\"date\":\"2026-12-09T18:00:00Z\",\"image\":null,\"edited\":false}\n"
                    + "{\"id\":\"m2\",\"author\":\"Grace Hopper\",\"author_uid\":\"grace\",\"message\":\"Meetign at 3\","
                    + "\"date\":\"2026-12-09T18:05:00Z\",\"image\":null,\"edited\":false}";

    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    private SimpMessagingTemplate messaging;
    private GroupChatRealtimeService realtime;
    private GroupChatApiController controller;

    @BeforeEach
    void setUp() {
        objects.put(MESSAGES_KEY, GRACE_LINES.getBytes(StandardCharsets.UTF_8));
        S3Client s3 = mock(S3Client.class);
        when(s3.getObjectAsBytes(any(GetObjectRequest.class))).thenAnswer(call -> {
            byte[] bytes = objects.get(call.<GetObjectRequest>getArgument(0).key());
            if (bytes == null) {
                throw NoSuchKeyException.builder().statusCode(404).message("The specified key does not exist.").build();
            }
            return ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), bytes);
        });
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(call -> {
            try (InputStream body = call.<RequestBody>getArgument(1).contentStreamProvider().newStream()) {
                objects.put(call.<PutObjectRequest>getArgument(0).key(), body.readAllBytes());
            }
            return PutObjectResponse.builder().build();
        });
        S3FileHandler storage = new S3FileHandler();
        ReflectionTestUtils.setField(storage, "s3Client", s3);
        ReflectionTestUtils.setField(storage, "bucketName", "chat-test");

        GroupChatService chat = new GroupChatService(storage, new ObjectMapper());
        GroupsJpaRepository groups = mock(GroupsJpaRepository.class);
        messaging = mock(SimpMessagingTemplate.class);
        realtime = TestBeans.build(GroupChatRealtimeService.class, chat, groups, messaging);
        GroupChatReadService reads = TestBeans.build(GroupChatReadService.class,
                mock(GroupChatReadStateJpaRepository.class), groups, chat);
        PersonJpaRepository people = mock(PersonJpaRepository.class);
        controller = TestBeans.build(GroupChatApiController.class, chat, realtime, reads, groups, people);

        Groups group = new Groups();
        ReflectionTestUtils.setField(group, "id", 7L);
        group.setName("CSA");
        when(groups.findById(7L)).thenReturn(Optional.of(group));
        Person grace = new Person();
        grace.setUid("grace");
        grace.setName("Grace Hopper");
        when(people.findByUid("grace")).thenReturn(grace);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("grace", null, List.of()));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private String stored() {
        return new String(objects.get(MESSAGES_KEY), StandardCharsets.UTF_8);
    }

    private ResponseEntity<?> edit(String messageId, String words) {
        GroupChatMessage request = new GroupChatMessage();
        request.setMessage(words);
        return controller.editMessage(7L, messageId, request);
    }

    @Test
    void aPersonCantSendACallsRecord() {
        GroupChatMessage request = new GroupChatMessage();
        request.setMessage("<p>" + RECORD + "</p>");

        ResponseEntity<?> response = controller.postMessage(7L, request);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(GRACE_LINES, stored());
        verify(messaging, never()).convertAndSend(any(String.class), any(Object.class));
    }

    @Test
    void anEditCantTurnAMessageIntoACallsRecord() {
        assertEquals(HttpStatus.BAD_REQUEST, edit("m2", RECORD).getStatusCode());
        assertEquals(GRACE_LINES, stored());
    }

    @Test
    void aCallsRecordCantBeEditedOrDeletedEvenByThePersonItWasWrittenFor() {
        assertEquals(HttpStatus.FORBIDDEN, edit("m1", "We never had a call").getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, controller.deleteMessage(7L, "m1").getStatusCode());

        assertEquals(GRACE_LINES, stored());
        verify(messaging, never()).convertAndSend(any(String.class), any(Object.class));
    }

    @Test
    void springsOwnRecordIsSavedAndSentLikeAMessage() {
        String ended = "[[call:ended|5|GROUP|7|2026-12-09T18:00:00Z|2026-12-09T18:23:00Z|Grace%20Hopper:ROLE_STUDENT|0]]";

        realtime.publishRecord(7L, ended, new AuthenticatedIdentity("grace", "Grace Hopper"));

        assertTrue(stored().contains("\"author_uid\":\"grace\"") && stored().contains(ended), stored());
        verify(messaging).convertAndSend(eq(GroupChatRealtimeService.GROUP_TOPIC_PREFIX + 7),
                argThat((Object frame) -> frame instanceof GroupChatEvent event
                        && "sendMessageServer".equals(event.getContext()) && ended.equals(event.getMessage())
                        && "Grace Hopper".equals(event.getSender())));
    }

    @Test
    void ordinaryMessagesAndEditsStillGoThrough() {
        GroupChatMessage request = new GroupChatMessage();
        request.setMessage("we had a call today");
        assertEquals(HttpStatus.OK, controller.postMessage(7L, request).getStatusCode());
        assertEquals(HttpStatus.OK, edit("m2", "Meeting at 3").getStatusCode());
        assertEquals(HttpStatus.OK, controller.deleteMessage(7L, "m2").getStatusCode());
    }
}
