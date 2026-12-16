package com.open.spring.mvc.assignments;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.open.spring.mvc.aiconnections.AiRequestGuard;
import com.open.spring.mvc.person.PersonJpaRepository;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Similarity scans of one assignment's submissions (see {@link SimilarityScanService}), for
 * teachers and admins. Times are ISO-8601 instants; flags come highest score first.
 */
@RestController
@RequestMapping("/api/assignments/{assignmentId}/similarity")
public class SimilarityScanApiRestController {

    /** POST /scan's answer. */
    public record StartedView(Long scanId, String status) {
    }

    /** Every refusal: the outcome as a code, a sentence, and the running scan's id for SCAN_RUNNING. */
    public record ErrorView(String code, String error, Long scanId) {
    }

    /** One side of a flagged pair. */
    public record SideView(Long submissionId, String name, Integer revision) {
    }

    public record FlagView(Long flagId, SideView a, SideView b, int score, Double prefilterSimilarity, String reason) {
    }

    public record ScanView(Long scanId, Long assignmentId, String status, String startedAt, String finishedAt,
            int submissionsCompared, int submissionsUnreadable, int pairsSentToAi, int pairsSkipped,
            String errorCode, List<FlagView> flags) {
    }

    public record PairSideView(Long submissionId, String name, Integer revision, String text) {
    }

    public record PairView(Long flagId, Long scanId, int score, String reason, PairSideView a, PairSideView b) {
    }

    private final SimilarityScanService service;
    private final PersonJpaRepository personRepo;
    private final AiRequestGuard guard;

    public SimilarityScanApiRestController(SimilarityScanService service, PersonJpaRepository personRepo,
            AiRequestGuard guard) {
        this.service = service;
        this.personRepo = personRepo;
        this.guard = guard;
    }

    /** Starts a scan; it runs in the background and asks the AI through the grading path. */
    @PostMapping("/scan")
    public ResponseEntity<?> start(@PathVariable long assignmentId, @AuthenticationPrincipal UserDetails userDetails,
            HttpServletRequest request) {
        // A scan spends AI requests (possibly the teacher's own keys), so only an OCS page may start one.
        guard.validate(request);
        return GradingResponse.signedIn(personRepo, userDetails, teacher -> {
            SimilarityScanService.ScanResult result = service.start(assignmentId, teacher);
            if (result.outcome() != SimilarityScanService.Outcome.SCAN_STARTED) {
                return refusal(result.outcome(), result.scan() == null ? null : result.scan().getId());
            }
            return noStore(HttpStatus.ACCEPTED)
                    .body(new StartedView(result.scan().getId(), result.scan().getStatus().name()));
        });
    }

    /** The latest scan: its status and counts, and its flags highest score first. */
    @GetMapping
    public ResponseEntity<?> latest(@PathVariable long assignmentId, @AuthenticationPrincipal UserDetails userDetails) {
        return GradingResponse.signedIn(personRepo, userDetails, teacher -> {
            SimilarityScanService.ScanResult result = service.latest(assignmentId, teacher);
            if (result.outcome() != SimilarityScanService.Outcome.SCAN_FOUND) {
                return refusal(result.outcome(), null);
            }
            return noStore(HttpStatus.OK).body(scanView(result.scan(), result.flags()));
        });
    }

    /** Both submissions' compared text, for the side by side view. */
    @GetMapping("/pairs/{flagId}")
    public ResponseEntity<?> pair(@PathVariable long assignmentId, @PathVariable long flagId,
            @AuthenticationPrincipal UserDetails userDetails) {
        return GradingResponse.signedIn(personRepo, userDetails, teacher -> {
            SimilarityScanService.PairResult result = service.pair(assignmentId, flagId, teacher);
            if (result.outcome() != SimilarityScanService.Outcome.PAIR_FOUND) {
                return refusal(result.outcome(), null);
            }
            SimilarityFlagEntity flag = result.flag();
            return noStore(HttpStatus.OK).body(new PairView(flag.getId(), flag.getScanId(), flag.getScore(),
                    flag.getReason(),
                    new PairSideView(flag.getSubmissionAId(), flag.getSubmitterAName(), flag.getRevisionA(), flag.getTextA()),
                    new PairSideView(flag.getSubmissionBId(), flag.getSubmitterBName(), flag.getRevisionB(), flag.getTextB())));
        });
    }

    /** HTTP status for each outcome; the only mapping. */
    static HttpStatus statusOf(SimilarityScanService.Outcome outcome) {
        return switch (outcome) {
            case SCAN_FOUND, PAIR_FOUND -> HttpStatus.OK;
            case SCAN_STARTED -> HttpStatus.ACCEPTED;
            case SCAN_RUNNING -> HttpStatus.CONFLICT;
            case NOT_PERMITTED -> HttpStatus.FORBIDDEN;
            case ASSIGNMENT_NOT_FOUND, NO_SCAN, FLAG_NOT_FOUND -> HttpStatus.NOT_FOUND;
        };
    }

    static String messageOf(SimilarityScanService.Outcome outcome) {
        return switch (outcome) {
            case SCAN_RUNNING -> "A similarity scan of this assignment is already running.";
            case NOT_PERMITTED -> "Only teachers and admins can run similarity scans.";
            case ASSIGNMENT_NOT_FOUND -> "Assignment not found.";
            case NO_SCAN -> "This assignment has not been scanned yet.";
            case FLAG_NOT_FOUND -> "That flagged pair was not found.";
            case SCAN_STARTED, SCAN_FOUND, PAIR_FOUND -> "";
        };
    }

    private static ResponseEntity<?> refusal(SimilarityScanService.Outcome outcome, Long scanId) {
        return noStore(statusOf(outcome)).body(new ErrorView(outcome.name(), messageOf(outcome), scanId));
    }

    private static ResponseEntity.BodyBuilder noStore(HttpStatus status) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore());
    }

    static ScanView scanView(SimilarityScanEntity scan, List<SimilarityFlagEntity> flags) {
        return new ScanView(scan.getId(), scan.getAssignmentId(), scan.getStatus().name(),
                instant(scan.getStartedAt()), instant(scan.getFinishedAt()),
                count(scan.getSubmissionsCompared()), count(scan.getSubmissionsUnreadable()),
                count(scan.getPairsSentToAi()), count(scan.getPairsSkipped()), scan.getErrorCode(),
                flags.stream().map(flag -> new FlagView(flag.getId(),
                        new SideView(flag.getSubmissionAId(), flag.getSubmitterAName(), flag.getRevisionA()),
                        new SideView(flag.getSubmissionBId(), flag.getSubmitterBName(), flag.getRevisionB()),
                        flag.getScore(), flag.getPrefilterSimilarity(), flag.getReason())).toList());
    }

    private static String instant(LocalDateTime time) {
        return time == null ? null : time.atZone(ZoneId.systemDefault()).toInstant().toString();
    }

    private static int count(Integer value) {
        return value == null ? 0 : value;
    }
}
