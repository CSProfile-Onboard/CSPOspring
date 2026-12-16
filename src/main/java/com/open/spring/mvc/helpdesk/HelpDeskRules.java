package com.open.spring.mvc.helpdesk;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The Help Desk's rules, with no I/O: what a help request and a helper profile may hold, and the words of the
 * first direct message a match sends. The page (help-desk-model.js on Pages) checks the same limits first, so
 * a student sees why before sending; these checks are the ones that count.
 *
 * A request is about one lesson page (its path on the site, like /csa/unit-1/variables/) and one part of it: a
 * section heading, a hack or the assignment. Nothing here trusts the page's words: every text is trimmed, its
 * control characters dropped, and its length checked.
 */
public final class HelpDeskRules {

    public static final int MIN_DESCRIPTION = 10;
    public static final int MAX_DESCRIPTION = 1000;
    public static final int MAX_PART = 120;
    public static final int MAX_TITLE = 200;
    public static final int MAX_LESSON_PATH = 512;
    public static final int MAX_BIO = 300;
    public static final int MAX_EXPERTISE = 12;
    public static final int MAX_EXPERTISE_LENGTH = 80;
    /** A student can wait on at most this many open requests at once, so the board stays useful. */
    public static final int MAX_OPEN_PER_PERSON = 5;
    /** How much of the problem the first direct message quotes. */
    static final int INTRO_EXCERPT = 280;

    private static final Pattern COURSE = Pattern.compile("^[a-z0-9-]{1,16}$");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n]]");

    /** Where a request is in its life. Stored by name. */
    public enum Status {
        OPEN, MATCHED, RESOLVED
    }

    /** How soon the student needs help. Stored by name. */
    public enum Urgency {
        LOW, NORMAL, HIGH
    }

    /** A new request as the page sends it. */
    public record RequestInput(String lessonUrl, String lessonTitle, String course, String part,
            String description, String urgency) {
    }

    /** A request that passed every check, ready to save. */
    public record CleanRequest(String lessonPath, String lessonTitle, String course, String part,
            String description, Urgency urgency) {
    }

    /** A helper profile as the page sends it; null leaves a field as it is. */
    public record ProfileInput(String bio, List<String> expertise, List<String> courses, Boolean available) {
    }

    /** A helper profile that passed every check. */
    public record CleanProfile(String bio, List<String> expertise, List<String> courses, boolean available) {
    }

    private HelpDeskRules() {
    }

    /** Checks a new request; a 400 names the first problem. */
    public static CleanRequest checkRequest(RequestInput input) {
        if (input == null) {
            throw badRequest("Send the lesson, the part you need help with and a description.");
        }
        String path = lessonPath(input.lessonUrl());
        String title = text(input.lessonTitle(), false);
        if (title.isEmpty()) {
            throw badRequest("Say which lesson this is about.");
        }
        if (title.length() > MAX_TITLE) {
            throw badRequest("The lesson title can be at most " + MAX_TITLE + " characters.");
        }
        String part = text(input.part(), false);
        if (part.isEmpty()) {
            throw badRequest("Pick the part of the lesson or the assignment you need help with.");
        }
        if (part.length() > MAX_PART) {
            throw badRequest("The part can be at most " + MAX_PART + " characters.");
        }
        String description = text(input.description(), true);
        if (description.length() < MIN_DESCRIPTION) {
            throw badRequest("Describe the problem in at least " + MIN_DESCRIPTION + " characters.");
        }
        if (description.length() > MAX_DESCRIPTION) {
            throw badRequest("The description can be at most " + MAX_DESCRIPTION + " characters.");
        }
        return new CleanRequest(path, title, course(input.course()), part, description, urgency(input.urgency()));
    }

    /**
     * The path of a lesson page: a site path or a full link to one, without its query or fragment, so one lesson
     * reached from Topics and from a course is one lesson here.
     */
    public static String lessonPath(String url) {
        String raw = url == null ? "" : url.trim();
        if (raw.isEmpty()) {
            throw badRequest("Say which lesson page this is about.");
        }
        String path;
        try {
            path = new URI(raw).getPath();
        } catch (URISyntaxException e) {
            throw badRequest("The lesson address is not a page on this site.");
        }
        if (path == null || !path.startsWith("/") || path.startsWith("//") || CONTROL.matcher(path).find()
                || path.contains("\n") || path.contains(" ")) {
            throw badRequest("The lesson address is not a page on this site.");
        }
        if (path.length() > MAX_LESSON_PATH) {
            throw badRequest("The lesson address is too long.");
        }
        return path;
    }

    /** A course code like csa, or null when none was given. */
    public static String course(String course) {
        if (course == null || course.isBlank()) {
            return null;
        }
        String code = course.trim().toLowerCase(Locale.ROOT);
        if (!COURSE.matcher(code).matches()) {
            throw badRequest("That course code is not one this site uses.");
        }
        return code;
    }

    /** NORMAL when none was given. */
    public static Urgency urgency(String urgency) {
        if (urgency == null || urgency.isBlank()) {
            return Urgency.NORMAL;
        }
        try {
            return Urgency.valueOf(urgency.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw badRequest("Urgency is low, normal or high.");
        }
    }

    /** A status filter for the board: open, matched, resolved, or all (null). */
    public static Status statusFilter(String status) {
        if (status == null || status.isBlank()) {
            return Status.OPEN;
        }
        if ("all".equalsIgnoreCase(status.trim())) {
            return null;
        }
        try {
            return Status.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw badRequest("Status is open, matched, resolved or all.");
        }
    }

    /** Checks a profile change against what is saved; null fields keep their saved values. */
    public static CleanProfile checkProfile(ProfileInput input, CleanProfile saved) {
        if (input == null) {
            throw badRequest("Send a bio, your strengths, your courses or whether you are available.");
        }
        String bio = input.bio() == null ? saved.bio() : text(input.bio(), true);
        if (bio.length() > MAX_BIO) {
            throw badRequest("Your bio can be at most " + MAX_BIO + " characters.");
        }
        List<String> expertise = input.expertise() == null ? saved.expertise() : expertise(input.expertise());
        List<String> courses = input.courses() == null ? saved.courses() : courses(input.courses());
        boolean available = input.available() == null ? saved.available() : input.available();
        return new CleanProfile(bio, expertise, courses, available);
    }

    private static List<String> expertise(List<String> items) {
        Set<String> seen = new LinkedHashSet<>();
        List<String> clean = new ArrayList<>();
        for (String item : items) {
            String value = text(item, false);
            if (value.isEmpty() || !seen.add(value.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (value.length() > MAX_EXPERTISE_LENGTH) {
                throw badRequest("Each strength can be at most " + MAX_EXPERTISE_LENGTH + " characters.");
            }
            clean.add(value);
        }
        if (clean.size() > MAX_EXPERTISE) {
            throw badRequest("List at most " + MAX_EXPERTISE + " strengths.");
        }
        return List.copyOf(clean);
    }

    private static List<String> courses(List<String> items) {
        Set<String> clean = new LinkedHashSet<>();
        for (String item : items) {
            String code = course(item);
            if (code != null) {
                clean.add(code);
            }
        }
        return List.copyOf(clean);
    }

    /** Expertise and courses are stored one per line; no item can hold a line break. */
    public static String joinLines(List<String> items) {
        return items == null || items.isEmpty() ? "" : String.join("\n", items);
    }

    public static List<String> splitLines(String stored) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        return stored.lines().map(String::trim).filter(line -> !line.isEmpty()).toList();
    }

    /**
     * The first direct message of a match, sent by the helper. A direct message's body is shown as sanitised HTML,
     * so every student-written word is escaped and stays text.
     */
    public static String introMessage(String lessonTitle, String part, String description) {
        String excerpt = description.length() > INTRO_EXCERPT
                ? description.substring(0, INTRO_EXCERPT).trim() + "…"
                : description;
        return "🙋 Help Desk: I volunteered to help with <b>" + escape(lessonTitle) + "</b> (" + escape(part)
                + ").<br>You asked: “" + escape(excerpt).replace("\n", "<br>") + "”<br>What have you tried so far?";
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** Trimmed, without control characters; line breaks kept only where {@code multiline}. */
    private static String text(String value, boolean multiline) {
        if (value == null) {
            return "";
        }
        String normalized = value.replace("\r\n", "\n").replace('\r', '\n');
        if (!multiline) {
            normalized = normalized.replace('\n', ' ');
        }
        return CONTROL.matcher(normalized).replaceAll("").trim();
    }

    static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
