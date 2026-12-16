package com.open.spring.security.rbac;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Reads {@code permissions.json}, the file that says who may make each request, and refuses one that is unclear.
 *
 * <p>The file is short on purpose. {@code paths} gives, for a path and a method, the group that may make it, and that
 * covers every path under it until a deeper path says something else. A request anyone may make is never covered that
 * way: it is written out by itself in {@code free} (open on purpose) or {@code legacy_open} (open today, not decided).
 *
 * <p>For a request, the most specific line that matches decides: the longest path, and between two of one length, the
 * one with a fixed segment where the other has a variable. A request no line matches is one the file says nothing
 * about, which the check reports.
 */
final class PolicyFile {

    /** Where the file lives. Nothing reads it while the application runs: it is checked, not enforced. */
    static final String PATH = "src/main/resources/data/permissions.json";

    static final List<String> KEYS = List.of("role_names", "groups", "free", "legacy_open", "paths");
    static final List<String> METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE");
    /** The group every signed-in account belongs to, whatever its roles. It is not declared in "groups". */
    static final String SIGNED_IN = "signed_in";

    private static final Pattern REQUEST = Pattern.compile("^(GET|POST|PUT|DELETE|PATCH) /\\S*$");
    private static final Pattern ROLE_NAME = Pattern.compile("^ROLE_[A-Z_]+$");
    private static final Pattern GROUP_NAME = Pattern.compile("^[a-z][a-z0-9_]*$");

    /** One line of the file that can decide a request: the level it gives, and how a person would find it. */
    record Line(String name, String method, List<String> shape, boolean coversBelow, String level) {
    }

    record Policy(Set<String> roleNames, List<Line> lines) {
        /** The line that decides a request ("METHOD /path"), or null when the file says nothing about it. */
        Line lineFor(String request) {
            int space = request.indexOf(' ');
            String method = request.substring(0, space);
            List<String> asked = shape(request.substring(space + 1));
            Line best = null;
            for (Line line : lines) {
                if (line.method().equals(method) && matches(line, asked) && (best == null || moreSpecific(line.shape(), best.shape()))) {
                    best = line;
                }
            }
            return best;
        }

        /** The level the file gives a request, or null when it says nothing about it. */
        String levelOf(String request) {
            Line line = lineFor(request);
            return line == null ? null : line.level();
        }
    }

    private PolicyFile() {
    }

    /**
     * A path as its segments, every variable written "{}", so that two names for one variable are one path. A slash
     * inside a variable's own pattern does not split it, and a trailing slash stays: "/a/" is not "/a".
     */
    static List<String> shape(String path) {
        List<String> out = new ArrayList<>();
        StringBuilder segment = new StringBuilder();
        int depth = 0;
        for (int i = 1; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
            }
            if (c == '/' && depth == 0) {
                out.add(normal(segment.toString()));
                segment.setLength(0);
            } else {
                segment.append(c);
            }
        }
        out.add(normal(segment.toString()));
        return out;
    }

    private static String normal(String segment) {
        return segment.startsWith("{") ? "{}" : segment;
    }

    private static boolean matches(Line line, List<String> asked) {
        int length = line.shape().size();
        if (length > asked.size() || (!line.coversBelow() && length != asked.size())) {
            return false;
        }
        for (int i = 0; i < length; i++) {
            if (!line.shape().get(i).equals("{}") && !line.shape().get(i).equals(asked.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean moreSpecific(List<String> one, List<String> other) {
        if (one.size() != other.size()) {
            return one.size() > other.size();
        }
        for (int i = 0; i < one.size(); i++) {
            boolean fixed = !one.get(i).equals("{}");
            if (fixed != !other.get(i).equals("{}")) {
                return fixed;
            }
        }
        return false;
    }

    static Policy parse(String json) {
        ObjectMapper mapper = new ObjectMapper()
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        JsonNode root;
        try {
            root = mapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw refuse("not valid JSON: " + e.getOriginalMessage());
        }
        if (root == null || !root.isObject()) {
            throw refuse("the file must be one object");
        }
        for (Iterator<String> names = root.fieldNames(); names.hasNext(); ) {
            String name = names.next();
            if (!KEYS.contains(name)) {
                throw refuse("unknown key " + name + "; the keys are " + KEYS);
            }
        }
        for (String key : KEYS) {
            if (!root.has(key)) {
                throw refuse("the file needs the key " + key);
            }
        }
        for (String key : List.of("role_names", "free", "legacy_open")) {
            if (!root.get(key).isArray()) {
                throw refuse(key + " must be a list");
            }
        }
        for (String key : List.of("groups", "paths")) {
            if (!root.get(key).isObject()) {
                throw refuse(key + " must be an object");
            }
        }

        Set<String> roleNames = new TreeSet<>();
        for (JsonNode node : root.get("role_names")) {
            String name = text(node, "role_names");
            if (!ROLE_NAME.matcher(name).matches()) {
                throw refuse(name + " is not a role name");
            }
            if (!roleNames.add(name)) {
                throw refuse(name + " is declared twice");
            }
        }
        if (roleNames.isEmpty()) {
            throw refuse("role_names is empty");
        }

        Map<String, String> groups = groups(root.get("groups"), roleNames);

        List<Line> lines = new ArrayList<>();
        Set<String> taken = new LinkedHashSet<>();
        for (String request : requests(root.get("free"), "free")) {
            open(lines, taken, request, "free");
        }
        int number = 0;
        for (JsonNode group : root.get("legacy_open")) {
            String name = "legacy_open group " + (++number);
            only(group, name, "owner", "requests");
            if (!group.has("owner") || !group.get("owner").isTextual() || group.get("owner").asText().isBlank()) {
                throw refuse(name + " needs an owner");
            }
            List<String> requests = requests(group.get("requests"), name);
            if (requests.isEmpty()) {
                throw refuse(name + " lists no requests");
            }
            for (String request : requests) {
                open(lines, taken, request, "legacy_open");
            }
        }

        Set<String> used = new TreeSet<>();
        for (Iterator<Map.Entry<String, JsonNode>> paths = root.get("paths").properties().iterator(); paths.hasNext(); ) {
            Map.Entry<String, JsonNode> path = paths.next();
            String written = path.getKey();
            if (!written.startsWith("/") || written.chars().anyMatch(Character::isWhitespace)) {
                throw refuse("paths: \"" + written + "\" is not a path");
            }
            if (!path.getValue().isObject() || path.getValue().isEmpty()) {
                throw refuse(written + " needs at least one method");
            }
            for (Iterator<Map.Entry<String, JsonNode>> methods = path.getValue().properties().iterator(); methods.hasNext(); ) {
                Map.Entry<String, JsonNode> method = methods.next();
                if (!METHODS.contains(method.getKey())) {
                    throw refuse(written + ": " + method.getKey() + " is not a method; the methods are " + METHODS);
                }
                String group = text(method.getValue(), written);
                String level = group.equals(SIGNED_IN) ? SIGNED_IN : groups.get(group);
                if (level == null) {
                    throw refuse(written + " names the group " + group + ", which is not in groups. A request anyone may make is written in free");
                }
                used.add(group);
                String key = method.getKey() + " " + shape(written);
                if (!taken.add(key)) {
                    throw refuse(method.getKey() + " " + written + " is said twice");
                }
                // a rule for "/" covers "/" only: its one segment is empty, which no other path starts with
                lines.add(new Line("paths " + method.getKey() + " " + written, method.getKey(), shape(written), true, level));
            }
        }
        for (String group : groups.keySet()) {
            if (!used.contains(group)) {
                throw refuse("the group " + group + " is used by no path");
            }
        }
        return new Policy(roleNames, Collections.unmodifiableList(lines));
    }

    /** Each group's name with the level it stands for, "roles:ROLE_A,ROLE_B". */
    private static Map<String, String> groups(JsonNode node, Set<String> roleNames) {
        Map<String, String> groups = new LinkedHashMap<>();
        for (Iterator<Map.Entry<String, JsonNode>> fields = node.properties().iterator(); fields.hasNext(); ) {
            Map.Entry<String, JsonNode> field = fields.next();
            String name = field.getKey();
            if (!GROUP_NAME.matcher(name).matches() || name.equals(SIGNED_IN)) {
                throw refuse("\"" + name + "\" cannot be a group's name");
            }
            if (!field.getValue().isArray() || field.getValue().isEmpty()) {
                throw refuse("the group " + name + " needs a list of roles");
            }
            Set<String> roles = new TreeSet<>();
            for (JsonNode item : field.getValue()) {
                String role = text(item, name);
                if (!roleNames.contains(role)) {
                    throw refuse("the group " + name + " names " + role + ", which is not in role_names");
                }
                if (!roles.add(role)) {
                    throw refuse("the group " + name + " names " + role + " twice");
                }
            }
            String level = "roles:" + String.join(",", roles);
            if (groups.containsValue(level)) {
                throw refuse("the group " + name + " repeats the roles of another group: use that one");
            }
            groups.put(name, level);
        }
        return groups;
    }

    private static void open(List<Line> lines, Set<String> taken, String request, String list) {
        int space = request.indexOf(' ');
        String method = request.substring(0, space);
        List<String> shape = shape(request.substring(space + 1));
        if (!taken.add(method + " " + shape)) {
            throw refuse(request + " is written twice in free and legacy_open");
        }
        lines.add(new Line(list + " " + request, method, shape, false, "anyone"));
    }

    private static IllegalArgumentException refuse(String why) {
        return new IllegalArgumentException("permissions.json: " + why);
    }

    private static String text(JsonNode node, String where) {
        if (!node.isTextual()) {
            throw refuse(where + " holds something that is not a text: " + node);
        }
        return node.asText();
    }

    private static void only(JsonNode group, String name, String... keys) {
        if (!group.isObject()) {
            throw refuse(name + " must be an object");
        }
        for (Iterator<String> fields = group.fieldNames(); fields.hasNext(); ) {
            String field = fields.next();
            if (!List.of(keys).contains(field)) {
                throw refuse(name + " has an unknown key " + field);
            }
        }
    }

    private static List<String> requests(JsonNode node, String where) {
        if (node == null || !node.isArray()) {
            throw refuse(where + " needs a list of requests");
        }
        List<String> out = new ArrayList<>();
        for (JsonNode item : node) {
            String request = text(item, where);
            if (!REQUEST.matcher(request).matches()) {
                throw refuse(where + ": \"" + request + "\" is not \"METHOD /path\"");
            }
            out.add(request);
        }
        return out;
    }
}
