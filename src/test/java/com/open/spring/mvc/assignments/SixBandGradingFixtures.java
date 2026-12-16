package com.open.spring.mvc.assignments;

import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Explicit example AI judgments for grading integration fixtures; no real providers. */
final class SixBandGradingFixtures {
    static String response(double band, List<Map<String, Object>> components) {
        try {
            return new ObjectMapper().writeValueAsString(Map.of("grade", band, "components", components,
                    "understanding", "The response demonstrates the required concepts.",
                    "execution", "The supplied work has some errors.",
                    "engagement", "Several requirements were meaningfully addressed.",
                    "rationale", "The band reflects the submitted evidence.",
                    "nextStep", "Correct the missing requirement."));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    static Map<String, Object> component(String id, double attempted, double earned) {
        return Map.of("component", id, "attempted", attempted, "earned", earned);
    }
    static String completeAssignment() {
        return response(0.88, List.of(component("Assignment", 1, 0.95)));
    }
    static String twoHacks() {
        return response(0.85, List.of(component("Hack #1", 1, 0.9), component("Hack #2", 1, 0.675)));
    }
}
