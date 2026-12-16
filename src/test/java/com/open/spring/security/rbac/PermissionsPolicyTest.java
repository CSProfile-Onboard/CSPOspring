package com.open.spring.security.rbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Checks {@code src/main/resources/data/permissions.json} against this application: the check to run whenever a
 * route, a rule in a security config or a guard annotation changes.
 *
 * <p>Run:  ./mvnw test -Dtest=PermissionsPolicyTest
 * <p>To write a fresh draft of the file from what the application does today (to compare, or to start again):
 * ./mvnw test -Dtest=PermissionsPolicyTest -Drbac.policy.draft=/a/folder/outside/the/repo/permissions.json
 */
class PermissionsPolicyTest {

    private static ProbeContext context;
    private static List<Probe.Probed> probed;

    @BeforeAll
    static void probeEverything() throws Exception {
        context = ProbeContext.real();
        probed = Probe.run(context, ControllerInventory.scan());
    }

    @AfterAll
    static void close() {
        context.close();
    }

    private static PolicyFile.Policy policy() throws Exception {
        return PolicyFile.parse(Files.readString(Path.of(PolicyFile.PATH), StandardCharsets.UTF_8));
    }

    private static List<String> first(List<String> problems) {
        return problems.stream().limit(10).toList();
    }

    // ---------------------------------------------------------------- the file against the application

    @Test
    void everyRequestIsCoveredByALineOfTheFile() throws Exception {
        PolicyFile.Policy policy = policy();
        List<String> problems = probed.stream().map(Probe.Probed::request).filter(request -> policy.lineFor(request) == null).toList();
        assertTrue(problems.isEmpty(), problems.size() + " requests the file says nothing about: " + first(problems));
    }

    /** So the file keeps no line for a route that is gone, and no rule that a deeper one has taken over. */
    @Test
    void everyLineOfTheFileDecidesSomeRequest() throws Exception {
        PolicyFile.Policy policy = policy();
        Set<String> deciding = new TreeSet<>();
        probed.forEach(p -> {
            PolicyFile.Line line = policy.lineFor(p.request());
            if (line != null) {
                deciding.add(line.name());
            }
        });
        List<String> idle = policy.lines().stream().map(PolicyFile.Line::name).filter(name -> !deciding.contains(name)).toList();
        assertTrue(idle.isEmpty(), idle.size() + " lines of the file decide no request of the application: " + first(idle));
    }

    @Test
    void theFileSaysWhoCanMakeEachRequestToday() throws Exception {
        PolicyFile.Policy policy = policy();
        List<String> problems = new ArrayList<>();
        for (Probe.Probed p : probed) {
            String file = policy.levelOf(p.request());
            String today = PolicyDraft.effective(p);
            if (file != null && !file.equals(today)) {
                problems.add(p.request() + ": the file says " + file + ", the application lets " + today + " through");
            }
        }
        assertTrue(problems.isEmpty(), problems.size() + " requests where the file and the application differ: " + first(problems));
    }

    @Test
    void noGuardIsTooComplexToRead() {
        List<String> unreadable = probed.stream().filter(PolicyDraft::unreadable).map(Probe.Probed::request).toList();
        assertTrue(unreadable.isEmpty(), "a guard annotation cannot be read here, so say by hand who may: " + first(unreadable));
    }

    @Test
    void noRequestCanBeMadeByNobody() {
        List<String> nobody = probed.stream().filter(p -> PolicyDraft.effective(p).equals("nobody")).map(Probe.Probed::request).toList();
        assertTrue(nobody.isEmpty(), "no caller can make these: a rule and a guard disagree: " + first(nobody));
    }

    @Test
    void everyRoleTheRulesNameIsDeclaredSoItIsAsked() throws Exception {
        Set<String> named = new TreeSet<>();
        for (String file : List.of("SecurityConfig.java", "MvcSecurityConfig.java")) {
            String source = Files.readString(Path.of("src/main/java/com/open/spring/security", file), StandardCharsets.UTF_8);
            Matcher matcher = Pattern.compile("\"(ROLE_[A-Z_]+)\"").matcher(source);
            while (matcher.find()) {
                named.add(matcher.group(1));
            }
        }
        assertFalse(named.isEmpty());
        Set<String> declared = policy().roleNames();
        assertTrue(declared.containsAll(named), "a rule names a role the file does not declare: " + named + " against " + declared);
        assertEquals(new TreeSet<>(Reading.ROLES), new TreeSet<>(declared), "the probe asks as each declared role, so the two lists are one list");
    }

    @Test
    void theDraftOfWhatTheApplicationDoesPassesTheLoaderAndMatches() throws Exception {
        String draft = PolicyDraft.json(probed, "misc");
        PolicyFile.Policy parsed = PolicyFile.parse(draft);
        probed.forEach(p -> assertEquals(PolicyDraft.effective(p), parsed.levelOf(p.request()), p.request()));
        assertEquals(draft, PolicyDraft.json(probed, "misc"), "the same application must give the same draft");
        String out = System.getProperty("rbac.policy.draft");
        if (out != null && !out.isBlank()) {
            Path file = Path.of(out).toAbsolutePath();
            assertFalse(file.startsWith(Path.of("").toAbsolutePath()), "write the draft outside the repository, then compare, not to " + file);
            Files.createDirectories(file.getParent());
            Files.writeString(file, draft, StandardCharsets.UTF_8);
            System.out.println("RBAC DRAFT written to " + file);
        }
    }

    // ---------------------------------------------------------------- the loader's own rules
    //
    // FAKE TEST PATHS. Every path below starts with /fake-test/. None of them is a route of this application and none
    // of them is in permissions.json: they are made up to check how the file is read.

    private static final String FAKE_TEST_FILE = """
            {"role_names": ["ROLE_ADMIN", "ROLE_TEACHER"],
             "groups": {"fake_test_admin": ["ROLE_ADMIN"], "fake_test_staff": ["ROLE_TEACHER", "ROLE_ADMIN"]},
             "free": ["POST /fake-test/open-on-purpose", "GET /fake-test/area/open"],
             "legacy_open": [{"owner": "fake-test-owner", "requests": ["GET /fake-test/open-undecided"]}],
             "paths": {
               "/fake-test/area": {"GET": "signed_in", "DELETE": "fake_test_admin"},
               "/fake-test/area/{id}": {"GET": "fake_test_staff"},
               "/fake-test/area/{id}/notes": {"GET": "signed_in"},
               "/fake-test/area/mine": {"GET": "signed_in"}}}
            """;

    private static String level(String fakeTestRequest) {
        return PolicyFile.parse(FAKE_TEST_FILE).levelOf(fakeTestRequest);
    }

    private static void refused(String from, String to, String words) {
        assertTrue(FAKE_TEST_FILE.contains(from), "the example does not contain " + from);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> PolicyFile.parse(FAKE_TEST_FILE.replace(from, to)));
        assertTrue(error.getMessage().contains(words), error.getMessage());
    }

    @Test
    void aPathCoversWhatIsUnderItUntilADeeperPathSaysOtherwise() {
        assertEquals("signed_in", level("GET /fake-test/area"));
        assertEquals("roles:ROLE_ADMIN", level("DELETE /fake-test/area/{id}/anything/below"));
        assertEquals("roles:ROLE_ADMIN,ROLE_TEACHER", level("GET /fake-test/area/{id}"));
        assertEquals("roles:ROLE_ADMIN,ROLE_TEACHER", level("GET /fake-test/area/{id}/other"));
        assertEquals("signed_in", level("GET /fake-test/area/{id}/notes/{note}"));
    }

    @Test
    void eachMethodIsReadOnItsOwn() {
        assertEquals("roles:ROLE_ADMIN", level("DELETE /fake-test/area"));
        assertEquals(null, level("POST /fake-test/area"), "no line says who may POST there");
        assertEquals(null, level("GET /fake-test/elsewhere"));
        assertEquals(null, level("GET /fake-test/areas"), "a path covers whole segments, not letters");
    }

    @Test
    void aFixedSegmentWinsOverAVariableAndTheVariablesNameDoesNotMatter() {
        assertEquals("signed_in", level("GET /fake-test/area/mine"));
        assertEquals("roles:ROLE_ADMIN,ROLE_TEACHER", level("GET /fake-test/area/{other:[a-z/]{1,4}}"));
    }

    @Test
    void anOpenRequestOpensItselfAndNothingUnderIt() {
        assertEquals("anyone", level("POST /fake-test/open-on-purpose"));
        assertEquals("anyone", level("GET /fake-test/open-undecided"));
        assertEquals("anyone", level("GET /fake-test/area/open"));
        assertEquals(null, level("POST /fake-test/open-on-purpose/below"));
        assertEquals("roles:ROLE_ADMIN,ROLE_TEACHER", level("GET /fake-test/area/open/below"), "under an open request, the path rules still decide");
        assertEquals(null, level("GET /fake-test/open-on-purpose"), "another method is another request");
    }

    @Test
    void aFixedRequestBesideAnOpenVariableOneNeedsALineOfItsOwn() {
        Map<String, String> fakeTestLevels = new TreeMap<>();
        fakeTestLevels.put("POST /fake-test/report/{code}", "anyone");
        fakeTestLevels.put("POST /fake-test/report/make-code", "signed_in");
        assertEquals(Map.of("POST", Map.of("/fake-test/report/make-code", "signed_in")), PathRules.fewest(fakeTestLevels));
    }

    @Test
    void aPathRuleCanNotOpenAnything() {
        refused("\"DELETE\": \"fake_test_admin\"", "\"DELETE\": \"anyone\"", "written in free");
        refused("\"DELETE\": \"fake_test_admin\"", "\"DELETE\": \"free\"", "written in free");
    }

    @Test
    void aRequestSaidTwiceIsRefused() {
        refused("\"GET /fake-test/area/open\"]", "\"GET /fake-test/area/open\", \"GET /fake-test/open-undecided\"]", "written twice");
        refused("\"GET /fake-test/area/open\"]", "\"GET /fake-test/area/mine\"]", "is said twice");
        refused("\"/fake-test/area/mine\"", "\"/fake-test/area/{other}\"", "is said twice");
        refused("\"/fake-test/area/mine\"", "\"/fake-test/area\"", "not valid JSON");
    }

    @Test
    void aGroupThatIsUnknownEmptyRepeatedOrUnusedIsRefused() {
        refused("\"GET\": \"fake_test_staff\"", "\"GET\": \"fake_test_nobody\"", "not in groups");
        refused("[\"ROLE_ADMIN\"], ", "[], ", "needs a list of roles");
        refused("[\"ROLE_TEACHER\", \"ROLE_ADMIN\"]", "[\"ROLE_ADMIN\"]", "repeats the roles of another group");
        refused("\"GET\": \"fake_test_staff\"", "\"GET\": \"signed_in\"", "used by no path");
        refused("\"fake_test_admin\": [", "\"signed_in\": [", "cannot be a group's name");
    }

    @Test
    void aRoleThatIsNotDeclaredIsRefused() {
        refused("[\"ROLE_ADMIN\"], ", "[\"ROLE_ADMINISTRATOR\"], ", "not in role_names");
        refused("\"role_names\": [\"ROLE_ADMIN\", \"ROLE_TEACHER\"]", "\"role_names\": [\"admin\"]", "not a role name");
        refused("\"role_names\": [\"ROLE_ADMIN\", \"ROLE_TEACHER\"]", "\"role_names\": []", "role_names is empty");
    }

    @Test
    void aLegacyOpenGroupNeedsAnOwnerAndRequests() {
        refused("\"owner\": \"fake-test-owner\", ", "", "needs an owner");
        refused("\"owner\": \"fake-test-owner\"", "\"owner\": \" \"", "needs an owner");
        refused("\"requests\": [\"GET /fake-test/open-undecided\"]", "\"requests\": []", "lists no requests");
    }

    @Test
    void anEntryThatIsNotAMethodAndAPathIsRefused() {
        refused("\"GET /fake-test/area/open\"", "\"/fake-test/area/open\"", "not \"METHOD /path\"");
        refused("\"GET /fake-test/area/open\"", "7", "not a text");
        refused("\"DELETE\": ", "\"ANY\": ", "is not a method");
        refused("\"/fake-test/area/mine\"", "\"fake-test/area/mine\"", "is not a path");
    }

    @Test
    void aMissingOrUnknownKeyIsRefused() {
        refused("\"free\"", "\"public\"", "unknown key");
        refused("\"free\": [\"POST /fake-test/open-on-purpose\", \"GET /fake-test/area/open\"],", "", "needs the key free");
        refused("\"paths\": {", "\"paths\": [], \"was\": {", "unknown key");
    }
}
