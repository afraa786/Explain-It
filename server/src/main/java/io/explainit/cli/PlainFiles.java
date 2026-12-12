package io.explainit.cli;

import io.explainit.qa.ProjectModules;
import io.explainit.util.FileScanResult;
import io.explainit.util.FileTraversal;
import io.explainit.util.FileTraversalPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The source files of a folder in any language, for what needs no symbol parser: names, layout,
 * sizes and import lines.
 */
final class PlainFiles {
    private static final Map<String, String> LANGUAGES = languages();
    private static final java.util.Set<String> PARSED = java.util.Set.of("java", "kt", "js", "jsx", "ts", "tsx", "py",
        "go", "cs", "rs", "mjs", "cjs");
    private static final Pattern IGNORED = Pattern.compile("(?i)(^|/)(\\.[^/]*|test|tests|__tests__|vendor|obj|Pods"
        + "|migrations)/|(Test|Tests)\\.(java|kt|cs|php)$|[._](test|spec)\\.[a-z]+$|(^|/)test_[^/]*\\.py$"
        + "|\\.min\\.(js|css)$|\\.d\\.ts$|\\.g\\.dart$|\\.generated\\.");
    private static final int MAX_FILES = 3000;
    private static final long MAX_BYTES = 1024 * 1024;

    private PlainFiles() { }

    private static final Pattern ASIDE = Pattern.compile("(^|/)(__fixtures__|__mocks__|__tests__|fixtures?|testdata"
        + "|test-data|tests?|spec|examples|samples|vendor|third_party|node_modules|generated)/|(Test|Tests)\\."
        + "(java|kt|cs|php)$|[._](test|spec)\\.[a-z]+$|(^|/)test_[^/]*\\.py$|\\.min\\.|\\.generated\\.|\\.g\\.dart$");

    /** A test, fixture, sample, vendored or generated file: it says nothing about what the project is built with. */
    static boolean aside(String path) {
        return ASIDE.matcher(path).find();
    }

    private static Map<String, String> languages() {
        Map<String, String> all = new LinkedHashMap<>(ProjectInventory.LANGUAGES);
        all.putAll(Map.of("h", "C/C++", "hpp", "C++", "cc", "C++", "cxx", "C++", "sh", "Shell", "ps1", "PowerShell",
            "sql", "SQL", "scala", "Scala", "lua", "Lua", "r", "R"));
        all.put("ipynb", "Jupyter notebook");
        return Map.copyOf(all);
    }

    private static String extension(String path) {
        return path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    static String language(String path) {
        return LANGUAGES.get(extension(path));
    }

    static boolean parsed(String path) {
        return PARSED.contains(extension(path));
    }

    /** Source files and notebooks, without tests, generated files and secrets. */
    static List<String> list(Path root) throws IOException {
        List<String> known = LISTED.get(root);
        if (known != null) return known;
        FileScanResult files = new FileTraversal(FileTraversalPolicy.defaults()).scan(root);
        List<String> found = new ArrayList<>();
        for (Path file : files.getFiles()) {
            String path = files.relativePath(file).replace('\\', '/');
            if (found.size() >= MAX_FILES || !path.contains(".") || language(path) == null || files.isSensitiveFile(file)
                || IGNORED.matcher(path).find() || !Files.isRegularFile(root.resolve(path), LinkOption.NOFOLLOW_LINKS)
                || ProjectModules.platformScaffold(root, path) || saved(root, path) || binary(root.resolve(path))) {
                continue;
            }
            found.add(path);
        }
        List<String> sorted = found.stream().sorted().toList();
        LISTED.put(root, sorted);
        return sorted;
    }

    private static final Map<Path, List<String>> LISTED = new java.util.concurrent.ConcurrentHashMap<>();

    /** The next question reads the folder again. */
    static void forget() {
        LISTED.clear();
    }

    /** Inside the assets folder a browser writes beside a saved page. */
    private static boolean saved(Path root, String path) {
        for (Path directory = root.resolve(path).getParent(); directory != null && !directory.equals(root);
            directory = directory.getParent()) {
            if (StaticSite.assets(directory)) return true;
        }
        return false;
    }

    /** An image or archive under a source file's name. */
    private static boolean binary(Path file) throws IOException {
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] start = stream.readNBytes(4000);
            if (start.length > 5 && new String(start, 0, 5, java.nio.charset.StandardCharsets.ISO_8859_1).equals("GIF89")) {
                return true;
            }
            for (byte value : start) if (value == 0) return true;
            return false;
        }
    }

    /** The first line of each other file that quotes this file's name: script tags, script loaders and the like. */
    static List<String> naming(Path root, String path) throws IOException {
        String file = path.substring(path.lastIndexOf('/') + 1);
        java.util.regex.Pattern quoted = java.util.regex.Pattern.compile(
            "[\"'/]" + java.util.regex.Pattern.quote(file) + "[\"'?]");
        List<String> found = new java.util.ArrayList<>();
        for (String other : list(root)) {
            if (other.equals(path) || !readable(root, other)) continue;
            List<String> lines = ProjectParts.lines(root.resolve(other));
            for (int i = 0; i < lines.size(); i++) {
                if (quoted.matcher(lines.get(i)).find()) {
                    found.add(CodeViews.cite(other, i + 1));
                    break;
                }
            }
        }
        return found;
    }

    static List<String> under(List<String> files, String part) {
        return part.isEmpty() ? files : files.stream().filter(path -> path.startsWith(part + "/")).toList();
    }

    /** Readable: not empty and not over the size limit, so that a line of it can be cited. */
    static boolean readable(Path root, String path) throws IOException {
        Path file = root.resolve(path);
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) > 0
            && Files.size(file) <= MAX_BYTES;
    }

    private static final Pattern ENTRY = Pattern.compile(
        "(?i)(.*/)?(main|index|app|server|cli|program|manage|run|__main__|application|\\w*application)\\.\\w+");

    /** Likely starting points first, then the files nearest the top, then the longest. */
    static List<String> important(Path root, List<String> files, int limit) throws IOException {
        List<String> usable = new ArrayList<>();
        for (String path : files) {
            if (readable(root, path) && !path.endsWith(".css")) usable.add(path);
        }
        Map<String, Long> sizes = new LinkedHashMap<>();
        for (String path : usable) sizes.put(path, Files.size(root.resolve(path)));
        return usable.stream().sorted(Comparator.comparing((String path) -> !ENTRY.matcher(path).matches())
            .thenComparingInt(path -> path.split("/").length).thenComparingLong(path -> -sizes.get(path)))
            .limit(limit).toList();
    }

    private static final Pattern IMPORT = Pattern.compile("^\\s*\"?\\s*(?:import\\s|from\\s+\\S+\\s+import\\b|require(?:_relative|_once)?\\b"
        + "|include(?:_once)?\\b|use\\s+[\\w\\\\:]+|#include\\b|using\\s+[\\w.]+;|library\\(|source\\()");

    /** Import lines as rows of text and citation. */
    static List<List<String>> imports(Path root, String path, int limit) throws IOException {
        List<List<String>> rows = new ArrayList<>();
        List<String> lines = ProjectParts.lines(root.resolve(path));
        for (int i = 0; i < lines.size() && rows.size() < limit; i++) {
            if (IMPORT.matcher(lines.get(i)).find()) {
                rows.add(List.of(ProjectParts.shorten(shown(path, lines.get(i)), 70), CodeViews.cite(path, i + 1)));
            }
        }
        return rows;
    }

    /** A line as a reader would see it; a notebook stores each line as a JSON string. */
    static String shown(String path, String line) {
        String value = line.strip();
        if (path.endsWith(".ipynb")) value = value.replaceAll("^\"|(?:\\\\n)?\",?$", "").replace("\\\"", "\"");
        return value.strip();
    }

    private static final Pattern HEADING = Pattern.compile("^\\s*\"#{1,3}\\s+(.{3,}?)(?:\\\\n)?\",?$");

    /** The headings of a notebook's text cells, each with its line. */
    static List<ProjectParts.Fact> headings(Path root, String path, int limit) throws IOException {
        List<ProjectParts.Fact> found = new ArrayList<>();
        List<String> lines = ProjectParts.lines(root.resolve(path));
        for (int i = 0; i < lines.size() && found.size() < limit; i++) {
            Matcher heading = HEADING.matcher(lines.get(i));
            if (heading.matches()) {
                found.add(new ProjectParts.Fact(ProjectParts.clean(heading.group(1), 80), CodeViews.cite(path, i + 1)));
            }
        }
        return found;
    }

    /** Says which languages here have no symbol parser, or null when all code is parsed. */
    static String notAnalyzed(List<String> files) {
        List<String> names = files.stream().filter(path -> !parsed(path) && !path.matches("(?i).*\\.(html|css|ipynb|sql)"))
            .map(PlainFiles::language).distinct().sorted().toList();
        boolean notebooks = files.stream().anyMatch(path -> path.endsWith(".ipynb"));
        if (names.isEmpty() && !notebooks) return null;
        String what = String.join(", ", names);
        if (notebooks) what = what.isEmpty() ? "notebook" : what + " and notebook";
        return "Not analyzed: functions and references in " + what + " files. What is said about them comes "
            + "from file names, folders, manifests and import lines.";
    }
}
