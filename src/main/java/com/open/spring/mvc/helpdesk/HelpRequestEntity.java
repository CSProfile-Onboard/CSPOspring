package com.open.spring.mvc.helpdesk;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * One help request on the Help Desk: one row of help_desk_request.
 *
 * Like lesson_feedback, it has a random UUID id, the requester's uid and name taken from the login, where it
 * was asked from (the lesson page's path and the part of it), and server times in epoch milliseconds. The names
 * are copied in so a list never loads Person rows. Changed only through HelpDeskService; the table is created by
 * HelpDeskTableInitializer (ddl-auto is none).
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "help_desk_request")
public class HelpRequestEntity {

    @Id
    private String id;

    // Two volunteers pressing Help at once must not both be matched.
    @Version
    private Long version;

    @Column(nullable = false)
    private String requesterUid;

    @Column(nullable = false)
    private String requesterName;

    @Column(nullable = false, length = 512)
    private String lessonUrl;

    @Column(nullable = false)
    private String lessonTitle;

    private String course;

    @Column(nullable = false)
    private String part;

    @Column(nullable = false, columnDefinition = "text")
    private String description;

    /** A HelpDeskRules.Urgency name. */
    @Column(nullable = false)
    private String urgency;

    /** A HelpDeskRules.Status name. */
    @Column(nullable = false)
    private String status;

    private String helperUid;

    private String helperName;

    /** The direct message the match opened between the two, once it exists. */
    private Long conversationId;

    @Column(nullable = false)
    private Long createdAt;

    @Column(nullable = false)
    private Long updatedAt;

    private Long matchedAt;

    private Long resolvedAt;

    public HelpDeskRules.Status statusValue() {
        return HelpDeskRules.Status.valueOf(status);
    }

    public HelpDeskRules.Urgency urgencyValue() {
        return HelpDeskRules.Urgency.valueOf(urgency);
    }
}
