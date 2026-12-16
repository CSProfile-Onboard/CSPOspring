package com.open.spring.mvc.helpdesk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.open.spring.mvc.helpdesk.HelpDeskRules.CleanProfile;
import com.open.spring.mvc.helpdesk.HelpDeskRules.CleanRequest;
import com.open.spring.mvc.helpdesk.HelpDeskRules.ProfileInput;
import com.open.spring.mvc.helpdesk.HelpDeskRules.RequestInput;
import com.open.spring.mvc.helpdesk.HelpDeskRules.Status;
import com.open.spring.mvc.helpdesk.HelpDeskRules.Urgency;

class HelpDeskRulesTest {

    private static RequestInput input(String url, String part, String description, String urgency) {
        return new RequestInput(url, "Variables and Data Types", "CSA", part, description, urgency);
    }

    private static String reasonOf(Runnable action) {
        ResponseStatusException error = assertThrows(ResponseStatusException.class, action::run);
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        return error.getReason();
    }

    @Test
    void aGoodRequestIsTrimmedAndKeepsOnlyTheLessonPath() {
        CleanRequest clean = HelpDeskRules.checkRequest(input(
                "https://pages.example.org/csa/unit-1/variables/?context=topics#popcorn",
                "  Popcorn Hack 2 ", "My loop never stops\r\nand I don't see why", "high"));

        assertEquals("/csa/unit-1/variables/", clean.lessonPath());
        assertEquals("Popcorn Hack 2", clean.part());
        assertEquals("csa", clean.course());
        assertEquals("My loop never stops\nand I don't see why", clean.description());
        assertEquals(Urgency.HIGH, clean.urgency());
    }

    @Test
    void urgencyIsNormalWhenLeftOutAndRefusedWhenUnknown() {
        assertEquals(Urgency.NORMAL, HelpDeskRules.checkRequest(input("/a/", "Homework", "Ten letters at least", null)).urgency());
        assertTrue(reasonOf(() -> HelpDeskRules.checkRequest(input("/a/", "Homework", "Ten letters at least", "asap")))
                .contains("low, normal or high"));
    }

    @Test
    void eachMissingOrOversizedFieldIsNamed() {
        assertTrue(reasonOf(() -> HelpDeskRules.checkRequest(null)).contains("lesson"));
        assertTrue(reasonOf(() -> HelpDeskRules.checkRequest(input("", "Homework", "Ten letters at least", null)))
                .contains("lesson page"));
        assertTrue(reasonOf(() -> HelpDeskRules.checkRequest(input("/a/", " ", "Ten letters at least", null)))
                .contains("part"));
        assertTrue(reasonOf(() -> HelpDeskRules.checkRequest(input("/a/", "Homework", "too short", null)))
                .contains("at least 10"));
        assertTrue(reasonOf(() -> HelpDeskRules.checkRequest(input("/a/", "Homework", "x".repeat(1001), null)))
                .contains("at most 1000"));
        assertTrue(reasonOf(() -> HelpDeskRules.checkRequest(input("/a/", "p".repeat(121), "Ten letters at least", null)))
                .contains("at most 120"));
    }

    @Test
    void aLessonAddressMustBeAPathOnThisSite() {
        for (String bad : List.of("javascript:alert(1)", "relative/path", "/has space/", "mailto:someone")) {
            assertTrue(reasonOf(() -> HelpDeskRules.lessonPath(bad)).contains("not a page on this site"), bad);
        }
        assertEquals("/csp/big-idea-3/", HelpDeskRules.lessonPath("/csp/big-idea-3/"));
        // Only the path is kept, so a link to another host is stored as a path on this one.
        assertEquals("/x", HelpDeskRules.lessonPath("//elsewhere.example/x"));
    }

    @Test
    void statusFilterDefaultsToOpenAndReadsAll() {
        assertEquals(Status.OPEN, HelpDeskRules.statusFilter(null));
        assertEquals(Status.MATCHED, HelpDeskRules.statusFilter("Matched"));
        assertNull(HelpDeskRules.statusFilter("all"));
        assertThrows(ResponseStatusException.class, () -> HelpDeskRules.statusFilter("closed"));
    }

    @Test
    void aProfileKeepsWhatIsLeftOutAndDropsBlankOrRepeatedStrengths() {
        CleanProfile saved = new CleanProfile("I like arrays", List.of("2D arrays"), List.of("csa"), true);

        CleanProfile clean = HelpDeskRules.checkProfile(
                new ProfileInput(null, List.of(" FRQ 1 ", "frq 1", "", "Recursion"), List.of("CSP", "csp", " "), null), saved);

        assertEquals("I like arrays", clean.bio());
        assertEquals(List.of("FRQ 1", "Recursion"), clean.expertise());
        assertEquals(List.of("csp"), clean.courses());
        assertTrue(clean.available());
        assertFalse(HelpDeskRules.checkProfile(new ProfileInput(null, null, null, false), saved).available());
    }

    @Test
    void aProfileHasLimits() {
        CleanProfile empty = new CleanProfile("", List.of(), List.of(), false);
        assertThrows(ResponseStatusException.class,
                () -> HelpDeskRules.checkProfile(new ProfileInput("b".repeat(301), null, null, null), empty));
        assertThrows(ResponseStatusException.class, () -> HelpDeskRules.checkProfile(
                new ProfileInput(null, java.util.stream.IntStream.range(0, 13).mapToObj(i -> "Lesson " + i).toList(), null, null), empty));
    }

    @Test
    void theIntroMessageEscapesWhatStudentsWrote() {
        String intro = HelpDeskRules.introMessage("<script>x</script>", "Hack \"1\"", "a < b & c\nnext line");

        assertFalse(intro.contains("<script>"));
        assertTrue(intro.contains("&lt;script&gt;x&lt;/script&gt;"));
        assertTrue(intro.contains("Hack &quot;1&quot;"));
        assertTrue(intro.contains("a &lt; b &amp; c<br>next line"));
    }

    @Test
    void theIntroQuotesOnlyTheStartOfALongProblem() {
        String intro = HelpDeskRules.introMessage("Lesson", "Part", "y".repeat(400));
        assertTrue(intro.contains("y".repeat(HelpDeskRules.INTRO_EXCERPT) + "…"));
        assertFalse(intro.contains("y".repeat(HelpDeskRules.INTRO_EXCERPT + 1)));
    }

    @Test
    void storedListsRoundTripOnePerLine() {
        assertEquals("a\nb", HelpDeskRules.joinLines(List.of("a", "b")));
        assertEquals(List.of("a", "b"), HelpDeskRules.splitLines("a\n\n b \n"));
        assertEquals(List.of(), HelpDeskRules.splitLines(null));
    }
}
