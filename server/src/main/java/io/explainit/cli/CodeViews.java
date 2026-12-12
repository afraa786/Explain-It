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
        {"Commands", "command", "cli"}, {"Web API", "controller", "route", "api", "web", "handler", "endpoint"},
        {"Services", "service"}, {"Data", "entit", "repositor", "store", "database", "db", "schema", "dao"},
        {"UI", "component", "page", "view", "screen", "widget", "ui"}, {"Parsing", "pars"},
        {"Background work", "job", "worker", "task", "queue"}, {"Utilities", "util", "helper"}, {"Config", "config"}};

    private CodeViews() { }

    /** A role and its files, best ranked first. */
    record Group(String role, List<ProjectMap.Source> files) { }

    /**
     * Groups of at least two files. A smaller group joins the group it is most connected to and is
     * left out when it is connected to none. Files whose names say nothing are never a role of
     * their own.
     */
    static List<Group> groups(ProjectMap map) {
        return groups(map, map.core());
    }

    private static final String STARTS = "Start";
    private static final Map<String, String> PHRASES = Map.of(STARTS, "starts the program", "Commands", "takes commands",
        "Web API", "handles requests", "Services", "does the work", "Data", "stores and shapes data", "UI",
        "shows the screens", "Parsing", "reads and parses input", "Background work", "runs background jobs",
        "Utilities", "shared helpers", "Config", "holds settings");

    static List<Group> groups(ProjectMap map, List<ProjectMap.Source> core) {
        // One-function data holders are noise, unless a small project has nothing else.
        int least = core.stream().anyMatch(source -> source.methods().size() > 1) ? 2 : 1;
        Map<String, List<ProjectMap.Source>> roles = new LinkedHashMap<>();
        // The core list is already ranked, so roles appear in the order of their best class.
        core.stream().filter(source -> source.command() || source.methods().size() >= least).forEach(source ->
            roles.computeIfAbsent(role(source), key -> new ArrayList<>()).add(source));
        List<ProjectMap.Source> unnamed = roles.containsKey("") ? roles.remove("") : new ArrayList<>();
        List<Group> groups = new ArrayList<>();
        roles.forEach((name, files) -> groups.add(new Group(name, new ArrayList<>(files))));
        // A file with no role of its own goes where the file it works with is.
        for (ProjectMap.Source source : unnamed) {
            Group near = nearest(map, List.of(source), groups, null);
            if (near != null) near.files().add(source);
        }
        // Smallest and lowest ranked first, so a pair of single files ends up under the better one.
        for (int i = groups.size() - 1; i >= 0; i--) {
            if (groups.get(i).files().size() >= 2) continue;
            Group small = groups.get(i);
            Group near = nearest(map, small.files(), groups, small);
            groups.remove(i);
            if (near != null) near.files().addAll(small.files());
        }
        groups.removeIf(group -> group.files().size() < 2);
        // Where no name gives a role, the folders the files sit in still say how they are divided.
        if (groups.isEmpty()) {
            Map<String, List<ProjectMap.Source>> folders = new LinkedHashMap<>();
            core.forEach(source -> {
                String folder = source.directory().substring(source.directory().lastIndexOf('/') + 1);
                if (!folder.isEmpty() && !folder.matches("src|lib|app|main|java")) {
                    folders.computeIfAbsent(folder, key -> new ArrayList<>()).add(source);
                }
            });
            if (folders.size() > 1) {
                folders.forEach((name, files) -> {
                    if (files.size() >= 2) groups.add(new Group(name, files));
                });
            }
        }
        // Where it starts leads, then the order of each group's best file.
        groups.sort(Comparator.comparing((Group group) -> group.files().stream().noneMatch(ProjectMap.Source::starter))
            .thenComparingInt(group -> core.indexOf(group.files().get(0))));
        return groups.stream().limit(ROWS).toList();
    }

    private static Group nearest(ProjectMap map, List<ProjectMap.Source> files, List<Group> groups, Group self) {
        Group best = null;
        long most = 0;
        for (Group group : groups) {
            if (group == self) continue;
            long links = files.stream().mapToLong(file -> group.files().stream()
                .filter(other -> linked(file, other)).count()).sum();
            if (links > most) {
                most = links;
                best = group;
            }
        }
        return best;
    }

    private static boolean linked(ProjectMap.Source first, ProjectMap.Source second) {
        return first.uses().stream().anyMatch(use -> use.target().equals(second.path()))
            || second.uses().stream().anyMatch(use -> use.target().equals(first.path()));
    }

    /** One row per group: what it does, at most three names and where the first one is declared. */
    static List<List<String>> keyParts(ProjectMap map) {
        return keyParts(map, map.core());
    }

    static List<List<String>> keyParts(ProjectMap map, List<ProjectMap.Source> core) {
        List<Group> groups = new ArrayList<>(groups(map, core));
        // A starting file that is in no group still comes first.
        core.stream().filter(source -> source.starter()
                && groups.stream().noneMatch(group -> group.files().contains(source))).findFirst()
            .ifPresent(source -> groups.add(0, new Group(STARTS, List.of(source))));
        return groups.stream().limit(ROWS).map(group -> {
            String names = group.files().stream().limit(CLASSES).map(ProjectMap.Source::type)
                .collect(Collectors.joining(", "));
            if (group.files().size() > CLASSES) names += " (+" + (group.files().size() - CLASSES) + " more)";
            ProjectMap.Source first = group.files().get(0);
            String phrase = PHRASES.getOrDefault(group.role(), "works on " + group.role());
            return List.of(phrase + ":", names, cite(first.path(), first.typeLine()));
        }).toList();
    }

    /** The role the folder and file names give, or an empty string when they give none. */
    static String role(ProjectMap.Source source) {
        if (source.command()) return "Commands";
        String folder = source.directory().substring(source.directory().lastIndexOf('/') + 1);
        if (folder.equalsIgnoreCase("models") || folder.equalsIgnoreCase("model")) return "Data";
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
        return "";
    }

    /** Names that say nothing about what a file is for. */
    private static final java.util.Set<String> VAGUE = java.util.Set.of("call", "run", "main", "apply", "accept",
        "handle", "execute", "init", "setup", "process", "default");

    /** "Role: Class exposes a, b, c [cite]" from declared names only. */
    static String purpose(ProjectMap.Source source, String role) {
        List<ProjectMap.Method> methods = source.methods().stream()
            .filter(method -> !VAGUE.contains(method.name()) && !method.name().equalsIgnoreCase(source.type()))
            .sorted(Comparator.comparing((ProjectMap.Method method) -> !method.isPublic())
                .thenComparingInt(ProjectMap.Method::line))
            .limit(3).toList();
        String what = methods.isEmpty() ? source.type() + ", purpose unclear from names"
            : source.type() + (methods.get(0).isPublic() ? " exposes " : " declares ")
                + methods.stream().map(ProjectMap.Method::name).collect(Collectors.joining(", "));
        return (role.isEmpty() ? "" : role + ": ") + what + " " + cite(source.path(), source.typeLine()) + ".";
    }

    /** Carriers of data and settings; a flow that ends in one says nothing about what happens. */
    private static final java.util.regex.Pattern CARRIER = java.util.regex.Pattern.compile(
        "(Context|Result|Exception|Error|Options|Policy|Properties|Metadata|Snapshot|Request|Response|Dto|DTO)$"
        + "|^(?i:log|logger|logging)$");

    /** "A -> B -> C" through the most connected files, or one link, or null when nothing is linked. */
    static String chain(ProjectMap map, List<ProjectMap.Source> all) {
        List<ProjectMap.Source> files = all.stream().filter(file -> !CARRIER.matcher(file.type()).find()).toList();
        java.util.function.ToIntFunction<ProjectMap.Source> degree = file ->
            (int) files.stream().filter(other -> other != file && linked(file, other)).count();
        List<ProjectMap.Source> best = List.of();
        String bestText = null;
        int bestScore = -1;
        for (ProjectMap.Source first : files) {
            for (ProjectMap.Link one : first.uses()) {
                ProjectMap.Source second = map.source(one.target());
                if (second == first || !files.contains(second)) continue;
                List<ProjectMap.Source> path = List.of(first, second);
                String text = first.type() + " -> " + second.type() + " " + cite(first.path(), one.line());
                // Commands and controllers are where work enters.
                int score = degree.applyAsInt(first) + degree.applyAsInt(second)
                    + (first.command() || first.type().endsWith("Controller") ? 1000 : 0);
                if (best.size() < 3 && score > bestScore) {
                    best = path;
                    bestText = text;
                    bestScore = score;
                }
                for (ProjectMap.Link two : second.uses()) {
                    ProjectMap.Source third = map.source(two.target());
                    if (third == first || third == second || !files.contains(third)) continue;
                    int longer = score + degree.applyAsInt(third);
                    if (best.size() < 3 || longer > bestScore) {
                        best = List.of(first, second, third);
                        bestText = text + " -> " + third.type() + " " + cite(second.path(), two.line());
                        bestScore = longer;
                    }
                }
            }
        }
        return bestText;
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
        java.util.Set<String> pairs = new java.util.HashSet<>();
        return edges.stream().filter(edge -> pairs.add(edge.from().type() + ">" + edge.to().type())
                && perFile.merge(edge.from().path(), 1, Integer::sum) <= 2).limit(limit)
            .map(edge -> List.of(edge.from().type(), "-> " + edge.to().type(), cite(edge.from().path(), edge.line())))
            .toList();
    }

    /** The files behind {@link #keyParts}: the ones named in its rows. */
    static List<ProjectMap.Source> named(ProjectMap map, List<List<String>> rows) {
        List<String> names = rows.stream().flatMap(row -> java.util.Arrays.stream(row.get(1)
            .replaceAll(" \\(\\+\\d+ more\\)$", "").split(", "))).toList();
        return map.core().stream().filter(source -> names.contains(source.type())).toList();
    }

    static String cite(String path, int line) {
        return "[" + path + ":" + line + "-" + line + "]";
    }
}
