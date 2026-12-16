package com.open.spring.mvc.groups;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Which group chat belongs to each Capstone project, read from {@code data/capstone_groups.json}.
 *
 * <p>A project is known to Spring by its page's permalink ("/capstone/ocsvr/"), the key of a mentor's choices. Its
 * team's chat is the group named by the project page's {@code capstone_project.team_group} in the Pages repository.
 * Spring can't read that page, so the file carries the pairs. Two projects may name one group. A project with no
 * entry has no chat to add a mentor to, which {@link CapstoneMentorGroups} reports as a warning.
 *
 * <p>The file is read once at startup, and a file that is unclear stops the application, with a message that names
 * the entry, so a typo fails where it is seen.
 */
@Component
public class CapstoneGroupMap {

    /** Where the file is on the classpath. */
    public static final String RESOURCE = "data/capstone_groups.json";

    private static final Pattern PROJECT = Pattern.compile("/capstone/[a-z0-9-]+/");

    private final Map<String, String> groupByProject;

    @Autowired
    public CapstoneGroupMap() {
        this(readResource());
    }

    /** For tests: the file's text. */
    public CapstoneGroupMap(String json) {
        this.groupByProject = parse(json);
    }

    /** The name of the group chat of this project, or empty when the file has none for it. */
    public Optional<String> groupFor(String project) {
        return Optional.ofNullable(groupByProject.get(project));
    }

    /** Every project and its group, in the file's order. */
    public Map<String, String> all() {
        return groupByProject;
    }

    private static String readResource() {
        try (InputStream in = CapstoneGroupMap.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(RESOURCE + " is not on the classpath");
            }
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(RESOURCE + " could not be read: " + e.getMessage(), e);
        }
    }

    static Map<String, String> parse(String json) {
        JsonNode root;
        try {
            root = new ObjectMapper()
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .readTree(json);
        } catch (IOException e) {
            throw new IllegalStateException(RESOURCE + ": not valid JSON: " + e.getMessage());
        }
        if (root == null || !root.isObject()) {
            throw new IllegalStateException(RESOURCE + ": the file must be one object of project permalinks and group names");
        }
        Map<String, String> pairs = new LinkedHashMap<>();
        for (Iterator<Map.Entry<String, JsonNode>> fields = root.fields(); fields.hasNext(); ) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (!PROJECT.matcher(field.getKey()).matches()) {
                throw new IllegalStateException(RESOURCE + ": \"" + field.getKey() + "\" is not a project permalink like /capstone/example/");
            }
            if (!field.getValue().isTextual() || field.getValue().asText().isBlank()) {
                throw new IllegalStateException(RESOURCE + ": " + field.getKey() + " needs the name of its group as a text");
            }
            String name = field.getValue().asText();
            if (!name.equals(name.trim())) {
                throw new IllegalStateException(RESOURCE + ": " + field.getKey() + ": the group name has spaces around it");
            }
            pairs.put(field.getKey(), name);
        }
        return Collections.unmodifiableMap(pairs);
    }
}
