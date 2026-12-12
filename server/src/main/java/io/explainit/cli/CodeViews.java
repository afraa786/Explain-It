package io.explainit.cli;

import io.explainit.qa.ProjectMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Rows for the code parts of an answer: who does what, and who uses whom. */
final class CodeViews {
    private static final int ROWS = 6;
    private static final int CLASSES = 3;
    /** A word of a class or folder name starting with a key gives the role; earlier entries win. */
    private static final String[][] ROLES = {
        {"Commands", "command", "cli"}, {"Discovery", "discover"}, {"Scanning", "scan", "analy"},
        {"Indexing", "index", "embedding", "chunk"}, {"Answers", "answer", "qa", "retriev", "search", "chat"},
        {"Dashboard", "dashboard", "controller", "web"}, {"Model", "inference", "ollama", "model"}, {"Parsing", "pars"},
        {"API", "route", "api"}, {"Services", "service"}, {"Data", "store", "repository", "database", "db"},
        {"UI", "component", "page", "view", "app"}};

    private CodeViews() { }

    /** One row per role: the role, its highest ranked classes and where the first one is declared. */
    static List<List<String>> keyParts(ProjectMap map) {
        List<ProjectMap.Source> core = map.core();
        // One-function data holders are noise, unless a small project has nothing else.
        int least = core.stream().anyMatch(source -> source.methods().size() > 1) ? 2 : 1;
        Map<String, List<ProjectMap.Source>> roles = new LinkedHashMap<>();
        // The core list is already ranked, so roles appear in the order of their best class.
        core.stream().filter(source -> source.command() || source.methods().size() >= least).forEach(source ->
            roles.computeIfAbsent(role(source), key -> new ArrayList<>()).add(source));
        List<String> names = new ArrayList<>(roles.keySet());
        // Named roles come before the leftovers.
        names.sort(Comparator.comparing((String name) -> name.equals("Other")));
        return names.stream().limit(ROWS).map(name -> {
            List<ProjectMap.Source> members = roles.get(name);
            String classes = members.stream().limit(CLASSES).map(ProjectMap.Source::type)
                .collect(Collectors.joining(", "));
            if (members.size() > CLASSES) classes += " (+" + (members.size() - CLASSES) + ")";
            return List.of(name, classes, cite(members.get(0).path(), members.get(0).typeLine()));
        }).toList();
    }

    static String role(ProjectMap.Source source) {
        if (source.command()) return "Commands";
        // Parsers that sit under an indexing folder are part of indexing.
        if (("/" + source.directory() + "/").contains("/indexing/")) return "Indexing";
        String folder = source.directory().substring(source.directory().lastIndexOf('/') + 1);
        // The class name says more than the folder it happens to sit in.
        for (String text : List.of(source.type(), folder)) {
            String[] words = text.split("[^A-Za-z0-9]+|(?<=[a-z0-9])(?=[A-Z])");
            for (String[] role : ROLES) {
                for (int k = 1; k < role.length; k++) {
                    for (String word : words) {
                        String lower = word.toLowerCase(Locale.ROOT);
                        if (role[k].length() <= 3 ? lower.equals(role[k]) || lower.equals(role[k] + "s")
                            : lower.startsWith(role[k])) return role[0];
                    }
                }
            }
        }
        return "Other";
    }

    /** "A -> B [n]" for references among the given files, those from commands and controllers first. */
    static List<List<String>> flow(ProjectMap map, List<ProjectMap.Source> files, int limit) {
        record Edge(ProjectMap.Source from, ProjectMap.Source to, int line) { }
        List<Edge> edges = new ArrayList<>();
        for (ProjectMap.Source from : files) {
            for (ProjectMap.Link use : from.uses()) {
                ProjectMap.Source to = map.source(use.target());
                if (files.contains(to)) edges.add(new Edge(from, to, use.line()));
            }
        }
        edges.sort(Comparator.comparing((Edge edge) -> !(edge.from().command()
                || edge.from().type().endsWith("Controller")))
            .thenComparing(edge -> edge.from().directory().equals(edge.to().directory()))
            .thenComparingDouble(edge -> -map.score(edge.from()) - map.score(edge.to())));
        Map<String, Integer> perFile = new HashMap<>();
        return edges.stream().filter(edge -> perFile.merge(edge.from().path(), 1, Integer::sum) <= 2).limit(limit)
            .map(edge -> List.of(edge.from().type(), "-> " + edge.to().type(), cite(edge.from().path(), edge.line())))
            .toList();
    }

    /** The files behind {@link #keyParts}: the ones named in its rows. */
    static List<ProjectMap.Source> named(ProjectMap map, List<List<String>> rows) {
        List<String> names = rows.stream().flatMap(row -> java.util.Arrays.stream(row.get(1)
            .replaceAll(" \\(\\+\\d+\\)$", "").split(", "))).toList();
        return map.core().stream().filter(source -> names.contains(source.type())).toList();
    }

    static String cite(String path, int line) {
        return "[" + path + ":" + line + "-" + line + "]";
    }
}
