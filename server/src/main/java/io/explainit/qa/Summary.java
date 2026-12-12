package io.explainit.qa;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Plain sentences for the top of an answer. Each one restates a fact that has a file and line: a
 * word in a package or class name, a reference from one file to another, or a start file.
 */
public final class Summary {
    /** A word starting with the key, found in a folder or class name, suggests the area. */
    private static final Map<String, String> AREAS = new LinkedHashMap<>();

    static {
        String[][] areas = {{"index", "indexing"}, {"retriev", "retrieval"}, {"search", "search"},
            {"verif", "answer verification"}, {"grounded", "answer verification"}, {"answer", "question answering"},
            {"qa", "question answering"}, {"chat", "chat"}, {"discover", "project discovery"},
            {"analy", "code analysis"}, {"scan", "scanning"}, {"inference", "model inference"},
            {"ollama", "model inference"}, {"embedding", "embeddings"}, {"parser", "parsing"}, {"parse", "parsing"},
            {"command", "command-line commands"}, {"cli", "command-line commands"}, {"controller", "a web API"},
            {"route", "a web API"}, {"api", "a web API"}, {"auth", "sign-in and access control"},
            {"login", "sign-in and access control"}, {"security", "sign-in and access control"}, {"order", "orders"},
            {"cart", "a shopping cart"}, {"checkout", "checkout"}, {"payment", "payments"}, {"invoice", "invoicing"},
            {"price", "pricing"}, {"product", "products"}, {"catalog", "a product catalog"}, {"user", "users"},
            {"report", "reporting"}, {"database", "data storage"}, {"repository", "data storage"},
            {"store", "data storage"}, {"db", "data storage"}, {"component", "user interface"},
            {"page", "user interface"}, {"view", "user interface"}, {"upload", "file upload"},
            {"email", "email"}, {"notif", "notifications"}};
        for (String[] area : areas) AREAS.put(area[0], area[1]);
    }

    private Summary() { }

    /** Areas the names point to, then how the main files call each other. */
    public static List<String> overall(ProjectMap map) {
        List<ProjectMap.Source> core = map.core().stream().filter(source -> !source.methods().isEmpty()).toList();
        List<String> sentences = new ArrayList<>();
        if (core.isEmpty()) return sentences;
        Map<String, ProjectMap.Source> found = new LinkedHashMap<>();
        for (ProjectMap.Source source : core) {
            Set<String> words = words(source);
            AREAS.forEach((key, area) -> {
                boolean matches = words.stream().anyMatch(word -> key.length() <= 3 ? word.equals(key)
                    || word.equals(key + "s") : word.startsWith(key));
                if (matches) found.putIfAbsent(area, source);
            });
            if (found.size() >= 6) break;
        }
        if (found.isEmpty()) {
            sentences.add("What the code is for is unclear from its names; the most central file is "
                + core.get(0).type() + " " + cite(core.get(0)) + ".");
        } else {
            sentences.add("Judging by folder and class names, the code covers " + join(found.entrySet().stream()
                .limit(5).map(entry -> entry.getKey() + " (" + entry.getValue().type() + " " + cite(entry.getValue())
                    + ")").toList()) + ".");
        }
        sentences.addAll(flow(map, core.stream().limit(14).toList(), 2));
        return sentences;
    }

    /** Where code named after the words is, and which of those files call which. */
    public static List<String> about(ProjectMap map, List<ProjectMap.Source> matches, List<String> stems) {
        List<String> sentences = new ArrayList<>();
        sentences.add("Code named after \"" + String.join("\", \"", stems) + "\" is mainly in " + join(matches.stream()
            .limit(3).map(source -> source.type() + " " + cite(source)).toList()) + ".");
        sentences.addAll(flow(map, matches, 2));
        sentences.add("What happens inside those methods is unclear from names alone; start reading at "
            + cite(matches.get(0)) + ".");
        return sentences;
    }

    private static List<String> flow(ProjectMap map, List<ProjectMap.Source> files, int limit) {
        record Edge(ProjectMap.Source from, ProjectMap.Source to, int line) { }
        List<Edge> edges = new ArrayList<>();
        for (ProjectMap.Source from : files) {
            for (ProjectMap.Link use : from.uses()) {
                ProjectMap.Source to = map.source(use.target());
                if (files.contains(to)) edges.add(new Edge(from, to, use.line()));
            }
        }
        // Commands and controllers are where work enters, so their calls show the direction of the flow.
        edges.sort(Comparator.comparing((Edge edge) -> !(edge.from().command()
                || edge.from().type().endsWith("Controller")))
            .thenComparing(edge -> edge.from().directory().equals(edge.to().directory()))
            .thenComparingDouble(edge -> -map.score(edge.from()) - map.score(edge.to())));
        List<String> sentences = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (Edge edge : edges) {
            if (sentences.size() >= limit) break;
            if (!used.add(edge.from().path()) || !used.add(edge.to().path())) continue;
            sentences.add(edge.from().type() + " uses " + edge.to().type() + " ["
                + edge.from().path() + ":" + edge.line() + "-" + edge.line() + "].");
        }
        if (sentences.isEmpty() && files.size() > 1) {
            sentences.add("No direct references between these files were found, so the flow between them is unclear "
                + cite(files.get(0)) + ".");
        }
        return sentences;
    }

    private static Set<String> words(ProjectMap.Source source) {
        String text = source.directory() + " " + source.type();
        Set<String> words = new HashSet<>();
        for (String word : text.split("[^A-Za-z0-9]+|(?<=[a-z0-9])(?=[A-Z])")) {
            if (!word.isEmpty()) words.add(word.toLowerCase(Locale.ROOT));
        }
        return words;
    }

    private static String join(List<String> parts) {
        if (parts.size() < 2) return String.join("", parts);
        return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.get(parts.size() - 1);
    }

    private static String cite(ProjectMap.Source source) {
        return "[" + source.path() + ":" + source.typeLine() + "-" + source.typeLine() + "]";
    }
}
