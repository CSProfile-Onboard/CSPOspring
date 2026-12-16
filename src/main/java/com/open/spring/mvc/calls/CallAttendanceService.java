package com.open.spring.mvc.calls;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Attendance from what Spring's connection to each room hears (CallConnectionService): one open row
 * per person in a room, closed when their last connection leaves.
 */
@Service
public class CallAttendanceService {

    private final CallAttendanceJpaRepository attendance;
    private final CallsProperties properties;

    public CallAttendanceService(CallAttendanceJpaRepository attendance, CallsProperties properties) {
        this.attendance = attendance;
        this.properties = properties;
    }

    /** A row for this person, unless they already have an open one (a second tab, or someone Spring caught up with after a restart). */
    public void joined(CallRoomEntity room, CallParticipant participant) {
        if (attendance.findFirstByCallRoomIdAndIdentityAndLeftAtIsNull(room.getId(), participant.identity()).isEmpty()) {
            attendance.save(CallAttendanceEntity.joined(room.getId(), participant, Instant.now()));
        }
    }

    /**
     * Who an open row says this identity is: how Spring knows someone who was in the room before it
     * restarted. Empty when there is no open row, or it has no uid.
     */
    public Optional<CallParticipant> openParticipant(CallRoomEntity room, String identity) {
        return attendance.findFirstByCallRoomIdAndIdentityAndLeftAtIsNull(room.getId(), identity)
                .filter(row -> row.getUid() != null)
                .map(row -> new CallParticipant(identity, row.getUid(), rolesIn(row.getRoles())));
    }

    /** Called when this person's last connection to the room has left. */
    public void left(CallRoomEntity room, String identity) {
        attendance.findFirstByCallRoomIdAndIdentityAndLeftAtIsNull(room.getId(), identity).ifPresent(row -> {
            row.setLeftAt(Instant.now());
            attendance.save(row);
        });
    }

    public void roomFinished(CallRoomEntity room) {
        Instant now = Instant.now();
        List<CallAttendanceEntity> open = attendance.findByCallRoomIdAndLeftAtIsNull(room.getId());
        open.forEach(row -> row.setLeftAt(now));
        attendance.saveAll(open);
    }

    private static Set<String> rolesIn(String roles) {
        if (roles == null) {
            return Set.of();
        }
        return Arrays.stream(roles.split(",")).filter(role -> !role.isBlank()).collect(Collectors.toSet());
    }

    /** Every night, the rows of people who joined more than calls.attendance-days ago. */
    @Scheduled(cron = "0 30 3 * * *")
    public void deleteOldRows() {
        if (!properties.isEnabled()) {
            return; // the table isn't made while calls are off
        }
        attendance.deleteJoinedBefore(Instant.now().minus(Duration.ofDays(properties.getAttendanceDays())));
    }
}
