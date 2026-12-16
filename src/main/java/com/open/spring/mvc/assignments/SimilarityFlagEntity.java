package com.open.spring.mvc.assignments;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * One row of the similarity_flag table: a pair of submissions the AI judged similar in a
 * scan. It keeps the names, revisions and compared text as they were at scan time, so the side by
 * side view shows what was judged even after a student hands in a new revision.
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "similarity_flag", indexes = @Index(name = "idx_similarity_flag_scan", columnList = "scan_id"))
public class SimilarityFlagEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long scanId;

    @Column(name = "submission_a_id", nullable = false)
    private Long submissionAId;

    @Column(name = "submission_b_id", nullable = false)
    private Long submissionBId;

    @Column(name = "submitter_a_name")
    private String submitterAName;

    @Column(name = "submitter_b_name")
    private String submitterBName;

    @Column(name = "revision_a")
    private Integer revisionA;

    @Column(name = "revision_b")
    private Integer revisionB;

    // 0-100, from the AI.
    @Column(nullable = false)
    private Integer score;

    // The prefilter's token 5-gram Jaccard similarity, 0-1.
    private Double prefilterSimilarity;

    @Column(columnDefinition = "text")
    private String reason;

    // Normalized text that was compared (comments and whitespace removed, lowercase).
    @Column(name = "text_a", columnDefinition = "text")
    private String textA;

    @Column(name = "text_b", columnDefinition = "text")
    private String textB;
}
