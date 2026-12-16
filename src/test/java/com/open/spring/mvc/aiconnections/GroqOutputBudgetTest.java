package com.open.spring.mvc.aiconnections;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GroqOutputBudgetTest {
    @Test void normalBudgetGrowsWithRequiredScores() {
        assertEquals(new GroqOutputBudget(608, false), GroqOutputBudget.forHackCount(0));
        assertEquals(new GroqOutputBudget(704, false), GroqOutputBudget.forHackCount(2));
        assertEquals(new GroqOutputBudget(800, false), GroqOutputBudget.forHackCount(3));
    }
    @Test void compressionPreservesRoomForEveryScoreBeforeSkipping() {
        assertEquals(new GroqOutputBudget(576, true), GroqOutputBudget.forHackCount(4));
        assertEquals(new GroqOutputBudget(720, true), GroqOutputBudget.forHackCount(7));
        assertEquals(new GroqOutputBudget(768, true), GroqOutputBudget.forHackCount(8));
        assertFalse(GroqOutputBudget.forHackCount(9).fits());
        assertFalse(GroqOutputBudget.forHackCount(Integer.MAX_VALUE).fits());
        assertThrows(IllegalArgumentException.class, () -> GroqOutputBudget.forHackCount(-1));
    }
}
