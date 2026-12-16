package com.open.spring.mvc.assignments;

import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.student;
import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.teacher;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.cors.CorsConfiguration;

import com.open.spring.mvc.aiconnections.AiConnectionException;
import com.open.spring.mvc.aiconnections.AiRequestGuard;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/** Status codes and JSON shapes the Pages Submissions page reads. */
class SimilarityScanApiRestControllerTest {

    private final SimilarityScanService service = mock(SimilarityScanService.class);
    private final PersonJpaRepository personRepo = mock(PersonJpaRepository.class);
    private final CorsConfiguration cors = new CorsConfiguration();
    private final SimilarityScanApiRestController controller =
            new SimilarityScanApiRestController(service, personRepo, new AiRequestGuard(request -> cors));
    private final Person niko = teacher(3L, "niko");
    private final Person hop = student(5L, "hop");
    private MockHttpServletRequest page;

    @BeforeEach
    void setUp() {
        cors.addAllowedOrigin("https://pages.opencodingsociety.com");
        page = new MockHttpServletRequest();
        page.addHeader("Origin", "https://pages.opencodingsociety.com");
        page.addHeader("X-Origin", "client");
        when(personRepo.findByUid("niko")).thenReturn(niko);
        when(personRepo.findByUid("hop")).thenReturn(hop);
    }

    private static UserDetails login(Person person) {
        return User.withUsername(person.getUid()).password("unused").authorities("ROLE_USER").build();
    }

    private static SimilarityScanEntity scan(SimilarityScanEntity.Status status) {
        SimilarityScanEntity scan = new SimilarityScanEntity();
        scan.setId(30L);
        scan.setAssignmentId(7L);
        scan.setStatus(status);
        scan.setStartedAt(LocalDateTime.of(2026, 12, 10, 9, 0));
        return scan;
    }

    @Test
    void startAnswers202WithTheScanId() {
        when(service.start(7L, niko)).thenReturn(new SimilarityScanService.ScanResult(
                SimilarityScanService.Outcome.SCAN_STARTED, scan(SimilarityScanEntity.Status.RUNNING), List.of()));
        var response = controller.start(7L, login(niko), page);
        assertEquals(202, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertEquals(new SimilarityScanApiRestController.StartedView(30L, "RUNNING"), response.getBody());
    }

    @Test
    void refusalsCarryTheirCode() {
        when(service.start(7L, niko)).thenReturn(new SimilarityScanService.ScanResult(
                SimilarityScanService.Outcome.SCAN_RUNNING, scan(SimilarityScanEntity.Status.RUNNING), List.of()));
        var running = controller.start(7L, login(niko), page);
        assertEquals(409, running.getStatusCode().value());
        var body = assertInstanceOf(SimilarityScanApiRestController.ErrorView.class, running.getBody());
        assertEquals("SCAN_RUNNING", body.code());
        assertEquals(30L, body.scanId());

        when(service.latest(7L, hop)).thenReturn(SimilarityScanService.ScanResult.refused(
                SimilarityScanService.Outcome.NOT_PERMITTED));
        assertEquals(403, controller.latest(7L, login(hop)).getStatusCode().value());
    }

    @Test
    void startNeedsAnOcsPageAndALogin() {
        MockHttpServletRequest foreign = new MockHttpServletRequest();
        foreign.addHeader("Origin", "https://evil.test");
        foreign.addHeader("X-Origin", "client");
        assertEquals(403, assertThrows(AiConnectionException.class,
                () -> controller.start(7L, login(niko), foreign)).getStatus());
        assertEquals(401, controller.start(7L, null, page).getStatusCode().value());
        verifyNoInteractions(service);
    }

    @Test
    void latestListsCountsAndFlagsWithInstants() {
        SimilarityScanEntity done = scan(SimilarityScanEntity.Status.DONE);
        done.setFinishedAt(LocalDateTime.of(2026, 12, 10, 9, 5));
        done.setSubmissionsCompared(12);
        done.setPairsSentToAi(4);
        SimilarityFlagEntity flag = new SimilarityFlagEntity();
        flag.setId(1L);
        flag.setSubmissionAId(100L);
        flag.setSubmitterAName("hop");
        flag.setRevisionA(2);
        flag.setSubmissionBId(101L);
        flag.setSubmitterBName("Sprinters");
        flag.setRevisionB(1);
        flag.setScore(88);
        flag.setReason("Same loop and the same typo.");
        flag.setTextA("secret a");
        when(service.latest(7L, niko)).thenReturn(new SimilarityScanService.ScanResult(
                SimilarityScanService.Outcome.SCAN_FOUND, done, List.of(flag)));

        var view = (SimilarityScanApiRestController.ScanView) controller.latest(7L, login(niko)).getBody();
        assertEquals("DONE", view.status());
        assertEquals(12, view.submissionsCompared());
        assertEquals(4, view.pairsSentToAi());
        assertEquals(0, view.pairsSkipped());
        assertFalse(view.startedAt().isEmpty());
        assertEquals(true, view.startedAt().endsWith("Z"));
        assertEquals(new SimilarityScanApiRestController.SideView(101L, "Sprinters", 1), view.flags().get(0).b());
        assertEquals(88, view.flags().get(0).score());
    }

    @Test
    void pairReturnsBothTexts() {
        SimilarityFlagEntity flag = new SimilarityFlagEntity();
        flag.setId(1L);
        flag.setScanId(30L);
        flag.setScore(75);
        flag.setTextA("for i in range(3): print(i)");
        flag.setTextB("for j in range(3): print(j)");
        when(service.pair(7L, 1L, niko)).thenReturn(new SimilarityScanService.PairResult(
                SimilarityScanService.Outcome.PAIR_FOUND, flag));
        var view = (SimilarityScanApiRestController.PairView) controller.pair(7L, 1L, login(niko)).getBody();
        assertEquals("for i in range(3): print(i)", view.a().text());
        assertEquals("for j in range(3): print(j)", view.b().text());

        when(service.pair(any(Long.class), anyLong(), any())).thenReturn(
                new SimilarityScanService.PairResult(SimilarityScanService.Outcome.FLAG_NOT_FOUND, null));
        assertEquals(404, controller.pair(7L, 2L, login(niko)).getStatusCode().value());
    }

    @Test
    void everyOutcomeHasAStatusAndRefusalsHaveText() {
        for (SimilarityScanService.Outcome outcome : SimilarityScanService.Outcome.values()) {
            SimilarityScanApiRestController.statusOf(outcome);
            if (SimilarityScanApiRestController.statusOf(outcome).value() >= 400) {
                assertFalse(SimilarityScanApiRestController.messageOf(outcome).isBlank(), outcome.name());
            }
        }
    }
}
