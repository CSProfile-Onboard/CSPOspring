package com.open.spring.mvc.toolchain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.open.spring.mvc.toolchain.ToolchainStationRules.CheckResult;
import com.open.spring.mvc.toolchain.ToolchainStationRules.Evidence;

/** Output samples from macOS, Windows and Linux must all pass. */
class ToolchainStationRulesTest {
    private static final Duration UPDATE_MAX_AGE = Duration.ofHours(24);
    private final ToolchainStationRules stations =
            new ToolchainStationRules("opencs/pages", List.of("linux"), UPDATE_MAX_AGE);

    /** Evidence from an agent that did not say which OS it runs on. */
    private boolean passes(String stationId, Evidence... evidence) {
        return passesOn(null, stationId, evidence);
    }

    private boolean passesOn(String os, String stationId, Evidence... evidence) {
        List<CheckResult> results = stations.evaluate(stationId, os, List.of(evidence));
        return !results.isEmpty() && results.stream().allMatch(CheckResult::passed);
    }

    private static final Evidence LINUX_FOLDER = new Evidence("working-folder", 0, "/home/hope/opencs/pages");
    private static final Evidence LINUX_CLONE = new Evidence("pages-clone", 0, "/home/hope/opencs/pages");
    // Seconds since apt last refreshed its package lists, and the summary line of apt-get -s upgrade.
    private static final Evidence LISTS_FRESH = new Evidence("apt-lists-refreshed", 0, "600");
    private static final Evidence NOTHING_TO_UPGRADE =
            new Evidence("apt-upgrades", 0, "0 upgraded, 0 newly installed, 0 to remove and 2 not upgraded.");

    @Test
    void linuxFirstStationNeedsAnUpdatedSystem() {
        // An agent that does not send the update checks no longer opens the gate on Linux
        assertFalse(passesOn("linux", "terminal-town-gate", LINUX_FOLDER, LINUX_CLONE));
        assertTrue(passesOn("linux", "terminal-town-gate", LISTS_FRESH, NOTHING_TO_UPGRADE, LINUX_FOLDER, LINUX_CLONE));
    }

    @Test
    void linuxUpdateChecksComeFirst() {
        List<String> ids = stations.evaluate("terminal-town-gate", "linux", List.of()).stream().map(CheckResult::id).toList();
        assertEquals(List.of("apt-lists-refreshed", "apt-upgrades", "working-folder", "pages-clone"), ids);
    }

    @Test
    void staleOrUnreadablePackageListsFail() {
        long tooOld = UPDATE_MAX_AGE.toSeconds() + 1;
        assertFalse(passesOn("linux", "terminal-town-gate",
                new Evidence("apt-lists-refreshed", 0, String.valueOf(tooOld)), NOTHING_TO_UPGRADE, LINUX_FOLDER, LINUX_CLONE));
        assertTrue(passesOn("linux", "terminal-town-gate",
                new Evidence("apt-lists-refreshed", 0, String.valueOf(UPDATE_MAX_AGE.toSeconds())), NOTHING_TO_UPGRADE, LINUX_FOLDER, LINUX_CLONE));
        assertFalse(passesOn("linux", "terminal-town-gate",
                new Evidence("apt-lists-refreshed", 1, "apt has never refreshed its package lists"), NOTHING_TO_UPGRADE, LINUX_FOLDER, LINUX_CLONE));
        assertFalse(passesOn("linux", "terminal-town-gate",
                new Evidence("apt-lists-refreshed", 0, "-5"), NOTHING_TO_UPGRADE, LINUX_FOLDER, LINUX_CLONE));
    }

    @Test
    void pendingUpgradesOrNoAptFail() {
        assertFalse(passesOn("linux", "terminal-town-gate", LISTS_FRESH,
                new Evidence("apt-upgrades", 0, "100 upgraded, 0 newly installed, 0 to remove and 0 not upgraded."),
                LINUX_FOLDER, LINUX_CLONE));
        assertFalse(passesOn("linux", "terminal-town-gate", LISTS_FRESH,
                new Evidence("apt-upgrades", 127, "command not found: apt-get"), LINUX_FOLDER, LINUX_CLONE));
    }

    @Test
    void onlyTheConfiguredOsAndOnlyTheFirstStationAskForUpdates() {
        assertTrue(passesOn("macos", "terminal-town-gate",
                new Evidence("working-folder", 0, "/Users/hope/opencs/pages"),
                new Evidence("pages-clone", 0, "/Users/hope/opencs/pages")));
        assertTrue(passesOn("wsl", "terminal-town-gate", LINUX_FOLDER, LINUX_CLONE));
        assertTrue(passesOn("linux", "editor-isle-tower", new Evidence("editor", 0, "1.94.2")));
        // The summit re-checks the gate's clone but does not make a student update again
        List<String> summitIds = stations.evaluate("integration-summit", "linux", List.of()).stream().map(CheckResult::id).toList();
        assertFalse(summitIds.contains("apt-lists-refreshed"));
        assertFalse(summitIds.contains("apt-upgrades"));
    }

    @Test
    void terminalGateAcceptsPagesClonedIntoOpencsOnEveryOs() {
        assertTrue(passes("terminal-town-gate",
                new Evidence("working-folder", 0, "/Users/hope/opencs/pages"),
                new Evidence("pages-clone", 0, "/Users/hope/opencs/pages")));
        // Git for Windows prints the top level with forward slashes
        assertTrue(passes("terminal-town-gate",
                new Evidence("working-folder", 0, "C:\\Users\\Hope Doe\\opencs\\pages"),
                new Evidence("pages-clone", 0, "C:/Users/Hope Doe/opencs/pages")));
        assertTrue(passes("terminal-town-gate",
                new Evidence("working-folder", 0, "/home/hope/opencs/pages"),
                new Evidence("pages-clone", 0, "/home/hope/opencs/pages/\n")));
    }

    @Test
    void terminalGateNoLongerAsksForToolchainTrailFolder() {
        // The old directions made a toolchain-trail folder; the current ones clone pages into opencs.
        assertFalse(passes("terminal-town-gate",
                new Evidence("working-folder", 0, "/home/hope"),
                new Evidence("trail-folder", 0, "/home/hope/toolchain-trail")));
        assertFalse(passes("terminal-town-gate",
                new Evidence("working-folder", 0, "/home/hope/pages"),
                new Evidence("pages-clone", 0, "/home/hope/pages")));
        assertFalse(passes("terminal-town-gate",
                new Evidence("working-folder", 0, "/home/hope/opencs/pages"),
                new Evidence("pages-clone", 128, "fatal: not a git repository")));
    }

    @Test
    void compilerForgeAcceptsVersionOutputs() {
        assertTrue(passes("compiler-canyon-forge",
                new Evidence("python", 0, "Python 3.12.4"),
                new Evidence("pip", 0, "pip 24.0 from C:\\Python312\\Lib\\site-packages\\pip (python 3.12)"),
                new Evidence("ruby", 0, "ruby 3.3.4 (2024-07-09 revision be1089c8ec) [x64-mingw-ucrt]"),
                new Evidence("bundler", 0, "Bundler version 2.5.16"),
                new Evidence("rubygems", 0, "3.5.16")));
        assertTrue(passes("compiler-canyon-forge",
                new Evidence("python", 0, "Python 3.13.0"),
                new Evidence("pip", 0, "pip 24.2 from /opt/homebrew/lib/python3.13/site-packages/pip (python 3.13)"),
                new Evidence("ruby", 0, "ruby 3.4.1 (2024-12-25 revision 48d4efcb85) +PRISM [arm64-darwin24]"),
                new Evidence("bundler", 0, "4.0.1"),
                new Evidence("rubygems", 0, "3.6.2")));
        assertFalse(passes("compiler-canyon-forge",
                new Evidence("python", 0, "Python 2.7.18")));
    }

    @Test
    void gitVillageRejectsPlaceholderEmail() {
        assertFalse(passes("git-village-hall",
                new Evidence("git", 0, "git version 2.43.0"),
                new Evidence("git-name", 0, "Hope"),
                new Evidence("git-email", 0, "you@example.com")));
    }

    @Test
    void gitVillageRejectsValuesCopiedFromTheInstructions() {
        for (String email : List.of("your-email@gmail.com", "you@yourdomain", "ada@example.org")) {
            assertFalse(result("git-village-hall", "git-email", 0, email).passed(), email);
        }
        for (String email : List.of("t***@gmail.com", "thankyou@gmail.com")) {
            assertTrue(result("git-village-hall", "git-email", 0, email).passed(), email);
        }
        assertFalse(result("git-village-hall", "git-name", 0, "Your Name").passed());
        assertTrue(result("git-village-hall", "git-name", 0, "Ada Yourname-Smith").passed());
    }

    @Test
    void theRubyThatComesWithMacosIsTooOld() {
        assertFalse(result("compiler-canyon-forge", "ruby", 0, "ruby 2.6.10p210 (2022-04-12 revision 67958) [universal.arm64e-darwin24]").passed());
        for (String ruby : List.of("ruby 3.0.2p107 (2021-07-07)", "ruby 4.0.0 (2025-12-25)", "ruby 10.1.0")) {
            assertTrue(result("compiler-canyon-forge", "ruby", 0, ruby).passed(), ruby);
        }
    }

    @Test
    void failedChecksSayWhatWentWrong() {
        assertTrue(reason("compiler-canyon-forge", "ruby", 127, "command not found: ruby").contains("could not find the command ruby"));
        assertTrue(reason("github-gateway-arch", "remote-branch", 124, "timed out after 30s").contains("too long"));
        assertTrue(reason("git-village-hall", "git-name", 1, "").contains("not set up yet"));
        assertTrue(reason("terminal-town-gate", "pages-clone", 0, "/home/ada/pages").contains("/home/ada/pages"));
        // The agent's own explanations and a command's first error line are shown as they are
        String misspelled = "You set user.nmae, but the setting is spelled user.name.";
        assertEquals(misspelled, reason("git-village-hall", "git-name", 1, misspelled));
        assertEquals("No module named pip", reason("compiler-canyon-forge", "pip", 1, "\n\u001b[31mNo module named pip\u001b[0m\nmore"));
        assertEquals("", result("editor-isle-tower", "editor", 0, "1.94.2").reason());
        assertTrue(reason("build-bridge", "bundle-check", 1, "x".repeat(4000)).length() < 250);
    }

    @Test
    void anOldAptUpdateSaysHowOldInsteadOfShowingSeconds() {
        String reason = reason("terminal-town-gate", "apt-lists-refreshed", 0, String.valueOf(3 * 24 * 3600 + 5));
        assertTrue(reason.startsWith("The last apt update was 3 days ago; it must be within "), reason);
        assertFalse(reason.contains("259205"), reason);
        assertTrue(reason("terminal-town-gate", "apt-lists-refreshed", 1,
                "apt has not refreshed its package lists on this computer. Run: sudo apt update").startsWith("apt has not"));
    }

    @Test
    void reasonsNeverRepeatATokenInAUrl() {
        String reason = reason("github-gateway-arch", "remote-branch", 128,
                "fatal: unable to access 'https://ada:ghp_secret@github.com/ada/pages.git/'");
        assertFalse(reason.contains("ghp_secret"), reason);
        assertTrue(reason.contains("github.com/ada/pages.git"), reason);
    }

    private CheckResult result(String stationId, String checkId, int exitCode, String output) {
        return stations.evaluate(stationId, "linux", List.of(new Evidence(checkId, exitCode, output))).stream()
                .filter(check -> check.id().equals(checkId)).findFirst().orElseThrow();
    }

    private String reason(String stationId, String checkId, int exitCode, String output) {
        return result(stationId, checkId, exitCode, output).reason();
    }

    @Test
    void gatewayAndSummitAcceptGitOutput() {
        assertTrue(passes("github-gateway-arch",
                new Evidence("github-remote", 0, "origin\thttps://github.com/hope/portfolio.git (fetch)"),
                new Evidence("remote-branch", 0, "3f786850e387550fdab836ed7e6dc881de23001b\trefs/heads/main")));
        assertTrue(passes("build-bridge",
                new Evidence("bundle-check", 0, "The Gemfile's dependencies are satisfied")));
    }

    @Test
    void summitChecksPagesAndToolsWithoutCommitOrPush() {
        Evidence[] setup = {
                new Evidence("working-folder", 0, "/home/hope/opencs/pages"),
                new Evidence("pages-clone", 0, "/home/hope/opencs/pages"),
                new Evidence("python", 0, "Python 3.12.3"),
                new Evidence("pip", 0, "pip 24.0 from /usr/lib/python3/dist-packages/pip (python 3.12)"),
                new Evidence("ruby", 0, "ruby 3.3.0 (2023-12-25 revision 5124f9ac75) [x86_64-linux]"),
                new Evidence("bundler", 0, "Bundler version 2.5.4"),
                new Evidence("rubygems", 0, "3.5.3"),
                new Evidence("editor", 0, "1.94.2"),
                new Evidence("git", 0, "git version 2.43.0"),
                new Evidence("git-name", 0, "Hope"),
                new Evidence("git-email", 0, "h***@gmail.com")};
        assertTrue(passes("integration-summit", setup));

        List<String> ids = stations.evaluate("integration-summit", null, List.of(setup)).stream().map(CheckResult::id).toList();
        assertFalse(ids.contains("recent-commit"));
        assertFalse(ids.contains("push-dry-run"));

        // A missing tool still fails the summit
        Evidence[] noRuby = Arrays.stream(setup).filter(item -> !item.id().equals("ruby")).toArray(Evidence[]::new);
        assertFalse(passes("integration-summit", noRuby));
        // So does an old agent that still sends only a commit and a push dry run
        assertFalse(passes("integration-summit",
                new Evidence("recent-commit", 0, "a1b2c3d Add toolchain notes"),
                new Evidence("push-dry-run", 0, "Everything up-to-date")));
    }

    @Test
    void nonZeroExitCodeFailsEvenWithMatchingOutput() {
        assertFalse(passes("editor-isle-tower", new Evidence("editor", 1, "1.94.2")));
    }
}
