package com.open.spring.mvc.directmessages;

/**
 * Live "who is typing / who has read" signals, broadcast to
 * {@code /topic/dm/{conversationId}/status}. They go on their own topic, never on
 * {@code /topic/dm/{id}}: clients treat every frame on that topic as a message, so a
 * status frame there would show up as a blank one.
 *
 * {@code type} is "typing", "stopped-typing" or "read". Fields a type doesn't use are null. A page shows
 * "typing" for a few seconds unless another arrives, so "stopped-typing" only clears it sooner.
 */
public record DirectMessageStatusEvent(
        String type,
        Long conversationId,
        String uid,
        String name,
        Long lastReadMessageId,
        String readAt) {

    public static final String TYPING = "typing";
    public static final String STOPPED_TYPING = "stopped-typing";
    public static final String READ = "read";

    public static DirectMessageStatusEvent typing(Long conversationId, String uid, String name) {
        return new DirectMessageStatusEvent(TYPING, conversationId, uid, name, null, null);
    }

    public static DirectMessageStatusEvent stoppedTyping(Long conversationId, String uid, String name) {
        return new DirectMessageStatusEvent(STOPPED_TYPING, conversationId, uid, name, null, null);
    }

    /** {@code readAt} is an ISO-8601 instant, or null for a marker saved before read times existed. */
    public static DirectMessageStatusEvent read(
            Long conversationId, String uid, String name, Long lastReadMessageId, String readAt) {
        return new DirectMessageStatusEvent(READ, conversationId, uid, name, lastReadMessageId, readAt);
    }
}
