package com.open.spring.mvc.assignments;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a submission's text into the form the similarity scan compares: comments, file headers and
 * extra whitespace removed, lowercase, one statement per line kept so a teacher can still read it.
 */
final class SimilarityText {

    /** The most normalized text kept per submission; longer work is cut so prompts stay bounded. */
    static final int MAX_CHARS = 60000;

    private static final Pattern BLOCK_COMMENT = Pattern.compile("(?s)/\\*.*?\\*/|<!--.*?-->");
    // "--- Main.java ---" and "--- code cell ---" are added by the text reader, the same for everyone.
    private static final Pattern FILE_HEADER = Pattern.compile("(?m)^--- .* ---$");
    // "//" after ":" or a quote is a URL or string, not a comment.
    private static final Pattern LINE_COMMENT = Pattern.compile("(?<![:\"'])//.*$");
    // "# note" at the start of a line or after a space; "#include" and "#fff" stay.
    private static final Pattern HASH_COMMENT = Pattern.compile("(^|\\s)#(\\s.*)?$");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}_]+|[^\\s\\p{L}\\p{N}_]");

    private SimilarityText() {
    }

    static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String text = BLOCK_COMMENT.matcher(raw).replaceAll(" ");
        text = FILE_HEADER.matcher(text).replaceAll("");
        StringBuilder out = new StringBuilder();
        for (String line : text.split("\\R")) {
            String kept = HASH_COMMENT.matcher(LINE_COMMENT.matcher(line).replaceAll("")).replaceAll("");
            kept = SPACES.matcher(kept).replaceAll(" ").trim();
            if (!kept.isEmpty()) {
                out.append(kept.toLowerCase(Locale.ROOT)).append('\n');
            }
        }
        String normalized = out.toString().trim();
        return normalized.length() > MAX_CHARS ? normalized.substring(0, MAX_CHARS) : normalized;
    }

    /** Words and single symbols, so "x=1" and "x = 1" give the same tokens. */
    static List<String> tokens(String normalized) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = TOKEN.matcher(normalized == null ? "" : normalized);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }
}
