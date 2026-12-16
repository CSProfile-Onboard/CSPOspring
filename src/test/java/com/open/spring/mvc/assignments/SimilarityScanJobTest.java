package com.open.spring.mvc.assignments;

import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.assignment;
import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.student;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.open.spring.mvc.aiconnections.AiProviderFailure;
import com.open.spring.mvc.groups.Groups;
import com.open.spring.mvc.groups.Submitter;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/** One scan from start to finish, with repositories, the text reader and the AI mocked. */
class SimilarityScanJobTest {

    private static final String COPIED = "public int sum(int[] values) { int total = 0; for (int v : values) total += v; return total; }";
    private static final String ORIGINAL = "def greet(name): print('hello ' + name) greet('ada') # done";

    private final SimilarityScanJpaRepository scans = mock(SimilarityScanJpaRepository.class);
    private final SimilarityFlagJpaRepository flags = mock(SimilarityFlagJpaRepository.class);
    private final AssignmentSubmissionJPA submissions = mock(AssignmentSubmissionJPA.class);
    private final AssignmentAiGradingService reader = mock(AssignmentAiGradingService.class);
    private final PersonJpaRepository people = mock(PersonJpaRepository.class);
    private final Person teacher = student(3L, "teacher");
    private final SimilarityAiJudge judge = mock(SimilarityAiJudge.class);
    private final List<SimilarityFlagEntity> saved = new ArrayList<>();
    private final Assignment assignment = assignment(7L, "frq-1");
    private SimilarityScanEntity scan;
    private SimilarityScanJob job;

    @BeforeEach
    void setUp() {
        scan = new SimilarityScanEntity();
        scan.setId(30L);
        scan.setAssignmentId(7L);
        scan.setStartedById(3L);
        scan.setStatus(SimilarityScanEntity.Status.RUNNING);
        scan.setStartedAt(LocalDateTime.now());
        when(scans.findById(30L)).thenReturn(Optional.of(scan));
        when(scans.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(flags.save(any())).thenAnswer(invocation -> {
            saved.add(invocation.getArgument(0));
            return invocation.getArgument(0);
        });
        when(people.findById(3L)).thenReturn(Optional.of(teacher));
        job = new SimilarityScanJob(scans, flags, submissions, reader, people, judge, 0.3, 40);
    }

    private AssignmentSubmission submission(long id, Submitter submitter, int revision, String text) throws Exception {
        AssignmentSubmission submission = AssignmentCreatorFixtures.submission(id, assignment);
        submission.setSubmitter(submitter);
        submission.setRevision(revision);
        submission.setContent(Map.of("type", "text", "text", text));
        when(reader.readSubmissionText(submission)).thenReturn(text.isEmpty() ? Optional.empty() : Optional.of(text));
        return submission;
    }

    private static Groups group(long id, String name) {
        Groups group = new Groups();
        ReflectionTestUtils.setField(group, "id", id);
        group.setName(name);
        return group;
    }

    @Test
    void keepsEachSubmittersLatestRevision() throws Exception {
        Person hop = student(5L, "hop");
        AssignmentSubmission old = submission(100L, hop, 1, "old");
        AssignmentSubmission newer = submission(101L, hop, 3, "new");
        AssignmentSubmission sameRevisionLaterRow = submission(102L, hop, 3, "newest");
        AssignmentSubmission other = submission(103L, student(6L, "ada"), 1, "x");
        assertEquals(List.of(sameRevisionLaterRow, other),
                SimilarityScanJob.latestPerSubmitter(List.of(newer, old, sameRevisionLaterRow, other)));
    }

    @Test
    void aGroupIsOneSubmitterNamedByTheGroup() throws Exception {
        Groups team = group(40L, "Sprinters");
        AssignmentSubmission first = submission(100L, team, 1, COPIED);
        AssignmentSubmission second = submission(101L, team, 2, COPIED);
        AssignmentSubmission solo = submission(102L, student(6L, "ada"), 1, COPIED);
        when(submissions.findByAssignmentId(7L)).thenReturn(List.of(first, second, solo));
        when(judge.judge(eq(teacher), anyString(), anyString()))
                .thenReturn(Optional.of(new SimilarityAiJudge.Verdict(true, 91, "Identical.")));

        job.run(30L);

        assertEquals(SimilarityScanEntity.Status.DONE, scan.getStatus());
        assertEquals(2, scan.getSubmissionsCompared());
        assertEquals(1, saved.size());
        assertEquals(101L, saved.get(0).getSubmissionAId());
        assertEquals("Sprinters", saved.get(0).getSubmitterAName());
        assertEquals(2, saved.get(0).getRevisionA());
        assertEquals("ada", saved.get(0).getSubmitterBName());
        assertEquals(91, saved.get(0).getScore());
    }

    @Test
    void fewerThanTwoSubmissionsIsDoneWithoutAskingTheAi() throws Exception {
        AssignmentSubmission only = submission(100L, student(5L, "hop"), 1, COPIED);
        when(submissions.findByAssignmentId(7L)).thenReturn(List.of(only));
        job.run(30L);
        assertEquals(SimilarityScanEntity.Status.DONE, scan.getStatus());
        assertEquals(0, scan.getPairsSentToAi());
        assertTrue(saved.isEmpty());
        verify(judge, never()).judge(any(), any(), any());
    }

    @Test
    void onlyPairsPastThePrefilterAreSentAndOnlySimilarOnesFlagged() throws Exception {
        List<AssignmentSubmission> all = List.of(
                submission(100L, student(5L, "hop"), 1, COPIED),
                submission(101L, student(6L, "ada"), 1, COPIED),
                submission(102L, student(8L, "lin"), 1, ORIGINAL),
                submission(103L, student(9L, "sam"), 1, ""));
        when(submissions.findByAssignmentId(7L)).thenReturn(all);
        when(judge.judge(eq(teacher), anyString(), anyString()))
                .thenReturn(Optional.of(new SimilarityAiJudge.Verdict(false, 20, "Starter code only.")));

        job.run(30L);

        assertEquals(SimilarityScanEntity.Status.DONE, scan.getStatus());
        assertEquals(3, scan.getSubmissionsCompared());
        assertEquals(1, scan.getSubmissionsUnreadable());
        assertEquals(1, scan.getPairsSentToAi());
        assertTrue(saved.isEmpty());
    }

    @Test
    void aMalformedReplySkipsThatPairAndTheScanGoesOn() throws Exception {
        List<AssignmentSubmission> all = List.of(
                submission(100L, student(5L, "hop"), 1, COPIED),
                submission(101L, student(6L, "ada"), 1, COPIED),
                submission(102L, student(8L, "lin"), 1, COPIED));
        when(submissions.findByAssignmentId(7L)).thenReturn(all);
        when(judge.judge(eq(teacher), anyString(), anyString()))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(new SimilarityAiJudge.Verdict(true, 80, "Same.")))
                .thenReturn(Optional.empty());

        job.run(30L);

        assertEquals(SimilarityScanEntity.Status.DONE, scan.getStatus());
        assertEquals(3, scan.getPairsSentToAi());
        assertEquals(2, scan.getPairsSkipped());
        assertEquals(1, saved.size());
        assertNull(scan.getErrorCode());
    }

    @Test
    void noAnsweringAiRouteStopsTheScanAtTheFirstPair() throws Exception {
        // The router has already tried the house model and every key, so later pairs would fail too.
        List<AssignmentSubmission> all = List.of(
                submission(100L, student(5L, "hop"), 1, COPIED),
                submission(101L, student(6L, "ada"), 1, COPIED),
                submission(102L, student(8L, "lin"), 1, COPIED));
        when(submissions.findByAssignmentId(7L)).thenReturn(all);
        when(judge.judge(any(), any(), any())).thenThrow(new AiProviderFailure(true, "No configured AI credential"));
        job.run(30L);
        assertEquals(SimilarityScanEntity.Status.FAILED, scan.getStatus());
        assertEquals("AI_UNAVAILABLE", scan.getErrorCode());
        assertEquals(3, scan.getPairsSentToAi());
        assertEquals(1, scan.getPairsSkipped());
        verify(judge, times(1)).judge(any(), any(), any());
    }

    @Test
    void aDeletedTeacherStillScansWithTheSchoolsRoutes() throws Exception {
        when(people.findById(3L)).thenReturn(Optional.empty());
        List<AssignmentSubmission> all = List.of(
                submission(100L, student(5L, "hop"), 1, COPIED),
                submission(101L, student(6L, "ada"), 1, COPIED));
        when(submissions.findByAssignmentId(7L)).thenReturn(all);
        when(judge.judge(isNull(), anyString(), anyString()))
                .thenReturn(Optional.of(new SimilarityAiJudge.Verdict(true, 75, "Same.")));
        job.run(30L);
        assertEquals(SimilarityScanEntity.Status.DONE, scan.getStatus());
        assertEquals(1, saved.size());
    }

    @Test
    void anUnreadableSubmissionIsCountedNotThrown() throws Exception {
        AssignmentSubmission broken = submission(100L, student(5L, "hop"), 1, COPIED);
        when(reader.readSubmissionText(broken)).thenThrow(new java.io.IOException("github down"));
        AssignmentSubmission readable = submission(101L, student(6L, "ada"), 1, COPIED);
        when(submissions.findByAssignmentId(7L)).thenReturn(List.of(broken, readable));
        job.run(30L);
        assertEquals(SimilarityScanEntity.Status.DONE, scan.getStatus());
        assertEquals(1, scan.getSubmissionsCompared());
        assertEquals(1, scan.getSubmissionsUnreadable());
    }
}
