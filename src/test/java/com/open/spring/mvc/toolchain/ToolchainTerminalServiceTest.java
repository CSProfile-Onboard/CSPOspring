package com.open.spring.mvc.toolchain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

class ToolchainTerminalServiceTest {
    private final JsonNode content = new ToolchainTerminalService().content();

    @Test
    void namesOnlyStationsTheRulesKnow() {
        ToolchainStationRules rules = new ToolchainStationRules("opencs/pages", List.of("linux"), Duration.ofHours(24));
        JsonNode names = content.path("stationNames");
        assertFalse(names.isEmpty());
        names.fieldNames().forEachRemaining(id -> assertTrue(rules.isKnown(id), id));
        assertTrue(names.has(ToolchainStationRules.FIRST_STATION));
        assertTrue(names.has(ToolchainStationRules.BOSS_STATION));
    }

    @Test
    void saysSomethingForEveryStationStatus() {
        for (String status : List.of(ToolchainSessionEntity.CHECKING, ToolchainSessionEntity.VERIFIED,
                ToolchainSessionEntity.FAILED)) {
            assertFalse(content.path("stationStatuses").path(status).path("headline").asText().isBlank(), status);
        }
    }
}
