package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Keeping the rules during a call: a mentor left with students and no teacher is sent out of the
 * room (to wait in the lobby) the moment the last teacher leaves, or after the grace setting.
 */
class CallSupervisorTest {

    private static final String ROOM = "room-1";
    private static final String WAITING = "WAITING_FOR_SUPERVISOR";
    private static final CallParticipant S1 = new CallParticipant("id-s1", "s1", Set.of("ROLE_STUDENT"));
    private static final CallParticipant M = new CallParticipant("id-m", "m", Set.of("ROLE_STUDENT", "ROLE_MENTOR"));
    private static final CallParticipant T = new CallParticipant("id-t", "t", Set.of("ROLE_TEACHER"));

    private final ManualCallScheduler scheduler = new ManualCallScheduler();
    private final GaleneModerators galene = mock(GaleneModerators.class);
    private final CallPresence presence = new CallPresence();
    private CallPolicySettings policy;
    private CallSupervisor supervisor;

    @BeforeEach
    void setUp() {
        policy = new CallPolicySettings();
        policy.setSupervisorRoles(List.of("ROLE_TEACHER", "ROLE_ADMIN"));
        policy.setSupervisedRoles(List.of("ROLE_MENTOR"));
        policy.setMinorRoles(List.of("ROLE_STUDENT"));
        when(galene.kick(anyString(), anyString(), anyString())).thenReturn(true);
        supervisor = new CallSupervisor(presence, policy, galene, scheduler, scheduler.clock);
    }

    private void join(String connection, CallParticipant participant) {
        presence.joined(ROOM, connection, participant);
        supervisor.onPresenceChanged(ROOM);
        scheduler.runDue();
    }

    private void leave(String connection) {
        presence.left(ROOM, connection);
        supervisor.onPresenceChanged(ROOM);
        scheduler.runDue();
    }

    /** A teacher, a student and a mentor, in that order, so nobody is sent out yet. */
    private void supervisedCall() {
        join("c-t", T);
        join("c-s1", S1);
        join("c-m", M);
        verify(galene, never()).kick(anyString(), anyString(), anyString());
    }

    @Test
    void theMentorIsSentOutAtOnceWhenTheLastTeacherLeaves() {
        supervisedCall();

        leave("c-t");

        verify(galene, times(1)).kick(ROOM, M.identity(), WAITING);
        verify(galene, never()).kick(ROOM, S1.identity(), WAITING);
    }

    @Test
    void aMentorAloneWithAStudentIsSentOutWhenTheStudentArrives() {
        join("c-m", M);
        verify(galene, never()).kick(anyString(), anyString(), anyString());

        join("c-s1", S1);

        verify(galene).kick(ROOM, M.identity(), WAITING);
    }

    @Test
    void theGraceSettingDelaysIt() {
        policy.setSupervisorGraceSeconds(60);
        supervisedCall();
        leave("c-t");

        scheduler.advance(Duration.ofSeconds(59));
        verify(galene, never()).kick(anyString(), anyString(), anyString());

        scheduler.advance(Duration.ofSeconds(1));
        verify(galene, times(1)).kick(ROOM, M.identity(), WAITING);
    }

    @Test
    void aTeacherBackWithinTheGraceMeansNobodyIsSentOut() {
        policy.setSupervisorGraceSeconds(60);
        supervisedCall();
        leave("c-t");

        scheduler.advance(Duration.ofSeconds(30));
        join("c-t2", T);
        scheduler.advance(Duration.ofSeconds(60));

        verify(galene, never()).kick(anyString(), anyString(), anyString());
    }

    @Test
    void aMentorWhoLeftDuringTheGraceIsNotSentOut() {
        policy.setSupervisorGraceSeconds(60);
        supervisedCall();
        leave("c-t");

        leave("c-m");
        scheduler.advance(Duration.ofSeconds(60));

        verify(galene, never()).kick(anyString(), anyString(), anyString());
    }

    @Test
    void aKickSpringCouldNotSendIsTriedAgain() {
        when(galene.kick(ROOM, M.identity(), WAITING)).thenReturn(false, true);
        supervisedCall();

        leave("c-t");
        verify(galene, times(1)).kick(ROOM, M.identity(), WAITING);

        scheduler.advance(CallSupervisor.RETRY_AFTER_FAILURE);
        verify(galene, times(2)).kick(ROOM, M.identity(), WAITING);

        scheduler.advance(Duration.ofSeconds(30));
        verify(galene, times(2)).kick(ROOM, M.identity(), WAITING);
    }

    @Test
    void aModeratorsHoldIsKeptUntilReleased() {
        supervisor.hold(ROOM, S1);

        assertTrue(supervisor.isHeld(ROOM, S1.identity()));
        assertFalse(supervisor.isHeld("room-2", S1.identity()));
        assertEquals(List.of(S1), supervisor.held(ROOM));

        assertEquals(S1, supervisor.release(ROOM, S1.identity()));
        assertFalse(supervisor.isHeld(ROOM, S1.identity()));
        assertNull(supervisor.release(ROOM, S1.identity()));
        assertEquals(List.of(), supervisor.held(ROOM));
    }

    @Test
    void aFinishedRoomForgetsItsHolds() {
        supervisor.hold(ROOM, S1);

        supervisor.forget(ROOM);

        assertFalse(supervisor.isHeld(ROOM, S1.identity()));
    }

    @Test
    void aSlowKickDoesNotHoldUpOtherCallers() throws Exception {
        CountDownLatch kicking = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(call -> {
            kicking.countDown();
            release.await(5, TimeUnit.SECONDS);
            return true;
        }).when(galene).kick(anyString(), anyString(), anyString());
        presence.joined(ROOM, "c-s1", S1);
        presence.joined(ROOM, "c-m", M);
        Thread schedulerThread = new Thread(() -> supervisor.reconcile(ROOM));
        schedulerThread.start();
        assertTrue(kicking.await(5, TimeUnit.SECONDS));

        // While the scheduler's thread waits on the kick, a pass request and a finished room don't wait with it.
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            supervisor.isHeld(ROOM, M.identity());
            supervisor.forget("room-2");
        });

        release.countDown();
        schedulerThread.join(5000);
        verify(galene).kick(ROOM, M.identity(), WAITING);
    }
}
