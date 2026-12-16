package com.open.spring.mvc.lessonfiles;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Which repositories, branches and files the Lesson Builder may read and save. The editor works only on
 * lesson notebooks and Markdown in a project's notebooks/ or docs/ folder, so a stored GitHub token can't
 * be used through this API to change anything else in a fork.
 */
public final class LessonFileRules {
    /** The repository every lesson fork comes from. */
    public static final String UPSTREAM = "Open-Coding-Society/pages";
    /** GitHub's contents API returns file text only up to 1 MB. */
    public static final int MAX_CONTENT_BYTES = 1_000_000;
    public static final int MAX_MESSAGE_LENGTH = 200;

    private static final Pattern REPO = Pattern.compile("[A-Za-z0-9_.-]{1,100}");
    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9._/-]{1,200}");
    private static final Pattern LESSON_PATH = Pattern.compile(
        "_projects/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+/(notebooks|docs)/[A-Za-z0-9_-][A-Za-z0-9_.-]{0,150}\\.(ipynb|md)");

    private LessonFileRules() {}

    public static boolean isLessonPath(String path) {
        return path != null && LESSON_PATH.matcher(path).matches() && !path.contains("..");
    }

    public static String repo(String repo) {
        String name = repo == null || repo.isBlank() ? "pages" : repo.trim();
        if (!REPO.matcher(name).matches() || name.equals(".") || name.equals("..")) {
            throw new LessonFileException(400, "LESSON_REPO_INVALID", "Enter the name of your fork, such as pages.");
        }
        return name;
    }

    public static String branch(String branch) {
        if (branch == null || !BRANCH.matcher(branch).matches() || branch.contains("..") || branch.startsWith("/")
                || branch.startsWith("-") || branch.endsWith("/") || branch.endsWith(".lock") || branch.contains("//")) {
            throw new LessonFileException(400, "LESSON_BRANCH_INVALID", "Choose a branch of your fork.");
        }
        return branch;
    }

    public static String path(String path) {
        if (!isLessonPath(path)) {
            throw new LessonFileException(400, "LESSON_PATH_INVALID",
                "Lessons are .ipynb or .md files in a project's notebooks/ or docs/ folder, such as "
                + "_projects/lessons/javascript/notebooks/2026-12-15-variables.ipynb.");
        }
        return path;
    }

    public static String content(String content) {
        if (content == null || content.isEmpty()) {
            throw new LessonFileException(400, "LESSON_CONTENT_INVALID", "The lesson is empty.");
        }
        if (content.getBytes(StandardCharsets.UTF_8).length > MAX_CONTENT_BYTES) {
            throw new LessonFileException(413, "LESSON_TOO_LARGE", "The lesson is over 1 MB. Clear cell outputs and try again.");
        }
        return content;
    }

    public static String message(String message) {
        String text = message == null ? "" : message.trim();
        if (text.isEmpty() || text.length() > MAX_MESSAGE_LENGTH) {
            throw new LessonFileException(400, "LESSON_MESSAGE_INVALID",
                "Write a commit message of at most " + MAX_MESSAGE_LENGTH + " characters.");
        }
        return text;
    }
}
