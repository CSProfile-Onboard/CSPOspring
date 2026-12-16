package com.open.spring.mvc.sprintretro;

import java.time.LocalDate;
import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.open.spring.mvc.person.Person;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A sprint a teacher opened for reflection. Students reflect on it with the Ground 0 evaluation
 * items in SprintRetroTemplate; sprints are ordered by start date so a student's reflections read
 * as a year of growth. A sprint with a course is for that class only (one of courses.class-groups,
 * such as CSA); a sprint without one is for every class.
 */
@Data
@NoArgsConstructor
@Entity(name = "SprintRetro")
@Table(name = "sprint_retro")
public class SprintRetroEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false)
    private LocalDate startDate;

    /** The class this sprint is for, such as CSA; null for every class. */
    @Column(length = 20)
    private String course;

    private LocalDate endDate;

    /** The teacher or admin who created the sprint. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by")
    @JsonIgnore
    private Person createdBy;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    /**
     * True once a teacher deleted the sprint. The row stays so the school calendar sync does not
     * add the sprint back; null, as on rows older than the column, means not deleted.
     */
    private Boolean deleted;
}
