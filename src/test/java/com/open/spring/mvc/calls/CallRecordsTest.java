package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.open.spring.mvc.groups.GroupChatIdentityService.AuthenticatedIdentity;
import com.open.spring.mvc.person.Person;

/**
 * The call's own lines in its chat (CallRecords): "started a call" when its room goes live, and when
 * it ends, how long it ran and who was there. They go to the group's chat, the DM, or a course's
 * class group, written by whoever started the call, on a thread of their own once the change is saved.
 */
class CallRecordsTest {

    private CallTestStore store;
    private Person ada;
    private Person mort;

    @BeforeEach
    void setUp() {
        store = new CallTestStore();
        ada = store.person(1, "ada", "ROLE_USER", "ROLE_STUDENT");
        ada.setName("Ada Lovelace");
        Person grace = store.person(3, "grace", "ROLE_USER", "ROLE_STUDENT", "ROLE_MENTOR");
        grace.setName("Grace Hopper");
        mort = store.person(4, "mort", "ROLE_USER", "ROLE_TEACHER");
        mort.setName("Mr. Mortensen");
        store.group(12, "Binary Beasts", ada, grace);
    }

    private CallParticipant passFor(String uid, String... roles) {
        CallParticipant participant = new CallParticipant(CallTestStore.identityOf(uid), uid, Set.of(roles));
        store.presence.rememberPass(participant);
        return participant;
    }

    private void joined(CallRoomEntity room, String connection, CallParticipant who) {
        store.connections.joined(room.getRoomName(), connection, who.identity());
        store.scheduler.runDue();
    }

    private void left(CallRoomEntity room, String connection, CallParticipant who) {
        store.connections.left(room.getRoomName(), connection, who.identity());
        store.scheduler.runDue();
    }

    // Everyone left: the call ends once the room has stayed empty.
    private void emptied() {
        store.scheduler.advance(CallConnectionService.FINISH_AFTER);
        store.scheduler.runDue();
    }

    private static AuthenticatedIdentity author(String uid, String name) {
        return argThat(identity -> identity != null && uid.equals(identity.getUid()) && name.equals(identity.getDisplayName()));
    }

    private String endedRecordIn(long groupId) {
        ArgumentCaptor<String> records = ArgumentCaptor.forClass(String.class);
        verify(store.groupChats, times(2)).publishRecord(eq(groupId), records.capture(), any());
        return records.getAllValues().get(1);
    }

    @Test
    void aGroupCallsFirstJoinWritesThatItStartedIntoTheGroupsChatOnceTheWriteRuns() {
        CallRoomEntity room = store.service.openFor(ada, CallContextType.GROUP, "12", null);

        joined(room, "c1", passFor("ada", "ROLE_STUDENT"));
        verifyNoInteractions(store.groupChats); // not on the thread that heard Galène
        store.writeRecords();

        verify(store.groupChats).publishRecord(eq(12L), eq("[[call:started|" + room.getId() + "|GROUP|12]]"),
                author("ada", "Ada Lovelace"));
    }

    @Test
    void someoneJoiningACallThatIsAlreadyOnWritesNothingNew() {
        CallRoomEntity room = store.service.openFor(ada, CallContextType.GROUP, "12", null);
        joined(room, "c1", passFor("ada", "ROLE_STUDENT"));
        joined(room, "c2", passFor("mort", "ROLE_TEACHER"));

        store.writeRecords();

        verify(store.groupChats, times(1)).publishRecord(anyLong(), anyString(), any());
    }

    @Test
    void whenTheCallEndsItsChatGetsHowLongItRanAndWhoWasThereInTheOrderTheyCame() {
        CallRoomEntity room = store.service.openFor(ada, CallContextType.GROUP, "12", null);
        CallParticipant adaIn = passFor("ada", "ROLE_STUDENT");
        CallParticipant mortIn = passFor("mort", "ROLE_TEACHER");
        CallParticipant graceIn = passFor("grace", "ROLE_STUDENT", "ROLE_MENTOR");
        joined(room, "c1", adaIn);
        joined(room, "c2", mortIn);
        joined(room, "c3", graceIn);
        left(room, "c3", graceIn);
        left(room, "c2", mortIn);
        left(room, "c1", adaIn);
        emptied();
        store.writeRecords();

        String ended = endedRecordIn(12L);
        List<CallAttendanceEntity> rows = store.attendanceRows();
        assertEquals("[[call:ended|" + room.getId() + "|GROUP|12|" + room.getStartedAt() + "|" + rows.get(0).getLeftAt()
                + "|Ada%20Lovelace:ROLE_STUDENT,Mr.%20Mortensen:ROLE_TEACHER,Grace%20Hopper:ROLE_MENTOR%2CROLE_STUDENT|0]]",
                ended, "ends when the last person left, not when the empty room closed");
        verify(store.groupChats, times(2)).publishRecord(eq(12L), anyString(), author("ada", "Ada Lovelace"));
    }

    @Test
    void someoneWhoLeftAndCameBackIsListedOnce() {
        CallRoomEntity room = store.service.openFor(ada, CallContextType.GROUP, "12", null);
        CallParticipant adaIn = passFor("ada", "ROLE_STUDENT");
        CallParticipant mortIn = passFor("mort", "ROLE_TEACHER");
        joined(room, "c1", adaIn);
        joined(room, "c2", mortIn);
        left(room, "c1", adaIn);
        joined(room, "c3", adaIn);
        left(room, "c3", adaIn);
        left(room, "c2", mortIn);
        emptied();
        store.writeRecords();

        assertTrue(endedRecordIn(12L).contains("|Ada%20Lovelace:ROLE_STUDENT,Mr.%20Mortensen:ROLE_TEACHER|0]]"));
    }

    @Test
    void anEndWrittenLateLeavesOutTheRoomsNextCall() {
        CallRoomEntity room = store.service.openFor(ada, CallContextType.GROUP, "12", null);
        CallParticipant adaIn = passFor("ada", "ROLE_STUDENT");
        CallParticipant mortIn = passFor("mort", "ROLE_TEACHER");
        joined(room, "c1", adaIn);
        left(room, "c1", adaIn);
        emptied();
        Instant adaLeft = store.attendanceRows().get(0).getLeftAt();
        // The first call's lines wait behind a slow chat write while the room's next call comes and goes.
        joined(room, "c2", mortIn);
        left(room, "c2", mortIn);
        emptied();

        store.writeRecords();

        ArgumentCaptor<String> records = ArgumentCaptor.forClass(String.class);
        verify(store.groupChats, times(4)).publishRecord(eq(12L), records.capture(), any());
        String firstEnd = records.getAllValues().get(1);
        assertTrue(firstEnd.startsWith("[[call:ended|"), firstEnd);
        assertTrue(firstEnd.endsWith("|" + adaLeft + "|Ada%20Lovelace:ROLE_STUDENT|0]]"),
                "only the first call's people, and it ended when Ada left: " + firstEnd);
    }

    @Test
    void aDirectMessageCallsStartIsPushedAndItsEndIsNot() {
        store.conversation(34, ada, mort);
        CallRoomEntity room = store.service.openFor(ada, CallContextType.DM, "34", null);
        CallParticipant adaIn = passFor("ada", "ROLE_STUDENT");
        joined(room, "c1", adaIn);
        store.writeRecords();
        verify(store.directMessages).postRecord(34L, ada, "[[call:started|" + room.getId() + "|DM|34]]", true);

        left(room, "c1", adaIn);
        emptied();
        store.writeRecords();

        verify(store.directMessages).postRecord(eq(34L), eq(ada), argThat(body -> body.startsWith("[[call:ended|")), eq(false));
        verifyNoInteractions(store.groupChats);
    }

    @Test
    void aCourseCallIsRecordedInItsClassGroupsChat() {
        store.group(20, "CSA", ada, mort);
        CallRoomEntity room = store.service.openFor(mort, CallContextType.COURSE, "csa", null);

        joined(room, "c1", passFor("mort", "ROLE_TEACHER"));
        store.writeRecords();

        verify(store.groupChats).publishRecord(eq(20L), eq("[[call:started|" + room.getId() + "|COURSE|CSA]]"),
                author("mort", "Mr. Mortensen"));
    }

    @Test
    void aChatThatCantBeWrittenLeavesTheCallAsItWas() {
        CallRoomEntity room = store.service.openFor(ada, CallContextType.GROUP, "12", null);
        doThrow(new IllegalStateException("S3 is down")).when(store.groupChats).publishRecord(anyLong(), anyString(), any());
        CallParticipant adaIn = passFor("ada", "ROLE_STUDENT");

        joined(room, "c1", adaIn);
        assertDoesNotThrow(store::writeRecords);

        assertEquals(CallState.LIVE, room.getState());
        assertTrue(store.presence.isPresent(room.getRoomName(), adaIn.identity()));
    }

    @Test
    void aTeacherEndingTheCallForEveryoneWritesItsEnd() {
        CallRoomEntity room = store.service.openFor(ada, CallContextType.GROUP, "12", null);
        joined(room, "c1", passFor("ada", "ROLE_STUDENT"));
        joined(room, "c2", passFor("mort", "ROLE_TEACHER"));

        store.connections.finished(room);
        store.writeRecords();

        assertTrue(endedRecordIn(12L).endsWith("|Ada%20Lovelace:ROLE_STUDENT,Mr.%20Mortensen:ROLE_TEACHER|0]]"));
    }

    @Test
    void springCatchingUpWithACallStillOnWritesNoSecondStart() {
        CallRoomEntity room = store.service.openFor(ada, CallContextType.GROUP, "12", null);
        CallParticipant adaIn = passFor("ada", "ROLE_STUDENT");
        joined(room, "c1", adaIn);
        store.writeRecords();

        store.connections.synced(room.getRoomName(), Map.of("c1", adaIn.identity(), "c9", passFor("mort", "ROLE_TEACHER").identity()));
        store.writeRecords();

        verify(store.groupChats, times(1)).publishRecord(anyLong(), anyString(), any());
        verify(store.directMessages, never()).postRecord(anyLong(), any(), anyString(), anyBoolean());
    }
}
