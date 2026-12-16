package com.open.spring.mvc.groups;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.open.spring.mvc.person.Person;

class GroupChatTypingServiceTest {

    private GroupChatRealtimeService realtime;
    private GroupChatTypingService typing;
    private Instant now;
    private Person alice;
    private Person bob;

    @BeforeEach
    void setUp() {
        realtime = mock(GroupChatRealtimeService.class);
        typing = new GroupChatTypingService(realtime);
        now = Instant.parse("2026-12-01T17:00:00Z");
        typing.setClock(new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now;
            }
        });
        alice = person(1L, "Alice Ng");
        bob = person(2L, "Bob Ruiz");
    }

    @Test
    void startUsesTheSignedInNameAndIsThrottledPerPersonAndGroup() {
        assertTrue(typing.started(7L, alice));
        now = now.plusMillis(1999);
        assertFalse(typing.started(7L, alice));
        assertTrue(typing.started(7L, bob));
        assertTrue(typing.started(8L, alice));
        now = now.plusMillis(1);
        assertTrue(typing.started(7L, alice));

        verify(realtime, times(2)).publishTyping(7L, "Alice Ng", true);
        verify(realtime).publishTyping(7L, "Bob Ruiz", true);
        verify(realtime).publishTyping(8L, "Alice Ng", true);
    }

    @Test
    void stopIsSentOnlyAfterAStartAndLetsTheNextStartThroughAtOnce() {
        assertFalse(typing.stopped(7L, alice));
        verify(realtime, never()).publishTyping(7L, "Alice Ng", false);

        assertTrue(typing.started(7L, alice));
        assertTrue(typing.stopped(7L, alice));
        assertFalse(typing.stopped(7L, alice));
        assertTrue(typing.started(7L, alice));

        verify(realtime, times(2)).publishTyping(7L, "Alice Ng", true);
        verify(realtime).publishTyping(7L, "Alice Ng", false);
        verifyNoMoreInteractions(realtime);
    }

    private static Person person(Long id, String name) {
        Person person = new Person();
        ReflectionTestUtils.setField(person, "id", id);
        person.setUid(name.toLowerCase().replace(' ', '_'));
        person.setName(name);
        return person;
    }
}
