package com.open.spring.mvc.assignments;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

import org.springframework.stereotype.Service;

import com.open.spring.mvc.person.Person;

/**
 * Teacher-triggered similarity scans of one assignment: starting one, and reading the latest scan
 * and a flagged pair. Teachers and admins only; student teachers and graders are refused, since a
 * scan reads every student's work. The scan itself is SimilarityScanJob's.
 */
@Service
public class SimilarityScanService {

    public enum Outcome {
        SCAN_STARTED, SCAN_FOUND, PAIR_FOUND,
        SCAN_RUNNING,
        NOT_PERMITTED, ASSIGNMENT_NOT_FOUND, NO_SCAN, FLAG_NOT_FOUND
    }

    /** A scan and its flags, or a refusal. */
    public record ScanResult(Outcome outcome, SimilarityScanEntity scan, List<SimilarityFlagEntity> flags) {
        static ScanResult refused(Outcome outcome) {
            return new ScanResult(outcome, null, List.of());
        }
    }

    /** A flagged pair, or a refusal. */
    public record PairResult(Outcome outcome, SimilarityFlagEntity flag) {
    }

    private final SimilarityScanJpaRepository scans;
    private final SimilarityFlagJpaRepository flags;
    private final AssignmentJpaRepository assignments;
    private final AssignmentAuthorizationService authorization;
    private final SimilarityScanRunner runner;

    public SimilarityScanService(SimilarityScanJpaRepository scans, SimilarityFlagJpaRepository flags,
            AssignmentJpaRepository assignments, AssignmentAuthorizationService authorization,
            SimilarityScanRunner runner) {
        this.scans = scans;
        this.flags = flags;
        this.assignments = assignments;
        this.authorization = authorization;
        this.runner = runner;
    }

    public ScanResult start(long assignmentId, Person teacher) {
        Outcome refused = refusal(assignmentId, teacher);
        if (refused != null) {
            return ScanResult.refused(refused);
        }
        if (!runner.claim(assignmentId)) {
            return running(assignmentId);
        }
        SimilarityScanEntity scan;
        try {
            // A RUNNING row without a claim belongs to another server sharing the database.
            if (scans.findFirstByAssignmentIdAndStatusOrderByIdDesc(assignmentId,
                    SimilarityScanEntity.Status.RUNNING).isPresent()) {
                runner.release(assignmentId);
                return running(assignmentId);
            }
            scan = new SimilarityScanEntity();
            scan.setAssignmentId(assignmentId);
            scan.setStartedById(teacher.getId());
            scan.setStatus(SimilarityScanEntity.Status.RUNNING);
            scan.setStartedAt(LocalDateTime.now());
            scan = scans.save(scan);
        } catch (RuntimeException e) {
            runner.release(assignmentId);
            throw e;
        }
        try {
            runner.submit(assignmentId, scan.getId());
        } catch (RejectedExecutionException e) {
            scan.setStatus(SimilarityScanEntity.Status.FAILED);
            scan.setErrorCode("SCAN_ERROR");
            scan.setFinishedAt(LocalDateTime.now());
            scans.save(scan);
        }
        return new ScanResult(Outcome.SCAN_STARTED, scan, List.of());
    }

    /** The assignment's latest scan with its flags, highest score first. */
    public ScanResult latest(long assignmentId, Person teacher) {
        Outcome refused = refusal(assignmentId, teacher);
        if (refused != null) {
            return ScanResult.refused(refused);
        }
        return scans.findFirstByAssignmentIdOrderByIdDesc(assignmentId)
                .map(scan -> new ScanResult(Outcome.SCAN_FOUND, scan, flags.findByScanIdOrderByScoreDescIdAsc(scan.getId())))
                .orElse(ScanResult.refused(Outcome.NO_SCAN));
    }

    /** A flag of one of this assignment's scans, with both compared texts. */
    public PairResult pair(long assignmentId, long flagId, Person teacher) {
        Outcome refused = refusal(assignmentId, teacher);
        if (refused != null) {
            return new PairResult(refused, null);
        }
        return flags.findById(flagId)
                .filter(flag -> scans.findById(flag.getScanId())
                        .map(scan -> scan.getAssignmentId() == assignmentId).orElse(false))
                .map(flag -> new PairResult(Outcome.PAIR_FOUND, flag))
                .orElse(new PairResult(Outcome.FLAG_NOT_FOUND, null));
    }

    private Outcome refusal(long assignmentId, Person user) {
        if (!authorization.isTeacherOrAdmin(user)) {
            return Outcome.NOT_PERMITTED;
        }
        return assignments.existsById(assignmentId) ? null : Outcome.ASSIGNMENT_NOT_FOUND;
    }

    private ScanResult running(long assignmentId) {
        SimilarityScanEntity scan = scans.findFirstByAssignmentIdAndStatusOrderByIdDesc(assignmentId,
                SimilarityScanEntity.Status.RUNNING).orElse(null);
        return new ScanResult(Outcome.SCAN_RUNNING, scan, List.of());
    }
}
