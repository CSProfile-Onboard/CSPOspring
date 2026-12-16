package com.open.spring.mvc.loginactivity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Sign-in attempts are kept for their owner, and recording one never stops a sign-in. */
class LoginActivityServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-15T08:00:00Z");

    private final LoginEventJpaRepository repository = mock(LoginEventJpaRepository.class);
    private final LoginActivityService service =
            new LoginActivityService(repository, Clock.fixed(NOW, ZoneOffset.UTC));

    private LoginEventEntity saved() {
        ArgumentCaptor<LoginEventEntity> event = ArgumentCaptor.forClass(LoginEventEntity.class);
        verify(repository).save(event.capture());
        return event.getValue();
    }

    @Test
    void aFailureIsUnseenAndASuccessIsSeen() {
        service.record("toby", LoginEventEntity.FAILURE, "Firefox");
        LoginEventEntity failure = saved();
        assertEquals("toby", failure.getUid());
        assertEquals(NOW, failure.getHappenedAt());
        assertEquals("failure", failure.getOutcome());
        assertEquals("Firefox", failure.getUserAgent());
        assertFalse(failure.isSeen());
        assertTrue(new LoginEventEntity("toby", NOW, LoginEventEntity.SUCCESS, null).isSeen());
    }

    @Test
    void recordingDropsTheAccountsEventsOlderThanNinetyDays() {
        service.record("toby", LoginEventEntity.SUCCESS, null);
        verify(repository).deleteByUidAndHappenedAtBefore("toby", NOW.minus(LoginActivityService.KEEP));
    }

    @Test
    void aLongUserAgentIsCutAndABlankOneIsNull() {
        service.record("toby", LoginEventEntity.SUCCESS, "x".repeat(400));
        assertEquals(LoginActivityService.USER_AGENT_MAX, saved().getUserAgent().length());
        LoginEventJpaRepository other = mock(LoginEventJpaRepository.class);
        new LoginActivityService(other, Clock.fixed(NOW, ZoneOffset.UTC)).record("toby", LoginEventEntity.SUCCESS, " ");
        ArgumentCaptor<LoginEventEntity> event = ArgumentCaptor.forClass(LoginEventEntity.class);
        verify(other).save(event.capture());
        assertNull(event.getValue().getUserAgent());
    }

    @Test
    void aDatabaseErrorDoesNotStopTheSignIn() {
        when(repository.save(any())).thenThrow(new IllegalStateException("database is down"));
        service.record("toby", LoginEventEntity.SUCCESS, null);  // no exception
    }

    @Test
    void activityListsTheLatestAttemptsAndCountsUnseenFailures() {
        LoginEventEntity locked = new LoginEventEntity("toby", NOW, LoginEventEntity.LOCKED, "Safari");
        LoginEventEntity success = new LoginEventEntity("toby", NOW.minusSeconds(3600), LoginEventEntity.SUCCESS, null);
        when(repository.findTop20ByUidOrderByHappenedAtDesc("toby")).thenReturn(List.of(locked, success));
        when(repository.countByUidAndSeenFalse("toby")).thenReturn(1L);
        Map<String, Object> activity = service.activity("toby");
        assertEquals(1L, activity.get("unseenFailures"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> events = (List<Map<String, Object>>) activity.get("events");
        assertEquals(2, events.size());
        assertEquals(Map.of("at", "2026-12-15T08:00:00Z", "outcome", "locked", "userAgent", "Safari"), events.get(0));
        assertEquals("success", events.get(1).get("outcome"));
        assertNull(events.get(1).get("userAgent"));
    }

    @Test
    void markSeenMarksTheOwnersFailures() {
        service.markSeen("toby");
        verify(repository).markSeen("toby");
    }
}
