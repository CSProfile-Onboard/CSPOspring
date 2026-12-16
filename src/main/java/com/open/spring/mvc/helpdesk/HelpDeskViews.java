package com.open.spring.mvc.helpdesk;

import java.util.List;
import java.util.Locale;

/**
 * What /api/help-desk answers with. Records only: the page never sees an entity, and only the two people in a
 * match see which direct message it opened.
 */
public final class HelpDeskViews {

    private HelpDeskViews() {
    }

    /** Someone on a request: the requester or the helper. */
    public record PersonRef(String uid, String name) {
    }

    /**
     * One request as {@code viewer} may see it. {@code mine} and {@code helping} say how the viewer is involved;
     * {@code conversationId} is null for everyone else.
     */
    public record RequestView(String id, PersonRef requester, String lessonUrl, String lessonTitle, String course,
            String part, String description, String urgency, String status, PersonRef helper, Long conversationId,
            long createdAt, Long matchedAt, Long resolvedAt, boolean mine, boolean helping) {

        static RequestView of(HelpRequestEntity request, String viewerUid) {
            boolean mine = request.getRequesterUid().equals(viewerUid);
            boolean helping = viewerUid != null && viewerUid.equals(request.getHelperUid());
            PersonRef helper = request.getHelperUid() == null ? null
                    : new PersonRef(request.getHelperUid(), request.getHelperName());
            return new RequestView(request.getId(),
                    new PersonRef(request.getRequesterUid(), request.getRequesterName()),
                    request.getLessonUrl(), request.getLessonTitle(), request.getCourse(), request.getPart(),
                    request.getDescription(), request.getUrgency().toLowerCase(Locale.ROOT), request.getStatus().toLowerCase(Locale.ROOT),
                    helper, mine || helping ? request.getConversationId() : null,
                    request.getCreatedAt(), request.getMatchedAt(), request.getResolvedAt(), mine, helping);
        }
    }

    /** The viewer's own requests and the ones they are helping with, newest first. */
    public record MineView(List<RequestView> requested, List<RequestView> helping) {
    }

    /** A helper profile; {@code saved} is false for someone who has never saved one. */
    public record HelperView(String uid, String name, String bio, List<String> expertise, List<String> courses,
            boolean available, int helpedCount, boolean saved) {

        static HelperView of(HelperProfileEntity profile) {
            return new HelperView(profile.getUid(), profile.getName(), profile.getBio() == null ? "" : profile.getBio(),
                    HelpDeskRules.splitLines(profile.getExpertise()), HelpDeskRules.splitLines(profile.getCourses()),
                    profile.isAvailable(), profile.getHelpedCount(), true);
        }

        static HelperView empty(String uid, String name) {
            return new HelperView(uid, name, "", List.of(), List.of(), false, 0, false);
        }
    }

    /**
     * The frame on /topic/help-desk after a request changes, so open boards and "My requests" refresh. It names
     * no one and quotes nothing: any socket may follow the topic, so the page reads the details over REST.
     */
    public record ChangeEvent(String type, String id, String status, String course, String lessonUrl) {
        static final String TYPE = "help-request";

        static ChangeEvent of(HelpRequestEntity request) {
            return new ChangeEvent(TYPE, request.getId(), request.getStatus().toLowerCase(Locale.ROOT), request.getCourse(),
                    request.getLessonUrl());
        }

        static ChangeEvent removed(HelpRequestEntity request) {
            return new ChangeEvent(TYPE, request.getId(), "removed", request.getCourse(), request.getLessonUrl());
        }
    }
}
