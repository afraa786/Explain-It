package io.explainit.cli;

import io.explainit.qa.MapAnswers;
import io.explainit.qa.ProjectMap;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What can be said of a part nobody described: what its manifest names, how its folders are called,
 * where it starts and which files hold most of it.
 */
final class PartProfile {
    private static final Pattern CONFIG = Pattern.compile("(?i)(^|/)([^/]*\\.config\\.[a-z]+|\\.?[a-z]*rc\\.[cm]?js"
        + "|setup\\.py|conftest\\.py|vite-env[^/]*|package-info\\.java|module-info\\.java)$");
    private static final Pattern ENTRY = Pattern.compile(
        "(?i)(.*/)?(main|index|app|server|cli|program|__main__|manage|\\w*application)\\.\\w+");
    private static final Map<String, String> FOLDERS = new LinkedHashMap<>();
    static {
        String[][] meanings = {{"pages", "screens"}, {"screens", "screens"}, {"routes", "URL routes"},
            {"components", "UI pieces"}, {"services", "the work behind the screens"}, {"api", "API code"},
            {"controllers", "request handlers"}, {"models", "data shapes"}, {"views", "views"},
            {"hooks", "shared UI logic"}, {"store", "app state"}, {"utils", "helpers"}};
        for (String[] meaning : meanings) FOLDERS.put(meaning[0], meaning[1]);
    }

    private PartProfile() { }

    /** Hand-written source of a part: no tests, fixtures, configuration, markup or generated files. */
    static List<String> sources(Path root, String part, List<String> parts) throws IOException {
        List<String> found = new ArrayList<>();
        for (String path : PlainFiles.under(PlainFiles.list(root), part)) {
            if (PlainFiles.aside(path) || CONFIG.matcher(path).find()
                || path.matches("(?i).*\\.(css|scss|html?|ipynb|sql|json|ya?ml)") || !PlainFiles.readable(root, path)
                || part.isEmpty() && parts.stream().anyMatch(other -> path.startsWith(other + "/"))) continue;
            found.add(path);
        }
        return found;
    }

    private static int codeLines(Path file) throws IOException {
        return (int) ProjectParts.lines(file).stream().map(String::strip)
            .filter(line -> !line.isEmpty() && !line.matches("(//|#|\\*|/\\*).*|[{}()\\[\\];,]+")).count();
    }

    private static String entry(Path root, String part, List<ProjectMap.Source> code, List<String> sources)
        throws IOException {
        for (ProjectParts.Fact start : ProjectParts.starts(root, part, code)) {
            String path = ProjectParts.prefix(part) + start.text().substring(0, start.text().indexOf(':'));
            if (sources.contains(path)) return path;
        }
        return sources.stream().filter(path -> ENTRY.matcher(path).matches())
            .min(Comparator.comparingInt((String path) -> path.split("/").length).thenComparing(path -> path))
            .orElse(null);
    }

    /** The entry file, then the three that weigh most: size, references from other files and folder role. */
    static List<ProjectParts.Fact> keyFiles(Path root, ProjectMap map, String part, List<String> parts)
        throws IOException {
        List<String> sources = sources(root, part, parts);
        String entry = entry(root, part, ProjectParts.files(map, part, parts), sources);
        Map<String, Integer> sizes = new LinkedHashMap<>();
        Map<String, Integer> weights = new LinkedHashMap<>();
        for (String path : sources) {
            int lines = codeLines(root.resolve(path));
            sizes.put(path, lines);
            boolean roled = path.matches("(?i)(.*/)?(pages|routes|services|api|controllers|models|views|screens)/.*");
            weights.put(path, lines + 25 * map.usedBy(path).size() + (roled ? 15 : 0));
        }
        List<String> chosen = new ArrayList<>();
        if (entry != null) chosen.add(entry);
        sources.stream().filter(path -> !path.equals(entry))
            .sorted(Comparator.comparingInt((String path) -> -weights.get(path)).thenComparing(path -> path))
            .limit(3).forEach(chosen::add);
        List<ProjectParts.Fact> found = new ArrayList<>();
        for (String path : chosen) {
            ProjectMap.Source source = map.source(path);
            List<String> names = source == null ? List.of() : MapAnswers.methodNames(source, List.of(), 3);
            String what = path.equals(entry) ? "starts it"
                : names.isEmpty() ? sizes.get(path) + " lines" : String.join(", ", names);
            int line = source == null || source.methods().isEmpty() ? 1
                : source.typeLine() > 1 ? source.typeLine() : source.methods().get(0).line();
            found.add(new ProjectParts.Fact(path.substring(path.lastIndexOf('/') + 1) + " (" + what + ")",
                CodeViews.cite(path, line)));
        }
        return found;
    }

    /** Sentences that stand in for a description; never empty while the part holds any source. */
    static List<String> facts(Path root, ProjectMap map, String part, List<String> parts) throws IOException {
        List<String> said = new ArrayList<>();
        String prefix = ProjectParts.prefix(part);
        List<String> json = ProjectParts.lines(root.resolve(part).resolve("package.json"));
        for (int i = 0; i < json.size(); i++) {
            Matcher name = Pattern.compile("^ {0,4}\"name\"\\s*:\\s*\"([^\"]+)\"").matcher(json.get(i));
            if (name.find()) {
                said.add("Its package.json names it " + name.group(1) + " " + CodeViews.cite(prefix + "package.json", i + 1)
                    + ".");
                break;
            }
        }
        List<String> scripts = new ArrayList<>();
        int scriptsAt = block(json, "scripts", "^\\s*\"([^\"]+)\"\\s*:", scripts);
        if (!scripts.isEmpty()) {
            said.add("Scripts: " + some(scripts, 4) + " " + CodeViews.cite(prefix + "package.json", scriptsAt) + ".");
        }
        String depends = dependencies(root, part);
        if (depends != null) said.add(depends);
        List<String> sources = sources(root, part, parts);
        List<String> folders = new ArrayList<>();
        for (var folder : FOLDERS.entrySet()) {
            sources.stream().filter(path -> ("/" + path).contains("/" + folder.getKey() + "/")).findFirst()
                .ifPresent(path -> folders.add(folder.getKey() + " (" + folder.getValue() + ") "
                    + CodeViews.cite(path, 1)));
        }
        if (!folders.isEmpty()) {
            said.add("Folders: " + String.join(", ", folders.stream().limit(5).toList()) + ".");
        }
        String entry = entry(root, part, ProjectParts.files(map, part, parts), sources);
        if (entry != null) said.add("It starts at " + entry + " " + CodeViews.cite(entry, 1) + ".");
        if (said.isEmpty() && !sources.isEmpty()) {
            said.add("It holds " + sources.size() + " source file" + (sources.size() == 1 ? "" : "s") + " "
                + CodeViews.cite(sources.get(0), 1) + ".");
        }
        return said;
    }

    private static String some(List<String> names, int limit) {
        return String.join(", ", names.stream().limit(limit).toList())
            + (names.size() > limit ? " (+" + (names.size() - limit) + " more)" : "");
    }

    /** Collects what the pattern finds inside a named JSON object; returns the line it opens on. */
    private static int block(List<String> lines, String name, String entry, List<String> found) {
        Pattern wanted = Pattern.compile(entry);
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).matches("\\s*\"" + name + "\"\\s*:\\s*\\{.*")) continue;
            for (int j = i + 1; j < lines.size() && !lines.get(j).strip().startsWith("}"); j++) {
                Matcher match = wanted.matcher(lines.get(j));
                if (match.find()) found.add(match.group(1));
            }
            return i + 1;
        }
        return 0;
    }

    private static final String[][] DECLARES = {{"requirements.txt", "^\\s*([A-Za-z][\\w.-]*)"},
        {"pyproject.toml", "^\\s*[\"']([A-Za-z][\\w.-]*)(?:\\[[^\\]]*\\])?\\s*(?:[<>=~!;][^\"']*)?[\"'],?$"},
        {"go.mod", "^\\s*(?:require\\s+)?([\\w-]+\\.[a-z]+/[\\w./-]+)\\s+v"},
        {"Gemfile", "^\\s*gem\\s+['\"]([\\w-]+)['\"]"},
        {"pom.xml", "<artifactId>([\\w.-]+)</artifactId>"},
        {"Cargo.toml", "^([\\w-]+)\\s*=\\s*[\"{]"}};

    private static String dependencies(Path root, String part) throws IOException {
        String prefix = ProjectParts.prefix(part);
        List<String> names = new ArrayList<>();
        List<String> json = ProjectParts.lines(root.resolve(part).resolve("package.json"));
        int at = block(json, "dependencies", "^\\s*\"([^\"]+)\"\\s*:", names);
        String file = "package.json";
        for (int rule = 0; names.isEmpty() && rule < DECLARES.length; rule++) {
            file = DECLARES[rule][0];
            if (!Files.isRegularFile(root.resolve(part).resolve(file))) continue;
            List<String> lines = ProjectParts.lines(root.resolve(part).resolve(file));
            Pattern wanted = Pattern.compile(DECLARES[rule][1]);
            boolean inside = !file.equals("pom.xml") && !file.equals("Cargo.toml");
            for (int i = 0; i < lines.size(); i++) {
                if (file.equals("pom.xml") && lines.get(i).contains("<dependencies>")) inside = true;
                if (file.equals("Cargo.toml") && lines.get(i).startsWith("[")) {
                    inside = lines.get(i).startsWith("[dependencies");
                }
                Matcher match = wanted.matcher(lines.get(i));
                if (!inside || !match.find()) continue;
                if (names.isEmpty()) at = i + 1;
                names.add(match.group(1));
            }
        }
        return names.isEmpty() ? null : "Main dependencies: " + some(names, 5) + " " + CodeViews.cite(prefix + file,
            Math.max(1, at)) + ".";
    }
}
