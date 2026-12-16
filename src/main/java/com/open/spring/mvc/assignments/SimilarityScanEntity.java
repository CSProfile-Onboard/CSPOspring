package com.open.spring.mvc.assignments;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * One row of the similarity_scan table: a teacher's request to compare every submission to an
 * assignment, and what the scan counted. Flagged pairs are SimilarityFlagEntity rows. Written only
 * by SimilarityScanService; the table comes from SimilarityScanTableInitializer (ddl-auto is none).
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "similarity_scan",
        indexes = @Index(name = "idx_similarity_scan_assignment", columnList = "assignment_id, status"))
public class SimilarityScanEntity {

    public enum Status { RUNNING, DONE, FAILED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long assignmentId;

    @Column(nullable = false)
    private Long startedById;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Status status;

    @Column(nullable = false)
    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    // Submissions whose text could be read and compared.
    private Integer submissionsCompared = 0;

    // Latest submissions with no readable text (an unreadable Gist, an unsupported file).
    private Integer submissionsUnreadable = 0;

    // Pairs past the prefilter that were sent to the AI.
    private Integer pairsSentToAi = 0;

    // Pairs whose reply could not be read or whose request failed; they have no verdict.
    private Integer pairsSkipped = 0;

    // Why a FAILED scan stopped: AI_UNAVAILABLE, INTERRUPTED or SCAN_ERROR.
    @Column(length = 40)
    private String errorCode;
}
