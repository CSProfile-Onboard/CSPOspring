package com.open.spring.mvc.helpdesk;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A student's helper profile on the Help Desk: one row of help_desk_helper, keyed by uid.
 *
 * {@code expertise} (lessons, assignments or skills the student is confident with) and {@code courses} are kept
 * one per line (HelpDeskRules.joinLines). Only an available profile is listed for others. {@code helpedCount}
 * counts requests resolved with this student as the helper.
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "help_desk_helper")
public class HelperProfileEntity {

    @Id
    private String uid;

    @Version
    private Long version;

    @Column(nullable = false)
    private String name;

    @Column(columnDefinition = "text")
    private String bio;

    @Column(columnDefinition = "text")
    private String expertise;

    private String courses;

    @Column(nullable = false)
    private boolean available;

    @Column(nullable = false)
    private int helpedCount;

    @Column(nullable = false)
    private Long updatedAt;
}
