package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;

import com.open.spring.mvc.person.Person;

/**
 * What Spring does when Galène reports someone joining or leaving a call's room (through Spring's
 * own connection to it): presence, attendance and the room's state, the checks on each new
 * connection, and the room finishing once it is empty.
 */
class CallConnectionServiceTest {

    private CallTestStore store;
    private CallRoomEntity room;
    private String roomName;

    @BeforeEach
    void setUp() {
        store = new CallTestStore();
        Person ada = store.person(1, "ada", "ROLE_USER", "ROLE_STUDENT");
        Person grace = store.person(3, "grace", "ROLE_USER", "ROLE_STUDENT", "ROLE_MENTOR");
        store.person(4, "mort", "ROLE_USER", "ROLE_TEACHER");
        store.group(12, "Binary Beasts", ada, grace);
        room = store.service.openFor(ada, CallContextType.GROUP, "12", null);
        roomName = room.getRoomName();
    }

    /** Spring gave this person a pass, as POST /api/calls/{id}/token does. */
    private CallParticipant passFor(String uid, String... roles) {
        CallParticipant participant = new CallParticipant(CallTestStore.identityOf(uid), uid, Set.of(roles));
        store.presence.rememberPass(participant);
        return participant;
    }

    private void joined(String connection, CallParticipant who) {
        store.connections.joined(roomName, connection, who.identity());
        store.scheduler.runDue();
    }

    private void left(String connection, CallParticipant who) {
        store.connections.left(roomName, connection, who.identity());
        store.scheduler.runDue();
    }

    private boolean present(CallParticipant who) {
        return store.presence.isPresent(roomName, who.identity());
    }

    @Test
    void aJoinIsRecordedInPresenceAttendanceAndTheRoomsState() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");

        joined("c1", ada);

        assertTrue(present(ada));
        List<CallAttendanceEntity> rows = store.attendanceRows();
        assertEquals(1, rows.size());
        assertEquals(room.getId(), rows.get(0).getCallRoomId());
        assertEquals("ada", rows.get(0).getUid());
        assertEquals(ada.identity(), rows.get(0).getIdentity());
        assertEquals("ROLE_STUDENT", rows.get(0).getRoles());
        assertNotNull(rows.get(0).getJoinedAt());
        assertNull(rows.get(0).getLeftAt());
        assertEquals(CallState.LIVE, room.getState());
        assertNotNull(room.getStartedAt());
        verify(store.galene, atLeastOnce()).publish(eq(roomName), any());
        verify(store.galene, never()).kickConnection(anyString(), anyString(), anyString());
    }

    @Test
    void aSecondTabAddsNoSecondAttendanceRow() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");

        joined("c1", ada);
        joined("c2", ada);

        assertEquals(1, store.attendanceRows().size());
    }

    @Test
    void attendanceClosesWhenTheirLastConnectionLeaves() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        joined("c1", ada);
        joined("c2", ada);

        left("c1", ada);
        assertNull(store.attendanceRows().get(0).getLeftAt());

        left("c2", ada);
        assertNotNull(store.attendanceRows().get(0).getLeftAt());
        assertTrue(store.presence.present(roomName).isEmpty());
    }

    @Test
    void theCallEndsAShortWhileAfterTheLastPersonLeaves() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        joined("c1", ada);

        left("c1", ada);
        assertEquals(CallState.LIVE, room.getState());

        store.scheduler.advance(CallConnectionService.FINISH_AFTER);
        assertEquals(CallState.IDLE, room.getState());
        assertNotNull(room.getEndedAt());
    }

    @Test
    void theCallEndsTenSecondsAfterTheRoomLastEmptiedNotAfterTheFirstTime() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        joined("c1", ada);
        left("c1", ada); // empty at 0 s
        store.scheduler.advance(Duration.ofSeconds(5));
        joined("c2", ada); // back at 5 s
        store.scheduler.advance(Duration.ofSeconds(4));
        left("c2", ada); // empty again at 9 s

        store.scheduler.advance(Duration.ofSeconds(1));
        assertEquals(CallState.LIVE, room.getState(), "10 s after the first time it emptied, it has only been empty 1 s");

        store.scheduler.advance(Duration.ofSeconds(9));
        assertEquals(CallState.IDLE, room.getState());
    }

    @Test
    void aQuickRejoinKeepsTheCallLive() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        joined("c1", ada);
        left("c1", ada);

        store.scheduler.advance(Duration.ofSeconds(2));
        joined("c2", ada);
        store.scheduler.advance(CallConnectionService.FINISH_AFTER);

        assertEquals(CallState.LIVE, room.getState());
        verify(store.messaging, never()).convertAndSend("/topic/group/12", new CallEvent("callServer", room.getId(), "ended", 0));
    }

    @Test
    void theGroupChatHearsThatTheCallIsLiveAndThenOver() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");

        joined("c1", ada);
        verify(store.messaging).convertAndSend("/topic/group/12", new CallEvent("callServer", room.getId(), "live", 1));

        left("c1", ada);
        verify(store.messaging).convertAndSend("/topic/group/12", new CallEvent("callServer", room.getId(), "live", 0));

        store.scheduler.advance(CallConnectionService.FINISH_AFTER);
        verify(store.messaging).convertAndSend("/topic/group/12", new CallEvent("callServer", room.getId(), "ended", 0));
    }

    @Test
    void someoneWithNoPassFromSpringIsSentOutToAskForOne() {
        CallParticipant stranger = new CallParticipant(CallTestStore.identityOf("ada"), "ada", Set.of("ROLE_STUDENT"));

        joined("c1", stranger);

        verify(store.galene).kickConnection(roomName, "c1", "REJOIN");
        assertTrue(store.presence.present(roomName).isEmpty());
        assertTrue(store.attendanceRows().isEmpty());
        assertEquals(CallState.IDLE, room.getState());
    }

    @Test
    void aRemovedPersonUsingAnOldPassIsSentOut() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        store.presence.markRemoved(roomName, ada.identity());

        joined("c1", ada);

        verify(store.galene).kickConnection(roomName, "c1", "REMOVED");
        assertTrue(store.presence.present(roomName).isEmpty());
    }

    @Test
    void aPausedPersonUsingAnOldPassIsSentOut() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        store.supervisor.hold(roomName, ada);

        joined("c1", ada);

        verify(store.galene).kickConnection(roomName, "c1", "PAUSED");
        assertTrue(store.presence.present(roomName).isEmpty());
    }

    @Test
    void aPassUsedAfterTheRulesChangedIsSentOut() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        joined("c1", ada);
        // Grace got her pass while a teacher was here; he left before she joined.
        CallParticipant grace = passFor("grace", "ROLE_STUDENT", "ROLE_MENTOR");

        joined("c-g", grace);

        verify(store.galene).kickConnection(roomName, "c-g", "WAITING_FOR_SUPERVISOR");
        assertTrue(present(ada));
        assertEquals(1, store.presence.present(roomName).size());
    }

    @Test
    void theMentorIsSentOutWhenTheLastTeacherLeaves() {
        CallParticipant mort = passFor("mort", "ROLE_TEACHER");
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        CallParticipant grace = passFor("grace", "ROLE_STUDENT", "ROLE_MENTOR");
        joined("c-t", mort);
        joined("c-a", ada);
        joined("c-g", grace);

        left("c-t", mort);

        verify(store.galene).kick(roomName, grace.identity(), "WAITING_FOR_SUPERVISOR");
    }

    @Test
    void aJoinWhoseAttendanceCantBeWrittenStillCountsAndIsAnnounced() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        when(store.attendance.findFirstByCallRoomIdAndIdentityAndLeftAtIsNull(anyLong(), anyString()))
                .thenThrow(new CannotAcquireLockException("database is locked"));

        joined("c1", ada);

        assertTrue(present(ada));
        assertEquals(CallState.LIVE, room.getState());
        verify(store.galene, atLeastOnce()).publish(eq(roomName), any());
    }

    @Test
    void attendanceThatCantBeWrittenDoesntStopTheSafetyRules() {
        CallParticipant mort = passFor("mort", "ROLE_TEACHER");
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        CallParticipant grace = passFor("grace", "ROLE_STUDENT", "ROLE_MENTOR");
        joined("c-t", mort);
        joined("c-a", ada);
        joined("c-g", grace);
        when(store.attendance.findFirstByCallRoomIdAndIdentityAndLeftAtIsNull(anyLong(), anyString()))
                .thenThrow(new CannotAcquireLockException("database is locked"));

        left("c-t", mort);

        assertFalse(present(mort));
        verify(store.galene).kick(roomName, grace.identity(), "WAITING_FOR_SUPERVISOR");
    }

    @Test
    void someoneSpringCantLookUpInAttendanceIsSentOutToAskForAPass() {
        String stranger = CallTestStore.identityOf("ada"); // no pass since Spring restarted
        when(store.attendance.findFirstByCallRoomIdAndIdentityAndLeftAtIsNull(anyLong(), anyString()))
                .thenThrow(new CannotAcquireLockException("database is locked"));

        store.connections.joined(roomName, "c1", stranger);
        store.scheduler.runDue();

        verify(store.galene).kickConnection(roomName, "c1", "REJOIN");
        assertTrue(store.presence.present(roomName).isEmpty());
    }

    @Test
    void aConnectionSentOutChangesNothingWhenItLeaves() {
        CallParticipant stranger = new CallParticipant(CallTestStore.identityOf("ada"), "ada", Set.of("ROLE_STUDENT"));
        joined("c1", stranger);

        left("c1", stranger);

        verify(store.messaging, never()).convertAndSend(anyString(), any(Object.class));
        verify(store.galene, never()).publish(anyString(), any());
    }

    @Test
    void afterSpringRestartsTheOpenAttendanceRowSaysWhoSomeoneIs() {
        CallParticipant ada = new CallParticipant(CallTestStore.identityOf("ada"), "ada", Set.of("ROLE_STUDENT"));
        store.attendance.save(CallAttendanceEntity.joined(room.getId(), ada, Instant.now()));

        store.connections.synced(roomName, Map.of("c1", ada.identity()));

        verify(store.galene, never()).kickConnection(anyString(), anyString(), anyString());
        assertEquals(List.of(ada), List.copyOf(store.presence.present(roomName)));
        assertEquals(1, store.attendanceRows().size());
    }

    @Test
    void catchingUpWithGaleneRecordsWhoCameAndWent() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        CallParticipant mort = passFor("mort", "ROLE_TEACHER");
        joined("c1", ada);

        // Spring's connection dropped; while it was down Ada left and Mr. Mortensen came.
        store.connections.synced(roomName, Map.of("c2", mort.identity()));
        store.scheduler.runDue();

        assertEquals(List.of(mort), List.copyOf(store.presence.present(roomName)));
        CallAttendanceEntity adaRow = store.attendanceRows().get(0);
        assertNotNull(adaRow.getLeftAt());
        assertEquals(2, store.attendanceRows().size());
    }

    @Test
    void catchingUpChecksAConnectionWhoseIdNowNamesSomeoneElse() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        joined("c1", ada);
        String stranger = CallTestStore.identityOf("grace"); // Spring gave her no pass

        // While Spring's connection was down, Ada left and someone else joined with the same connection id.
        store.connections.synced(roomName, Map.of("c1", stranger));
        store.scheduler.runDue();

        assertFalse(present(ada));
        assertNotNull(store.attendanceRows().get(0).getLeftAt());
        verify(store.galene).kickConnection(roomName, "c1", "REJOIN");
    }

    @Test
    void whenSpringGivesUpOnGaleneTheRoomCountsAsEmpty() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        joined("c1", ada);

        store.connections.synced(roomName, Map.of());
        store.scheduler.advance(CallConnectionService.FINISH_AFTER);

        assertTrue(store.presence.present(roomName).isEmpty());
        assertEquals(CallState.IDLE, room.getState());
        assertNotNull(store.attendanceRows().get(0).getLeftAt());
    }

    @Test
    void aRoomThatIsNotOursIsIgnored() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");

        store.connections.joined("someone-elses-room", "c1", ada.identity());

        assertTrue(store.presence.present("someone-elses-room").isEmpty());
        assertTrue(store.attendanceRows().isEmpty());
        verify(store.galene, never()).kickConnection(anyString(), anyString(), anyString());
    }

    @Test
    void liveRoomsAreWatchedWhenSpringStarts() {
        room.setState(CallState.LIVE);

        store.connections.watchLiveRooms();

        verify(store.galene).watch(roomName);
    }

    @Test
    void nothingIsWatchedWhileCallsAreOff() {
        room.setState(CallState.LIVE);
        store.properties.setEnabled(false);

        store.connections.watchLiveRooms();

        verify(store.galene, never()).watch(anyString());
    }

    /** A display's pass, as POST /api/calls/{id}/display gives a teacher for a classroom TV. */
    private String displayPass(String uid) {
        String identity = CallIdentity.ofDisplay(uid, CallTestStore.GALENE_KEY);
        store.presence.rememberDisplay(identity);
        return identity;
    }

    @Test
    void aDisplayWatchingIsNotAPersonInTheCall() {
        String display = displayPass("mort");

        store.connections.joined(roomName, "c-tv", display);
        store.scheduler.runDue();

        verify(store.galene, never()).kickConnection(anyString(), anyString(), anyString());
        assertTrue(store.presence.present(roomName).isEmpty());
        assertTrue(store.attendanceRows().isEmpty());
        assertEquals(CallState.IDLE, room.getState());
        verify(store.galene, never()).publish(anyString(), any());
        verifyNoInteractions(store.messaging);
    }

    @Test
    void aDisplaySignedInAsATeacherIsNeverTheSupervisor() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        joined("c-a", ada);
        store.connections.joined(roomName, "c-tv", displayPass("mort"));
        CallParticipant grace = passFor("grace", "ROLE_STUDENT", "ROLE_MENTOR");

        joined("c-g", grace);

        verify(store.galene).kickConnection(roomName, "c-g", "WAITING_FOR_SUPERVISOR");
        assertFalse(present(grace));
    }

    @Test
    void aCallEndsWhenItsPeopleLeaveEvenWithADisplayWatching() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        joined("c-a", ada);
        store.connections.joined(roomName, "c-tv", displayPass("mort"));

        left("c-a", ada);
        store.scheduler.advance(CallConnectionService.FINISH_AFTER);

        assertEquals(CallState.IDLE, room.getState());
    }

    @Test
    void aDisplayLeavingChangesNothing() {
        CallParticipant ada = passFor("ada", "ROLE_STUDENT");
        joined("c-a", ada);
        String display = displayPass("mort");
        store.connections.joined(roomName, "c-tv", display);
        clearInvocations(store.galene, store.messaging);

        store.connections.left(roomName, "c-tv", display);
        store.scheduler.runDue();

        verify(store.galene, never()).publish(anyString(), any());
        verifyNoInteractions(store.messaging);
        assertTrue(present(ada));
        assertEquals(CallState.LIVE, room.getState());
    }

    @Test
    void catchingUpWithGaleneLeavesADisplayAlone() {
        String display = displayPass("mort");

        store.connections.synced(roomName, Map.of("c-tv", display));

        verify(store.galene, never()).kickConnection(anyString(), anyString(), anyString());
        assertTrue(store.presence.present(roomName).isEmpty());
    }
}
