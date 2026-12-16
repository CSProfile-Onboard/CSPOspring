package com.open.spring.mvc.toolchain;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * The Toolchain Trail stations and the checks that verify each one.
 *
 * The local agent (scripts/toolchain_agent.py in the pages repository) runs one
 * command per check id below and sends back its exit code and output. The rules
 * here decide pass/fail, so the browser and the agent never decide progress.
 * Check ids must match collect_evidence() in the agent.
 *
 * Patterns accept output from macOS, Windows and Linux (including WSL):
 * paths may use / or \, and git/ruby/python print the same version lines on all three.
 */
@Component
public class ToolchainStationRules {
    public static final String BOSS_STATION = "integration-summit";
    /** The station that opens the trail; on the update OSes it first checks the system is updated. */
    public static final String FIRST_STATION = "terminal-town-gate";

    /** One piece of evidence from the agent. */
    public record Evidence(String id, Integer exitCode, String output) {}

    /**
     * What the game shows for one check. For a failed check, reason says what was wrong in this
     * student's evidence and detail is the general fix; both are empty when it passed.
     */
    public record CheckResult(String id, String label, boolean passed, String detail, String reason) {}

    /**
     * One check: passes decides it from the agent's output, fix is the general advice, and
     * wrongAnswer explains an output that ran fine (exit code 0) but did not pass.
     */
    private record Rule(String id, String label, Predicate<String> passes, String fix, Function<String, String> wrongAnswer) {
        Rule(String id, String label, Predicate<String> passes, String fix) {
            this(id, label, passes, fix, ToolchainStationRules::unexpectedAnswer);
        }

        /** Why this rule failed for this evidence, in one line for the game. */
        String reason(Integer exitCode, String output) {
            String line = firstLine(output);
            if (exitCode == null) {
                return "The agent did not say how the command ended.";
            }
            if (exitCode == TIMED_OUT) {
                return "The command took too long, so the agent stopped it.";
            }
            if (exitCode == NOT_FOUND && line.startsWith(NOT_FOUND_PREFIX)) {
                return "Your computer could not find the command " + line.substring(NOT_FOUND_PREFIX.length())
                    + ". It is not installed, or a new terminal cannot find it yet.";
            }
            if (line.isEmpty()) {
                return "The command found nothing, so this is not set up yet.";
            }
            return exitCode == 0 ? wrongAnswer.apply(line) : line; // a failed command explains itself
        }
    }

    /** Stations whose checks the boss station runs again: the pages clone and every required tool. */
    private static final List<String> FINAL_CHECK_STATIONS =
        List.of("terminal-town-gate", "compiler-canyon-forge", "editor-isle-tower", "git-village-hall");

    // Exit codes run_command() in the agent reports when a command did not run to its end.
    private static final int TIMED_OUT = 124;
    private static final int NOT_FOUND = 127;
    private static final String NOT_FOUND_PREFIX = "command not found: ";
    private static final int MAX_REASON_LENGTH = 200;
    private static final Pattern ANSI_COLOR = Pattern.compile("\\x1b\\[[0-9;]*m");
    private static final Pattern URL_CREDENTIALS = Pattern.compile("(://)[^/@\\s]+@");
    // Values copied from the instructions unchanged. The agent sends such an email unredacted.
    private static final Pattern PLACEHOLDER_NAME = Pattern.compile("^your[ -]?name$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PLACEHOLDER_EMAIL = Pattern.compile(
        "^(?:you|your[-._]?(?:e?mail|name))@|@(?:example\\.(?:com|org|net)|yourdomain)\\b", Pattern.CASE_INSENSITIVE);

    private final Map<String, List<Rule>> stations = new LinkedHashMap<>();
    private final List<Rule> systemUpdateRules;
    private final List<String> systemUpdateOs;

    /**
     * projectFolder is where the first station tells students to clone pages, e.g. opencs/pages.
     * systemUpdateOs lists the agent OS names (linux, wsl, ...) that must show an updated system
     * at the first station, no more than systemUpdateMaxAge after their last apt update.
     */
    public ToolchainStationRules(@Value("${toolchain.project-folder}") String projectFolder,
            @Value("${toolchain.system-update-os}") List<String> systemUpdateOs,
            @Value("${toolchain.system-update-max-age}") Duration systemUpdateMaxAge) {
        this.systemUpdateOs = List.copyOf(systemUpdateOs);
        long maxAgeSeconds = systemUpdateMaxAge.toSeconds();
        systemUpdateRules = List.of(
            // The agent sends how many seconds ago apt last refreshed its package lists.
            new Rule("apt-lists-refreshed", "Package lists updated (sudo apt update)",
                output -> isWholeNumberAtMost(output, maxAgeSeconds),
                "Run: sudo apt update",
                output -> output.matches("\\d{1,18}")
                    ? "The last apt update was " + describeAge(Long.parseLong(output)) + " ago; it must be within "
                        + describeAge(maxAgeSeconds) + "."
                    : unexpectedAnswer(output)),
            // The agent sends apt-get -s upgrade's summary line; "0 upgraded" means nothing is waiting.
            rule("apt-upgrades", "Updates installed (sudo apt upgrade)", "^0 upgraded,",
                "Run: sudo apt upgrade -y"));
        stations.put(FIRST_STATION, List.of(
            rule("working-folder", "Working folder", "^(?:/|[A-Za-z]:[\\\\/]|\\\\\\\\)\\S*",
                "Run the agent from a terminal so it can read your current folder."),
            rule("pages-clone", "Cloned pages into " + projectFolder, endsWithFolder(projectFolder),
                "Clone the class repo so it is at ~/" + projectFolder + ", then run the agent from inside it.")));
        stations.put("compiler-canyon-forge", List.of(
            rule("python", "Python 3", "\\bPython\\s+3\\.\\d+", "Install Python 3 and make sure python3 (or py on Windows) runs."),
            rule("pip", "pip", "^pip\\s+\\d+(?:\\.\\d+)+", "Run: python3 -m ensurepip --upgrade"),
            // macOS comes with Ruby 2.6, which cannot install the class gems, so it does not count as set up.
            rule("ruby", "Ruby 3 or newer", "\\bruby\\s+(?:[3-9]|\\d{2,})(?:\\.\\d+)+",
                "Install Ruby 3 or newer for your operating system, then open a new terminal."),
            // Bundler 2 prints "Bundler version 2.x"; Bundler 4+ prints only the number.
            rule("bundler", "Bundler", "^(?:Bundler version\\s+)?\\d+\\.\\d+", "Run: gem install bundler"),
            rule("rubygems", "RubyGems", "^\\d+\\.\\d+(?:\\.\\d+)?", "RubyGems comes with Ruby; reinstall Ruby if gem --version fails.")));
        stations.put("editor-isle-tower", List.of(
            rule("editor", "VS Code or Cursor", "^\\d+\\.\\d+(?:\\.\\d+)?",
                "Install VS Code and add the code command to your PATH (Command Palette: Shell Command: Install 'code' command in PATH).")));
        stations.put("git-village-hall", List.of(
            rule("git", "Git", "\\bgit version\\s+\\d+(?:\\.\\d+)+", "Install Git, then open a new terminal."),
            new Rule("git-name", "Git author name", output -> !output.isBlank() && !PLACEHOLDER_NAME.matcher(output).find(),
                "Run: git config --global user.name \"Your Name\""),
            new Rule("git-email", "Git author email",
                output -> output.contains("@") && !PLACEHOLDER_EMAIL.matcher(output).find(),
                "Run: git config --global user.email \"you@yourdomain\" with your real email.")));
        stations.put("github-gateway-arch", List.of(
            rule("github-remote", "GitHub remote", "github\\.com[:/]\\S+",
                "Run the agent inside a repository you cloned from GitHub."),
            rule("remote-branch", "Remote branch reachable", "\\b[0-9a-f]{40,64}\\s+refs/heads/\\S+",
                "Check your network, then run git ls-remote --heads origin inside the repository.")));
        stations.put("build-bridge", List.of(
            rule("bundle-check", "Project dependencies installed",
                "the gemfile.s dependencies are satisfied|bundle complete!",
                "Inside the project run ./scripts/venv.sh (or bundle install), then run the agent again.")));
        // The finish line only confirms the setup; it never commits or pushes to pages.
        List<Rule> finalChecks = new ArrayList<>();
        FINAL_CHECK_STATIONS.forEach(station -> finalChecks.addAll(stations.get(station)));
        stations.put(BOSS_STATION, List.copyOf(finalChecks));
    }

    /** Matches a path that ends in the folder, with / or \\ between its parts (Windows Git prints C:/...). */
    private static String endsWithFolder(String folder) {
        List<String> parts = new ArrayList<>();
        for (String part : folder.split("/")) {
            parts.add(Pattern.quote(part));
        }
        return "(?:^|[\\\\/])" + String.join("[\\\\/]", parts) + "[\\\\/]?$";
    }

    /** True when the output is a number of seconds from 0 up to the limit. */
    private static boolean isWholeNumberAtMost(String output, long limit) {
        if (!output.matches("\\d{1,18}")) {
            return false; // not a count of seconds, e.g. an error message
        }
        return Long.parseLong(output) <= limit;
    }

    /** A number of seconds as whole days, hours or minutes. */
    private static String describeAge(long seconds) {
        Duration age = Duration.ofSeconds(seconds);
        if (age.toDays() > 0) return plural(age.toDays(), "day");
        if (age.toHours() > 0) return plural(age.toHours(), "hour");
        return plural(Math.max(1, age.toMinutes()), "minute");
    }

    private static String plural(long count, String unit) {
        return count + " " + unit + (count == 1 ? "" : "s");
    }

    private static String unexpectedAnswer(String line) {
        return "Found \"" + line + "\", which is not what this check needs.";
    }

    private static Rule rule(String id, String label, String regex, String fix) {
        Pattern pattern = Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
        return new Rule(id, label, output -> pattern.matcher(output).find(), fix);
    }

    /** The teacher's stationRules.requireAccessible: unknown stations get a 400. */
    public void requireAccessible(String studentUid, String stationId) {
        if (stationId == null || !stations.containsKey(stationId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown station.");
        }
    }

    public boolean isKnown(String stationId) {
        return stationId != null && stations.containsKey(stationId);
    }

    /** The station's rules for this OS: the first station starts with the system update on the update OSes. */
    private List<Rule> rulesFor(String stationId, String os) {
        List<Rule> rules = new ArrayList<>();
        boolean opensTheTrail = FIRST_STATION.equals(stationId);
        boolean osMustBeUpdated = os != null && systemUpdateOs.contains(os);
        if (opensTheTrail && osMustBeUpdated) {
            rules.addAll(systemUpdateRules); // update first, before any other check
        }
        rules.addAll(stations.getOrDefault(stationId, List.of()));
        return rules;
    }

    /** Checks every rule of the station for the agent's OS; a check the agent did not send fails. */
    public List<CheckResult> evaluate(String stationId, String os, List<Evidence> evidence) {
        Map<String, Evidence> byId = new LinkedHashMap<>();
        for (Evidence item : evidence) {
            if (item != null && item.id() != null) {
                byId.putIfAbsent(item.id(), item);
            }
        }
        List<CheckResult> results = new ArrayList<>();
        for (Rule rule : rulesFor(stationId, os)) {
            Evidence item = byId.get(rule.id());
            if (item == null) {
                results.add(new CheckResult(rule.id(), rule.label(), false, "The agent did not send this check. Update the agent and run it again.", ""));
                continue;
            }
            String output = item.output() == null ? "" : item.output().strip();
            boolean passed = Integer.valueOf(0).equals(item.exitCode()) && rule.passes().test(output);
            results.add(new CheckResult(rule.id(), rule.label(), passed,
                passed ? "" : rule.fix(), passed ? "" : rule.reason(item.exitCode(), output)));
        }
        return results;
    }

    /** The first line with text, without terminal colors or a token inside a URL, cut to fit the game. */
    private static String firstLine(String output) {
        String line = ANSI_COLOR.matcher(output).replaceAll("").lines()
            .map(String::strip).filter(text -> !text.isEmpty()).findFirst().orElse("");
        line = URL_CREDENTIALS.matcher(line).replaceAll("$1");
        return line.length() <= MAX_REASON_LENGTH ? line : line.substring(0, MAX_REASON_LENGTH) + "...";
    }
}
