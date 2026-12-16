package com.open.spring.security.rbac;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Works out the fewest path rules, method by method, that give every request its level.
 *
 * <p>The paths of one method form a tree. A rule at a path covers what is under it until a deeper rule, so the question
 * at each path is whether to write a rule there and which. An open request is never given by a rule: it is written out
 * by itself, so that a new path can not become open by sitting under another.
 */
final class PathRules {

    private PathRules() {
    }

    private static final class Node {
        private final Map<String, Node> below = new TreeMap<>();
        private String level;
        private String path = "";
    }

    private record Rule(String path, String level) {
    }

    private record Answer(int cost, List<Rule> rules) {
    }

    /** For each method, the rules as path and level. {@code levels} holds "METHOD /path" with "anyone", "signed_in" or "roles:...". */
    static Map<String, Map<String, String>> fewest(Map<String, String> levels) {
        Map<String, Node> trees = new TreeMap<>();
        levels.forEach((request, level) -> {
            int space = request.indexOf(' ');
            Node node = trees.computeIfAbsent(request.substring(0, space), method -> new Node());
            for (String segment : PolicyFile.shape(request.substring(space + 1))) {
                String path = node.path + "/" + segment;
                node = node.below.computeIfAbsent(segment, key -> new Node());
                node.path = path;
            }
            if (node.level != null && !node.level.equals(level)) {
                throw new IllegalStateException(request + " shares its path with a request at another level: look at it by hand");
            }
            node.level = level;
        });

        Map<String, Map<String, String>> out = new TreeMap<>();
        trees.forEach((method, root) -> {
            Map<String, String> rules = new TreeMap<>();
            solve(root, null, true, new HashMap<>()).rules().forEach(rule -> rules.put(rule.path(), rule.level()));
            out.put(method, rules);
        });
        // A fixed path beside a variable one ("/update/user" beside "/update/{}") can fall to the variable's line,
        // whether that is a rule deeper than anything the tree put on its own line, or an open request. Such a
        // request gets a line of its own.
        levels.forEach((request, level) -> {
            int space = request.indexOf(' ');
            Map<String, String> rules = out.get(request.substring(0, space));
            if (!level.equals("anyone") && !level.equals(resolve(request, rules, levels))) {
                rules.put("/" + String.join("/", PolicyFile.shape(request.substring(space + 1))), level);
            }
        });
        return out;
    }

    /** What these rules and the open requests would give this request, read as the file is read. */
    private static String resolve(String request, Map<String, String> rules, Map<String, String> levels) {
        String method = request.substring(0, request.indexOf(' '));
        List<PolicyFile.Line> lines = new ArrayList<>();
        rules.forEach((path, level) -> lines.add(new PolicyFile.Line(path, method, PolicyFile.shape(path), true, level)));
        levels.forEach((other, level) -> {
            if (level.equals("anyone")) {
                int space = other.indexOf(' ');
                lines.add(new PolicyFile.Line(other, other.substring(0, space), PolicyFile.shape(other.substring(space + 1)), false, level));
            }
        });
        return new PolicyFile.Policy(Set.of(), lines).levelOf(request);
    }

    private static Answer solve(Node node, String inherited, boolean top, Map<Node, Map<String, Answer>> done) {
        Map<String, Answer> known = done.computeIfAbsent(node, key -> new HashMap<>());
        if (known.containsKey(inherited)) {
            return known.get(inherited);
        }
        Set<String> candidates = new LinkedHashSet<>();
        candidates.add(null);
        if (!top && !"anyone".equals(node.level)) {
            collect(node, candidates);
        }
        Answer best = null;
        for (String written : candidates) {
            String here = written != null ? written : inherited;
            if (node.level != null && !node.level.equals("anyone") && !node.level.equals(here)) {
                continue;
            }
            int cost = written != null ? 1 : 0;
            List<Rule> rules = new ArrayList<>();
            if (written != null) {
                rules.add(new Rule(node.path, written));
            }
            boolean possible = true;
            for (Node child : node.below.values()) {
                Answer answer = solve(child, here, false, done);
                if (answer == null) {
                    possible = false;
                    break;
                }
                cost += answer.cost();
                rules.addAll(answer.rules());
            }
            if (possible && (best == null || cost < best.cost())) {
                best = new Answer(cost, rules);
            }
        }
        known.put(inherited, best);
        return best;
    }

    private static void collect(Node node, Set<String> levels) {
        if (node.level != null && !node.level.equals("anyone")) {
            levels.add(node.level);
        }
        node.below.values().forEach(child -> collect(child, levels));
    }
}
