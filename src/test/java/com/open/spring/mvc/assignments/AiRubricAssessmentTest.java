package com.open.spring.mvc.assignments;

import static org.junit.jupiter.api.Assertions.*;
import static com.open.spring.mvc.assignments.SixBandGradingFixtures.*;
import java.util.List;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AiRubricAssessmentTest {
    private final ObjectMapper json = new ObjectMapper();
    private final List<AssignmentRubricService.HackWeight> hacks = List.of(
        new AssignmentRubricService.HackWeight("Hack #1", 60, "First"),
        new AssignmentRubricService.HackWeight("Hack #2", 40, "Second"));

    @ParameterizedTest
    @CsvSource({".9,1", ".88,.95", ".85,.9", ".77,.7", ".66,.5", ".55,0"})
    void acceptsEveryBandAtItsUnroundedEligibilityThreshold(double band, double attempted) throws Exception {
        var result = AiRubricAssessment.parse(json.readTree(response(band,
            List.of(component("Assignment", attempted, attempted * .8)))), List.of());
        assertEquals(band, result.band());
        assertEquals(attempted * 100, result.attemptedPercent(), 1e-9);
    }
    @ParameterizedTest
    @CsvSource({".9,.999999", ".88,.949999", ".85,.899999", ".77,.699999", ".66,.499999"})
    void rejectsBelowThresholdEvenWhenDisplayWouldRoundUp(double band, double attempted) throws Exception {
        var body = json.readTree(response(band, List.of(component("Assignment", attempted, attempted * .8))));
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(body, List.of()));
    }
    @ParameterizedTest
    @CsvSource({".88,.950001", ".85,.900001", ".77,.700001", ".66,.500001"})
    void acceptsJustAboveEachThreshold(double band, double attempted) throws Exception {
        var body = json.readTree(response(band, List.of(component("Assignment", attempted, attempted * .8))));
        assertEquals(band, AiRubricAssessment.parse(body, List.of()).band());
    }
    @Test void invalidAssignmentWeightsAreNotRedistributed() throws Exception {
        var body = json.readTree(twoHacks());
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(body,
            List.of(new AssignmentRubricService.HackWeight("Hack #1",0,"Missing weight"))));
    }
    @Test void highAttemptWithLowCorrectnessMayReceiveLowerBand() throws Exception {
        var result = AiRubricAssessment.parse(json.readTree(response(.55,
            List.of(component("Assignment", 1, 0)))), List.of());
        assertEquals(100, result.attemptedPercent());
        assertEquals(0, result.earnedPercent());
        assertEquals(.55, result.band());
    }
    @Test void whollyIncorrectWorkCannotReceiveAnUpperBand() throws Exception {
        var body = json.readTree(response(.9, List.of(component("Assignment",1,0))));
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(body,List.of()));
    }
    @Test void weightsComeFromAssignmentAndAttemptIsDistinctFromCorrectness() throws Exception {
        var result = AiRubricAssessment.parse(json.readTree(response(.85,
            List.of(component("Hack #2", .9, .5), component("Hack #1", 1, 1)))), hacks);
        assertEquals(96, result.attemptedPercent());
        assertEquals(80, result.earnedPercent());
        assertTrue(result.summary().contains("AI-assessed evidence"));
        assertTrue(result.summary().contains("Next Learning Step:"));
    }
    @Test void rejectsMissingDuplicateForeignOrInconsistentComponents() throws Exception {
        for (var components : List.of(List.of(component("Hack #1", 1, 1)),
                List.of(component("Hack #1", 1, 1), component("Hack #1", 1, 1)),
                List.of(component("Hack #1", 1, 1), component("Foreign", 1, 1)),
                List.of(component("Hack #1", .5, 1), component("Hack #2", 1, 1)),
                List.of(component("Hack #1", 1.1, 1), component("Hack #2", 1, 1)))) {
            var body = json.readTree(response(.55, components));
            assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(body, hacks));
        }
    }
    @Test void rejectsOldContractsUnsupportedBandsAndMissingExplanations() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(json.readTree("{\"score\":0.9}"), List.of()));
        for (String field : List.of("understanding", "execution", "engagement", "rationale", "nextStep")) {
            var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(completeAssignment());
            body.remove(field);
            assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(body, List.of()));
        }
        var body = json.readTree(response(.75, List.of(component("Assignment",1,1))));
        assertThrows(IllegalArgumentException.class, () -> AiRubricAssessment.parse(body,List.of()));
    }
}
