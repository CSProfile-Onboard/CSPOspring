package com.open.spring.mvc.groups;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Which group chat each Capstone project has. FAKE TEST DATA: the made-up projects and groups below start with
 * fake-test; the committed file is checked as it is.
 */
class CapstoneGroupMapTest {

    private static void refused(String json, String words) {
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> new CapstoneGroupMap(json));
        assertTrue(error.getMessage().contains(words), error.getMessage());
    }

    @Test
    void theCommittedFileIsReadAndEveryEntryIsClear() {
        CapstoneGroupMap committed = new CapstoneGroupMap();
        assertFalse(committed.all().isEmpty(), "data/capstone_groups.json should be on the classpath and name some projects");
        Set<String> classNames = Set.of("CSA", "CSP", "CSH", "CSSE");
        committed.all().forEach((project, group) -> {
            assertTrue(project.matches("/capstone/[a-z0-9-]+/"), project);
            assertFalse(group.isBlank(), project);
            assertFalse(classNames.contains(group.toUpperCase()), project + " names the class group " + group + ", not the team's own group");
        });
    }

    @Test
    void aProjectHasItsGroupAndAnUnknownProjectHasNone() {
        CapstoneGroupMap map = new CapstoneGroupMap("{\"/capstone/fake-test-one/\": \"fake-test-group\"}");
        assertEquals(Optional.of("fake-test-group"), map.groupFor("/capstone/fake-test-one/"));
        assertEquals(Optional.empty(), map.groupFor("/capstone/fake-test-two/"));
        assertEquals(Optional.empty(), map.groupFor(null));
    }

    @Test
    void twoProjectsMayShareOneGroup() {
        CapstoneGroupMap map = new CapstoneGroupMap("{\"/capstone/fake-test-a/\": \"fake-test-shared\", \"/capstone/fake-test-b/\": \"fake-test-shared\"}");
        assertEquals(map.groupFor("/capstone/fake-test-a/"), map.groupFor("/capstone/fake-test-b/"));
    }

    @Test
    void aFileThatIsNotClearStopsTheApplicationWithTheEntryNamed() {
        refused("[]", "must be one object");
        refused("{", "not valid JSON");
        refused("{} {}", "not valid JSON");
        refused("{\"/capstone/fake-test/\": \"a\", \"/capstone/fake-test/\": \"b\"}", "not valid JSON");
        refused("{\"capstone/fake-test/\": \"fake-test-group\"}", "not a project permalink");
        refused("{\"/capstone/Fake_Test/\": \"fake-test-group\"}", "not a project permalink");
        refused("{\"/capstone/fake-test\": \"fake-test-group\"}", "not a project permalink");
        refused("{\"/capstone/fake-test/\": \"  \"}", "needs the name of its group");
        refused("{\"/capstone/fake-test/\": 5}", "needs the name of its group");
        refused("{\"/capstone/fake-test/\": \" fake-test-group\"}", "spaces around it");
    }
}
