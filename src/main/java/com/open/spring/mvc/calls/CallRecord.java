package com.open.spring.mvc.calls;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

import com.open.spring.mvc.directmessages.DirectMessageService;

/**
 * A call's start or end as a message in its chat (CallRecords writes them). Like a reply's
 * [[reply:...]], it is a plain-text marker that Messages draws as one line:
 *
 *   [[call:started|<room id>|<GROUP, DM or COURSE>|<context key>]]
 *   [[call:ended|<room id>|<type>|<key>|<started at>|<ended at>|<people>|<how many more>]]
 *
 * The type and key say which call page the line's Join opens. People are "name:roles" (roles
 * comma-separated), in the order they first joined, with each name and roles URL-encoded the way
 * a page's decodeURIComponent reads them, so no name can end the marker or add a field. Only
 * Spring writes these: the group chat and DM services refuse a person's message or edit that has
 * one, and a record can't be edited or deleted.
 */
public final class CallRecord {

    /** The longest record: a DM's body holds no more (DirectMessage.body is varchar 2000). */
    static final int MAX_LENGTH = DirectMessageService.MAX_BODY_LENGTH;

    private static final String START = "[[call:";
    private static final Pattern WHOLE_RECORD = Pattern.compile("^\\s*\\[\\[call:[^\\[\\]]*\\]\\]\\s*$");

    /** Someone in the call, with the role names the call rules know them by (CallPolicy.namedRoles). */
    public record Attendee(String name, List<String> roles) {
        public Attendee {
            roles = roles == null ? List.of() : List.copyOf(roles);
        }
    }

    private CallRecord() {
    }

    public static String started(long roomId, CallContextType type, String key) {
        return START + "started|" + roomId + "|" + type.name() + "|" + encode(key) + "]]";
    }

    /**
     * The end of a call: who was there, as many as fit in a DM's body, and how many more there were.
     * people is in the order they joined.
     */
    public static String ended(long roomId, CallContextType type, String key, Instant startedAt, Instant endedAt,
            List<Attendee> people) {
        String head = START + "ended|" + roomId + "|" + type.name() + "|" + encode(key) + "|" + startedAt + "|"
                + endedAt + "|";
        StringBuilder listed = new StringBuilder();
        int shown = 0;
        for (Attendee person : people) {
            String entry = (shown == 0 ? "" : ",") + encode(person.name()) + ":" + encode(String.join(",", person.roles()));
            int more = people.size() - shown - 1;
            if (head.length() + listed.length() + entry.length() + ("|" + more + "]]").length() > MAX_LENGTH) {
                break;
            }
            listed.append(entry);
            shown++;
        }
        return head + listed + "|" + (people.size() - shown) + "]]";
    }

    /** Whether a body has a call marker anywhere: a person's message may not, since only Spring writes them. */
    public static boolean isIn(String body) {
        return body != null && body.contains(START);
    }

    /** Whether a body is one whole call marker, which Messages draws as the call's line. */
    public static boolean isRecord(String body) {
        return body != null && WHOLE_RECORD.matcher(body).matches();
    }

    // As encodeURIComponent would, near enough for decodeURIComponent: a space is %20, not +.
    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
