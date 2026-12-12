package io.explainit.qa;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Words a {@link ProjectMap} as cited lines. A file's purpose is only ever its own name and its
 * method names; nothing is inferred beyond that.
 */
public final class MapAnswers {
    private static final int MODULES = 6;
    private static final int FILES_PER_MODULE = 3;
    private static final int METHODS = 4;
    private static final Set<String> STOP_WORDS = Set.of("what", "where", "does", "how", "this", "that", "these",
        "project", "projects", "code", "codebase", "repo", "app", "tool", "return", "returns", "use", "uses", "used",
        "work", "works", "done", "implemented", "handled", "are", "the", "can", "you", "show", "tell", "about",
        "find", "which", "when", "why", "file", "files", "class", "method", "function", "there", "any", "for",
        "and", "with", "from", "its", "our", "your", "get", "happen", "happens", "located", "written");

    private MapAnswers() { }

    /** Search stems for the words of a question that could name something in the code. */
    public static List<String> stems(String text) {
        Set<String> stems = new LinkedHashSet<>();
        for (String word : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (word.length() < 3 || STOP_WORDS.contains(word)) continue;
            String stem = word.replaceAll("(ication|ied|ies|ying|y)$", "").replaceAll("(ing|ation|ed|es|s|e)$", "");
            stems.add(stem.length() >= 3 ? stem : word);
        }
        return List.copyOf(stems);
    }

    /** The main modules with their most central files, how those connect, and the commands. */
    public static String core(ProjectMap map) {
        List<ProjectMap.Source> core = map.core();
        Map<String, List<ProjectMap.Source>> modules = new LinkedHashMap<>();
        // One-function data holders are noise, unless a small project has nothing else.
        int least = core.stream().anyMatch(source -> source.methods().size() > 1) ? 2 : 1;
        core.stream().filter(source -> source.methods().size() >= least).forEach(source ->
            modules.computeIfAbsent(source.directory(), key -> new ArrayList<>()).add(source));
        // A module matters as much as its few most central files.
        List<String> ranked = modules.keySet().stream().sorted(Comparator
                .comparingDouble((String key) -> -modules.get(key).stream().limit(FILES_PER_MODULE)
                    .mapToDouble(map::score).sum())
                .thenComparing(key -> key))
            .limit(MODULES).toList();
        StringBuilder text = new StringBuilder("Core pieces (ranked by references, size and naming):");
        List<ProjectMap.Source> shown = new ArrayList<>();
        for (String module : ranked) {
            text.append('\n').append(module.isEmpty() ? "." : module).append('/');
            modules.get(module).stream().limit(FILES_PER_MODULE).forEach(source -> {
                shown.add(source);
                text.append("\n  ").append(line(source, List.of()));
            });
        }
        if (shown.isEmpty()) return "Core pieces: unknown. No source file with functions was found.";
        text.append(connections(map, shown, 8));
        List<ProjectMap.Source> commands = map.sources().stream().filter(ProjectMap.Source::command)
            .sorted(Comparator.comparing(ProjectMap.Source::type)).toList();
        if (!commands.isEmpty()) {
            text.append("\nCommand classes:\n  ").append(String.join("\n  ", commands.stream()
                .map(source -> source.type() + " [" + cite(source.path(), source.typeLine()) + "]").toList()));
        }
        return text.toString();
    }

    /** Core files whose name, folder or method names contain the words, best first. */
    public static List<ProjectMap.Source> matching(ProjectMap map, List<String> stems) {
        Map<ProjectMap.Source, Double> matches = new LinkedHashMap<>();
        for (ProjectMap.Source source : map.core()) {
            String type = source.type().toLowerCase(Locale.ROOT);
            String directory = source.directory().toLowerCase(Locale.ROOT);
            String folder = directory.substring(directory.lastIndexOf('/') + 1);
            double score = 0;
            for (String stem : stems) {
                long methods = source.methods().stream()
                    .filter(method -> method.name().toLowerCase(Locale.ROOT).contains(stem)).count();
                if (type.contains(stem)) score += 3;
                if (folder.startsWith(stem)) score += 2;
                score += Math.min(methods, 3);
            }
            if (score > 0) matches.put(source, score + 2 * map.score(source));
        }
        return matches.keySet().stream()
            .sorted(Comparator.comparingDouble((ProjectMap.Source source) -> -matches.get(source))
                .thenComparing(ProjectMap.Source::path))
            .limit(6).toList();
    }

    /** Files and methods named after the words asked about, or null when nothing matches. */
    public static String about(ProjectMap map, List<String> stems) {
        List<ProjectMap.Source> shown = matching(map, stems);
        if (shown.isEmpty()) return null;
        StringBuilder text = new StringBuilder("Code named after \"").append(String.join("\", \"", stems))
            .append("\" (matched by file, folder and method names):");
        shown.forEach(source -> text.append("\n  ").append(line(source, stems)));
        return text.append(connections(map, shown, 8)).toString();
    }

    /** The file or class of that name, or null. */
    public static ProjectMap.Source find(ProjectMap map, String name) {
        String wanted = name.replace('\\', '/').toLowerCase(Locale.ROOT);
        return map.sources().stream().filter(value -> {
                String path = value.path().toLowerCase(Locale.ROOT);
                String file = path.substring(path.lastIndexOf('/') + 1);
                return path.equals(wanted) || path.endsWith("/" + wanted) || file.equals(wanted)
                    || file.startsWith(wanted + ".") || value.type().equalsIgnoreCase(wanted);
            })
            .min(Comparator.comparingInt((ProjectMap.Source value) -> value.path().length())).orElse(null);
    }

    /** Everything known about one file or class, or null when the folder has none by that name. */
    public static String explain(ProjectMap map, String name) {
        ProjectMap.Source source = find(map, name);
        if (source == null) return null;
        StringBuilder text = new StringBuilder(source.type()).append(" [")
            .append(cite(source.path(), source.typeLine())).append("], ").append(source.codeLines())
            .append(" lines of code");
        if (!source.packageName().isEmpty()) text.append(", package ").append(source.packageName());
        if (source.methods().isEmpty()) {
            text.append("\nDeclares: no functions found.");
        } else {
            text.append("\nDeclares:");
            source.methods().stream().limit(20).forEach(method -> text.append("\n  ").append(method.name())
                .append(method.isPublic() ? " (public) [" : " [").append(source.path()).append(':')
                .append(method.line()).append('-').append(method.line() + method.length() - 1).append(']'));
            if (source.methods().size() > 20) {
                text.append("\n  ").append(source.methods().size() - 20).append(" more not listed.");
            }
        }
        text.append("\nUses:");
        source.uses().stream().limit(12).forEach(use -> text.append("\n  ").append(map.source(use.target()).type())
            .append(" [").append(cite(source.path(), use.line())).append(']'));
        if (source.uses().isEmpty()) text.append(" no other file of this folder.");
        List<ProjectMap.Link> external = source.imports().stream()
            .filter(value -> source.uses().stream()
                .noneMatch(use -> value.target().contains(map.source(use.target()).type())))
            .limit(6).toList();
        if (!external.isEmpty()) {
            text.append("\nOther imports:");
            external.forEach(value -> text.append("\n  ").append(value.target()).append(" [")
                .append(cite(source.path(), value.line())).append(']'));
        }
        text.append("\nUsed by:");
        map.usedBy(source.path()).stream().limit(12).forEach(user -> text.append("\n  ")
            .append(map.source(user.target()).type()).append(" [").append(cite(user.target(), user.line())).append(']'));
        if (map.usedBy(source.path()).isEmpty()) text.append(" no other file found.");
        return text.toString();
    }

    /** Method names of a file, those containing the words first. */
    public static List<String> methodNames(ProjectMap.Source source, List<String> stems, int limit) {
        return ordered(source, stems).limit(limit).map(ProjectMap.Method::name).toList();
    }

    private static java.util.stream.Stream<ProjectMap.Method> ordered(ProjectMap.Source source, List<String> stems) {
        return source.methods().stream().sorted(Comparator
            .comparing((ProjectMap.Method method) -> stems.stream()
                .noneMatch(method.name().toLowerCase(Locale.ROOT)::contains))
            .thenComparing(method -> !method.isPublic())
            .thenComparingInt(method -> -method.length()));
    }

    /** "Name: method:line, method:line [path:line-line]" */
    private static String line(ProjectMap.Source source, List<String> stems) {
        List<ProjectMap.Method> methods = ordered(source, stems).limit(METHODS).toList();
        return source.type() + " [" + cite(source.path(), source.typeLine()) + "]"
            + (methods.isEmpty() ? "" : ": " + String.join(", ", methods.stream()
                .map(method -> method.name() + " (line " + method.line() + ")").toList()));
    }

    private static String connections(ProjectMap map, List<ProjectMap.Source> shown, int limit) {
        record Edge(ProjectMap.Source from, ProjectMap.Source to, int line) { }
        List<Edge> edges = new ArrayList<>();
        for (ProjectMap.Source from : shown) {
            for (ProjectMap.Link use : from.uses()) {
                ProjectMap.Source to = map.source(use.target());
                if (shown.contains(to)) edges.add(new Edge(from, to, use.line()));
            }
        }
        if (edges.isEmpty() && shown.size() < 2) return "";
        if (edges.isEmpty()) return "\nHow they connect: no direct references between these files were found.";
        // Links that cross modules say more about the design than links inside one.
        edges.sort(Comparator.comparing((Edge edge) -> edge.from().directory().equals(edge.to().directory()))
            .thenComparingDouble(edge -> -map.score(edge.from()) - map.score(edge.to())));
        StringBuilder text = new StringBuilder("\nHow they connect:");
        // No single file takes up the whole list.
        Map<String, Integer> perFile = new java.util.HashMap<>();
        edges.stream().filter(edge -> perFile.merge(edge.from().path(), 1, Integer::sum) <= 2).limit(limit).forEach(edge -> text.append("\n  ").append(edge.from().type()).append(" uses ")
            .append(edge.to().type()).append(" [").append(cite(edge.from().path(), edge.line())).append(']'));
        return text.toString();
    }

    private static String cite(String path, int line) {
        return path + ":" + line + "-" + line;
    }
}
