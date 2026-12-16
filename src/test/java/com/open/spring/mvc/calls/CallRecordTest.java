package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.open.spring.mvc.directmessages.DirectMessageService;

class CallRecordTest {

    private static final Instant STARTED = Instant.parse("2026-12-09T18:00:00Z");
    private static final Instant ENDED = Instant.parse("2026-12-09T18:23:00Z");

    @Test
    void aStartNamesTheRoomAndWhereItsCallPageIs() {
        assertEquals("[[call:started|5|GROUP|12]]", CallRecord.started(5L, CallContextType.GROUP, "12"));
        assertEquals("[[call:started|7|COURSE|CSA]]", CallRecord.started(7L, CallContextType.COURSE, "CSA"));
    }

    @Test
    void anEndSaysWhenItRanAndWhoWasThereWithTheirRoles() {
        String record = CallRecord.ended(5L, CallContextType.DM, "34", STARTED, ENDED, List.of(
                new CallRecord.Attendee("Ada Lovelace", List.of("ROLE_ADMIN", "ROLE_TEACHER")),
                new CallRecord.Attendee("Bo", List.of())));

        assertEquals("[[call:ended|5|DM|34|2026-12-09T18:00:00Z|2026-12-09T18:23:00Z"
                + "|Ada%20Lovelace:ROLE_ADMIN%2CROLE_TEACHER,Bo:|0]]", record);
    }

    @Test
    void namesAreEncodedSoNoNameCanEndTheRecordOrAddAField() {
        String record = CallRecord.ended(5L, CallContextType.GROUP, "12", STARTED, ENDED, List.of(
                new CallRecord.Attendee("a]]|b[[c:d,e~f+g", List.of("ROLE_STUDENT"))));

        assertTrue(CallRecord.isRecord(record), record);
        String people = fields(record).get(6);
        assertEquals("a%5D%5D%7Cb%5B%5Bc%3Ad%2Ce%7Ef%2Bg:ROLE_STUDENT", people);
    }

    @Test
    void aBigCallListsWhoFitsInADirectMessageAndCountsTheRest() {
        List<CallRecord.Attendee> people = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            people.add(new CallRecord.Attendee("Student With A Fairly Long Name " + i, List.of("ROLE_STUDENT")));
        }

        String record = CallRecord.ended(5L, CallContextType.COURSE, "CSA", STARTED, ENDED, people);

        assertTrue(record.length() <= DirectMessageService.MAX_BODY_LENGTH, "length " + record.length());
        List<String> fields = fields(record);
        int listed = fields.get(6).split(",").length;
        assertTrue(listed > 10 && listed < 200, "listed " + listed);
        assertEquals(String.valueOf(200 - listed), fields.get(7));
        assertTrue(fields.get(6).startsWith("Student%20With%20A%20Fairly%20Long%20Name%200:"), "first joined, first listed");
    }

    @Test
    void anyCallMarkerInABodyIsFoundButOtherMarkersAreNot() {
        assertTrue(CallRecord.isIn("[[call:started|5|GROUP|12]]"));
        assertTrue(CallRecord.isIn("look <b>[[call:</b> here"));
        assertFalse(CallRecord.isIn("[[reply:9|Ada|hi]] hello"));
        assertFalse(CallRecord.isIn("we had a call today"));
        assertFalse(CallRecord.isIn(null));
    }

    @Test
    void onlyABodyThatIsOneWholeMarkerIsARecord() {
        assertTrue(CallRecord.isRecord(" [[call:started|5|GROUP|12]] "));
        assertFalse(CallRecord.isRecord("[[call:started|5|GROUP|12]] and more"));
        assertFalse(CallRecord.isRecord("hi [[call:started|5|GROUP|12]]"));
        assertFalse(CallRecord.isRecord("[[pin:5]]"));
        assertFalse(CallRecord.isRecord(null));
    }

    // The marker's fields, in order, after "call:".
    private static List<String> fields(String record) {
        Matcher matcher = Pattern.compile("^\\[\\[call:(.*)\\]\\]$").matcher(record);
        assertTrue(matcher.matches(), record);
        return List.of(matcher.group(1).split("\\|", -1));
    }
}
