package com.open.spring.mvc.calls;

import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.open.spring.mvc.directmessages.DirectMessageService;
import com.open.spring.mvc.groups.GroupChatIdentityService.AuthenticatedIdentity;
import com.open.spring.mvc.groups.GroupChatRealtimeService;
import com.open.spring.mvc.groups.GroupsJpaRepository;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

import jakarta.annotation.PreDestroy;

/**
 * Keeps a record of each call in its chat (CallRecord's lines): that it started, when its room goes
 * live, and when it ends, how long it ran and who was there with their roles. A group's call is
 * recorded in the group's chat, a DM's in the DM, and a course's in its class group's chat (the
 * group named after the course, whose members are the call's). Whoever started the call writes both.
 *
 * The writes wait until the change that caused them is saved, then run on a thread of their own,
 * so a chat that can't be written (S3 down, say) never holds up the call or its safety rules. Like
 * attendance, a record is not part of the rules: one that fails is logged and the call goes on.
 */
@Component
public class CallRecords {

    private static final Logger logger = LoggerFactory.getLogger(CallRecords.class);

    private final CallAttendanceJpaRepository attendance;
    private final PersonJpaRepository people;
    private final GroupsJpaRepository groups;
    private final GroupChatRealtimeService groupChats;
    private final DirectMessageService directMessages;
    private Executor writer;
    private ExecutorService ownThread;

    /** A chat by what Messages opens it with: a group (GROUP, its id) or a DM (DM, its id). */
    public record Chat(CallContextType contextType, String contextKey) {
    }

    @Autowired
    public CallRecords(CallAttendanceJpaRepository attendance, PersonJpaRepository people, GroupsJpaRepository groups,
            GroupChatRealtimeService groupChats, DirectMessageService directMessages) {
        this(attendance, people, groups, groupChats, directMessages, null);
    }

    /** With the executor the writes run on; null makes a thread of their own the first time one is needed. */
    CallRecords(CallAttendanceJpaRepository attendance, PersonJpaRepository people, GroupsJpaRepository groups,
            GroupChatRealtimeService groupChats, DirectMessageService directMessages, Executor writer) {
        this.attendance = attendance;
        this.people = people;
        this.groups = groups;
        this.groupChats = groupChats;
        this.directMessages = directMessages;
        this.writer = writer;
    }

    /** The room just went live with this person in it: they started the call. */
    public void started(CallRoomEntity room, CallParticipant starter) {
        CallContextType type = room.getContextType();
        String key = room.getContextKey();
        String record = CallRecord.started(room.getId(), type, key);
        String uid = starter.uid();
        later(() -> write(type, key, uid, record, true));
    }

    /**
     * The room's call just ended. Who was there comes from its attendance, which survives Spring
     * restarting during the call; the first to join started it. It ran until the last person left,
     * not until the empty room closed a few seconds later.
     */
    public void ended(CallRoomEntity room) {
        Long roomId = room.getId();
        CallContextType type = room.getContextType();
        String key = room.getContextKey();
        Instant startedAt = room.getStartedAt();
        Instant endedAt = room.getEndedAt();
        if (startedAt == null) {
            return;
        }
        later(() -> {
            // A write that waited behind a slow chat can run after the room's next call: its people
            // joined after this one ended, so they are left out.
            List<CallAttendanceEntity> rows =
                    attendance.findByCallRoomIdAndLeftAtGreaterThanEqualOrderByJoinedAtAsc(roomId, startedAt).stream()
                            .filter(row -> endedAt == null || row.getJoinedAt() == null || !row.getJoinedAt().isAfter(endedAt))
                            .toList();
            if (rows.isEmpty()) {
                logger.warn("Call room {} ended with no attendance, so its chat gets no record of it", roomId);
                return;
            }
            Instant lastLeft = rows.stream().map(CallAttendanceEntity::getLeftAt).filter(Objects::nonNull)
                    .max(Comparator.naturalOrder()).orElse(endedAt);
            String record = CallRecord.ended(roomId, type, key, startedAt, lastLeft, attendees(rows));
            write(type, key, rows.get(0).getUid(), record, false);
        });
    }

    // Each person once, in the order they first joined, by the name they have now.
    private List<CallRecord.Attendee> attendees(List<CallAttendanceEntity> rows) {
        Map<String, CallRecord.Attendee> byUid = new LinkedHashMap<>();
        for (CallAttendanceEntity row : rows) {
            if (row.getUid() == null || byUid.containsKey(row.getUid())) {
                continue;
            }
            Person person = people.findByUid(row.getUid());
            String name = person == null || person.getName() == null ? row.getUid() : person.getName();
            List<String> roles = row.getRoles() == null ? List.of()
                    : Arrays.stream(row.getRoles().split(",")).filter(role -> !role.isBlank()).toList();
            byUid.put(row.getUid(), new CallRecord.Attendee(name, roles));
        }
        return List.copyOf(byUid.values());
    }

    /**
     * The chat a call's record is kept in, which the call page shows beside the call: a group's or
     * DM's own chat, or a course's class group's (the group named after the course). Empty for a
     * course whose class group doesn't exist.
     */
    public Optional<Chat> chatOf(CallContextType type, String key) {
        return switch (type) {
            case GROUP, DM -> Optional.of(new Chat(type, key));
            case COURSE -> groups.findByName(key).map(classGroup -> new Chat(CallContextType.GROUP, String.valueOf(classGroup.getId())));
        };
    }

    // Into the call's chat, as the person who started it.
    private void write(CallContextType type, String key, String authorUid, String record, boolean notify) {
        Optional<Chat> chat = chatOf(type, key);
        if (chat.isEmpty()) {
            logger.warn("Course {} has no class group, so its call isn't recorded", key);
            return;
        }
        Person author = authorUid == null ? null : people.findByUid(authorUid);
        if (author == null) {
            logger.warn("The person who started a call in {} {} is gone, so its chat gets no record", type, key);
            return;
        }
        long chatId = Long.parseLong(chat.get().contextKey());
        if (chat.get().contextType() == CallContextType.DM) {
            directMessages.postRecord(chatId, author, record, notify);
        } else {
            groupChats.publishRecord(chatId, record, new AuthenticatedIdentity(author.getUid(), author.getName()));
        }
    }

    // Once the change is saved, on the records' thread; a write that fails is logged.
    private void later(Runnable write) {
        Runnable guarded = () -> {
            try {
                write.run();
            } catch (RuntimeException e) {
                logger.error("A call's record could not be written into its chat", e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    writer().execute(guarded);
                }
            });
        } else {
            writer().execute(guarded);
        }
    }

    private synchronized Executor writer() {
        if (writer == null) {
            ownThread = Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "calls-records");
                thread.setDaemon(true);
                return thread;
            });
            writer = ownThread;
        }
        return writer;
    }

    @PreDestroy
    public synchronized void stop() {
        if (ownThread != null) {
            ownThread.shutdown();
        }
    }
}
