package io.explainit.qa;

import io.explainit.util.FileScanResult;
import io.explainit.util.FileTraversal;
import io.explainit.util.FileTraversalPolicy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.ObjectMapper;

/**
 * Classes, method declarations, line ranges and file-to-file references of a folder, read from the
 * source files and cached in .explainit. Tests, dot-directories and build output are left out.
 */
public final class ProjectMap {
    private static final int FORMAT = 5;
    private static final int MAX_FILES = 3000;
    private static final long MAX_BYTES = 512 * 1024;
    private static final Pattern CODE = Pattern.compile(".*\\.(java|kt|js|jsx|ts|tsx|py|go|cs|rs)");
    private static final Pattern TOOLING = Pattern.compile("(?i)(^|/)(scripts?|tools|tooling|config|configs|examples?)/"
        + "|(^|/)[^/]*(config|setup)[^/]*$|(^|/)(build|version|gulpfile|gruntfile)\\.[a-z]+$|\\.d\\.ts$");
    private static final Pattern SERVICE_NAME = Pattern.compile(
        "(Service|Engine|Controller|Orchestrator|Processor|Manager|Handler|Pipeline)$");
    /** Support code and data carriers: widely referenced, but not where the logic is. */
    private static final Pattern SUPPORT_NAME = Pattern.compile("(?:Util|Utils|Helper|Helpers|Dto|DTO|Request|Response"
        + "|Result|Context|Exception|Error|Options|Policy|Properties|Constants|Types|Metadata|Snapshot)$");
    private static final Pattern SUPPORT_FOLDER = Pattern.compile(
        "(?i)(^|/)(util|utils|utility|helpers?|dto|dtos|models?|entity|entities|types|exceptions?|constants)(/|$)");
    private static final Pattern TYPE = Pattern.compile(
        "^\\s*(?:export\\s+(?:default\\s+)?)?(?:(?:public|private|protected|final|abstract|sealed|static)\\s+)*"
            + "(?:class|interface|record|enum|object|struct|trait)\\s+([A-Za-z_$][\\w$]*)");
    private static final Pattern PACKAGE = Pattern.compile("^\\s*(?:package|namespace)\\s+([\\w.]+)");
    /** Script-style functions, or "modifiers Type name(" at most one level indented. Calls do not match. */
    private static final Pattern METHOD = Pattern.compile(
        "^\\s*(?:export\\s+)?(?:default\\s+)?(?:async\\s+)?(?:pub\\s+)?(?:def|func|fun|fn|function)\\s+([A-Za-z_$][\\w$]*)"
            + "|^\\s*(?:export\\s+)?const\\s+([A-Za-z_$][\\w$]*)\\s*=\\s*(?:async\\s*)?(?:\\([^)]*\\)|[\\w$]+)\\s*=>\\s*\\{"
            + "|^(?: {0,4}|\\t)(?!(?:return|new|else|throw|case|if|for|while|switch|catch|synchronized|with|from|await|yield|assert|raise|print"
            + "|elif|and|or|not|del|global|lambda|in)\\b)"
            + "(?:(?:public|protected|private|static|final|synchronized|abstract|async|override|default)\\s+)*"
            + "(?:<[\\w$, ?]+>\\s+)?[\\w$<>\\[\\].,?]+(?:(?<=,) [\\w$<>\\[\\].?]+)*\\s+([A-Za-z_$][\\w$]*)\\s*\\([^=;]*$");
    private static final Pattern ACCESSOR = Pattern.compile("(get|set|is)[A-Z]\\w*|toString|hashCode|equals");
    private static final Pattern IMPORT = Pattern.compile("^\\s*(?:import\\s|from\\s+\\S+\\s+import\\b|using\\s)");
    private static final Pattern MODULE_PATH = Pattern.compile(
        "(?:\\bfrom\\s+|\\brequire\\(\\s*|\\bimport\\(\\s*|^\\s*import\\s+)['\"](\\.{1,2}/[^'\"]+)['\"]");
    private static final Pattern PYTHON_IMPORT = Pattern.compile("^\\s*(?:from\\s+\\.*([\\w.]+)\\s+import|import\\s+([\\w.]+))");
    private static final Pattern WORD = Pattern.compile("[A-Za-z_$][\\w$]*");

    public record Method(String name, int line, int length, boolean isPublic) { }

    /** A reference from one file of the folder to another, or an import of something outside it. */
    public record Link(String target, int line) { }

    public record Source(String path, String packageName, String type, int typeLine, int codeLines,
                         boolean command, boolean starter, List<Method> methods, List<Link> uses,
                         List<Link> imports) {
        public String directory() {
            return path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
        }
    }

    public record Stored(int format, String fingerprint, List<Source> sources) { }

    private final List<Source> sources;
    private final Map<String, Source> byPath = new HashMap<>();
    private final Map<String, List<Link>> usedBy = new HashMap<>();
    private final Map<String, Double> scores = new HashMap<>();

    private ProjectMap(List<Source> sources) {
        this.sources = sources;
        sources.forEach(source -> byPath.put(source.path(), source));
        for (Source source : sources) {
            for (Link use : source.uses()) {
                usedBy.computeIfAbsent(use.target(), key -> new ArrayList<>()).add(new Link(source.path(), use.line()));
            }
        }
        double users = Math.max(1, sources.stream().mapToInt(value -> usedBy(value.path()).size()).max().orElse(1));
        double size = Math.max(1, sources.stream().mapToInt(Source::codeLines).max().orElse(1));
        double methods = Math.max(1, sources.stream().mapToInt(value -> value.methods().size()).max().orElse(1));
        for (Source source : sources) {
            boolean leads = SERVICE_NAME.matcher(source.type()).find() || source.command();
            double score = usedBy(source.path()).size() / users + source.codeLines() / size
                + 0.5 * source.methods().size() / methods + (leads ? 0.8 : 0);
            if (!leads && (SUPPORT_NAME.matcher(source.type()).find()
                || SUPPORT_FOLDER.matcher(source.directory()).find())) score *= 0.25;
            // Data holders are referenced everywhere but contain no logic.
            scores.put(source.path(), source.methods().isEmpty() ? score * 0.3 : score);
        }
    }

    public List<Source> sources() {
        return sources;
    }

    public Source source(String path) {
        return byPath.get(path);
    }

    public List<Link> usedBy(String path) {
        return usedBy.getOrDefault(path, List.of());
    }

    public double score(Source source) {
        return scores.getOrDefault(source.path(), 0.0);
    }

    /** Files that carry the logic: no tooling and no small starter classes, best first. */
    public List<Source> core() {
        List<Source> core = sources.stream()
            .filter(source -> !TOOLING.matcher(source.path()).find() && !source.starter())
            .sorted(Comparator.comparingDouble((Source source) -> -score(source)).thenComparing(Source::path))
            .toList();
        // A folder that only has a starter class is still described from it.
        return core.isEmpty() ? sources : core;
    }

    public static ProjectMap load(Path folder) throws IOException {
        FileScanResult files = new FileTraversal(FileTraversalPolicy.defaults()).scan(folder);
        Map<String, Path> wanted = new TreeMap<>();
        StringBuilder stamps = new StringBuilder();
        for (Path file : files.getFiles()) {
            String path = files.relativePath(file).replace('\\', '/');
            Path actual = folder.resolve(path);
            if (wanted.size() >= MAX_FILES || files.isSensitiveFile(file) || !CODE.matcher(path).matches()
                || EvidenceFilter.excluded(path, "") || ProjectModules.platformScaffold(folder, path) || !Files.isRegularFile(actual, LinkOption.NOFOLLOW_LINKS)
                || Files.size(actual) > MAX_BYTES) continue;
            wanted.put(path, actual);
        }
        for (Map.Entry<String, Path> entry : wanted.entrySet()) {
            stamps.append(entry.getKey()).append('|').append(Files.size(entry.getValue())).append('|')
                .append(Files.getLastModifiedTime(entry.getValue()).toMillis()).append('\n');
        }
        String fingerprint = hash(stamps.toString());
        ObjectMapper mapper = new ObjectMapper();
        // Kept outside the folder, so asking about a project does not add files to it.
        Path directory = cacheDirectory(folder);
        Path cache = directory.resolve("project-map.json");
        if (Files.isRegularFile(cache, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Stored stored = mapper.readValue(Files.readString(cache), Stored.class);
                if (stored.format() == FORMAT && stored.fingerprint().equals(fingerprint)) {
                    return new ProjectMap(stored.sources());
                }
            } catch (tools.jackson.core.JacksonException e) {
                // A damaged cache is rebuilt.
            }
        }
        List<Source> sources = build(wanted);
        try {
            Files.createDirectories(directory);
            Files.writeString(cache, mapper.writeValueAsString(new Stored(FORMAT, fingerprint, sources)));
        } catch (IOException e) {
            // An unwritable cache only means the map is rebuilt next time.
        }
        return new ProjectMap(sources);
    }

    /** %LOCALAPPDATA%\explainit\<hash of the folder path>, or the user's home where that is unset. */
    public static Path cacheDirectory(Path folder) {
        String base = System.getProperty("explainit.map.cache");
        if (base == null) {
            String local = System.getenv("LOCALAPPDATA");
            base = local != null && !local.isBlank() ? Path.of(local, "explainit").toString()
                : Path.of(System.getProperty("user.home"), ".cache", "explainit").toString();
        }
        String path = folder.toAbsolutePath().normalize().toString();
        // Windows paths differ only in case when typed differently.
        if (java.io.File.separatorChar == '\\') path = path.toLowerCase(java.util.Locale.ROOT);
        return Path.of(base, hash(path).substring(0, 16));
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One parsed file before references are resolved, which needs every type name. */
    private record Parsed(Source source, List<String> lines, List<String> code) { }

    private static List<Source> build(Map<String, Path> wanted) throws IOException {
        List<Parsed> parsed = new ArrayList<>();
        for (Map.Entry<String, Path> entry : wanted.entrySet()) {
            List<String> lines = new String(Files.readAllBytes(entry.getValue()), StandardCharsets.UTF_8)
                .lines().toList();
            parsed.add(parse(entry.getKey(), lines));
        }
        Map<String, String> types = new HashMap<>();
        parsed.stream().filter(value -> value.source().path().matches(".*\\.(java|kt|cs)"))
            .forEach(value -> types.putIfAbsent(value.source().type(), value.source().path()));
        List<Source> result = new ArrayList<>();
        for (Parsed file : parsed) {
            Source source = file.source();
            Map<String, Integer> uses = new LinkedHashMap<>();
            List<Link> imports = new ArrayList<>();
            boolean javaLike = source.path().matches(".*\\.(java|kt|cs)");
            for (int i = 0; i < file.lines().size(); i++) {
                String line = file.lines().get(i);
                if (IMPORT.matcher(line).find()) {
                    imports.add(new Link(line.strip().replaceAll(";$", ""), i + 1));
                }
                if (javaLike) {
                    if (IMPORT.matcher(line).find()) continue;
                    Matcher word = WORD.matcher(file.code().get(i));
                    while (word.find()) {
                        String target = types.get(word.group());
                        if (target != null && !target.equals(source.path())) uses.putIfAbsent(target, i + 1);
                    }
                } else if (source.path().endsWith(".py")) {
                    for (String target : python(source.directory(), line, wanted)) {
                        if (!target.equals(source.path())) uses.putIfAbsent(target, i + 1);
                    }
                } else {
                    Matcher match = MODULE_PATH.matcher(line);
                    while (match.find()) {
                        String target = resolve(source.directory(), match.group(1), wanted.keySet());
                        if (target != null && !target.equals(source.path())) uses.putIfAbsent(target, i + 1);
                    }
                }
            }
            result.add(new Source(source.path(), source.packageName(), source.type(), source.typeLine(),
                source.codeLines(), source.command(), source.starter(), source.methods(),
                uses.entrySet().stream().map(value -> new Link(value.getKey(), value.getValue())).toList(), imports));
        }
        return result;
    }

    private static final Pattern PACKAGE_IMPORT = Pattern.compile("^\\s*from\\s+(\\.+)\\s+import\\s+\\(?([\\w, ]+)");

    /**
     * The local files a Python import line points to. A module is local when it sits where the
     * importing file would find it: its own folder or one above (or their "src"), or a package that
     * declares itself. An outside package that only shares a file's name matches nothing.
     */
    private static List<String> python(String directory, String line, Map<String, Path> wanted) {
        List<String> modules = new ArrayList<>();
        int up = 0;
        Matcher sibling = PACKAGE_IMPORT.matcher(line);
        Matcher match = PYTHON_IMPORT.matcher(line);
        if (sibling.find()) {
            up = sibling.group(1).length();
            for (String name : sibling.group(2).split(",")) modules.add(name.strip().split("\\s+")[0]);
        } else if (match.find()) {
            Matcher dots = Pattern.compile("^\\s*from\\s+(\\.+)").matcher(line);
            if (dots.find()) up = dots.group(1).length();
            modules.add((match.group(1) != null ? match.group(1) : match.group(2)).replace('.', '/'));
        }
        List<String> found = new ArrayList<>();
        for (String module : modules) {
            if (module.isEmpty()) continue;
            String target = null;
            String base = directory;
            for (int level = 1; level < up; level++) base = parent(base);
            while (target == null) {
                String prefix = base.isEmpty() ? "" : base + "/";
                for (String candidate : List.of(prefix + module + ".py", prefix + module + "/__init__.py",
                    prefix + "src/" + module + ".py", prefix + "src/" + module + "/__init__.py")) {
                    if (wanted.containsKey(candidate)) {
                        target = candidate;
                        break;
                    }
                }
                // A relative import says exactly where to look.
                if (base.isEmpty() || up > 0) break;
                base = parent(base);
            }
            if (target == null && up == 0) {
                target = wanted.keySet().stream().filter(path -> path.endsWith("/" + module + ".py")
                    && declaredPackage(wanted.get(path), module)).findFirst().orElse(null);
            }
            if (target != null) found.add(target);
        }
        return found;
    }

    private static String parent(String directory) {
        int slash = directory.lastIndexOf('/');
        return slash < 0 ? "" : directory.substring(0, slash);
    }

    private static boolean declaredPackage(Path file, String module) {
        Path root = file;
        for (int i = 0; i <= module.chars().filter(value -> value == '/').count(); i++) root = root.getParent();
        if (root != null && root.getFileName() != null && root.getFileName().toString().equals("src")) {
            root = root.getParent();
        }
        return root != null && (Files.isRegularFile(root.resolve("pyproject.toml"))
            || Files.isRegularFile(root.resolve("setup.py")));
    }

    private static String resolve(String directory, String module, Set<String> paths) {
        Path base = Path.of(directory.isEmpty() ? "." : directory).resolve(module).normalize();
        String path = base.toString().replace('\\', '/');
        String stem = path.replaceAll("\\.(js|jsx|ts|tsx|mjs|cjs)$", "");
        for (String candidate : List.of(path, stem + ".ts", stem + ".tsx", stem + ".js", stem + ".jsx",
            stem + "/index.ts", stem + "/index.js")) {
            if (paths.contains(candidate)) return candidate;
        }
        return null;
    }

    private static Parsed parse(String path, List<String> lines) {
        String file = path.substring(path.lastIndexOf('/') + 1).replaceAll("\\..*", "");
        String packageName = "";
        String type = file;
        int typeLine = 0;
        int codeLines = 0;
        boolean command = file.endsWith("Command") || file.endsWith("Cli");
        boolean starts = false;
        Map<String, Method> methods = new LinkedHashMap<>();
        List<String> code = new ArrayList<>(lines.size());
        boolean comment = false;
        boolean textBlock = false;
        boolean python = path.endsWith(".py");
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            // The line with comments and string contents removed, so names inside them do not count.
            StringBuilder bare = new StringBuilder();
            for (int c = 0; c < line.length(); c++) {
                if (comment) {
                    if (line.startsWith("*/", c)) {
                        comment = false;
                        c++;
                    }
                } else if (textBlock) {
                    if (line.startsWith("\"\"\"", c)) {
                        textBlock = false;
                        c += 2;
                    }
                } else if (line.startsWith("\"\"\"", c)) {
                    textBlock = true;
                    c += 2;
                } else if (line.charAt(c) == '"' || line.charAt(c) == '\'' || line.charAt(c) == '`') {
                    char quote = line.charAt(c);
                    for (c++; c < line.length() && line.charAt(c) != quote; c++) if (line.charAt(c) == '\\') c++;
                } else if (line.startsWith("//", c) || python && line.charAt(c) == '#') {
                    break;
                } else if (line.startsWith("/*", c)) {
                    comment = true;
                    c++;
                } else {
                    bare.append(line.charAt(c));
                }
            }
            String stripped = bare.toString().strip();
            code.add(bare.toString());
            if (stripped.isEmpty() || IMPORT.matcher(line).find()) continue;
            codeLines++;
            if (stripped.startsWith("@Command")) command = true;
            if (stripped.contains("static void main") || stripped.contains("@SpringBootApplication")
                || stripped.contains("createRoot(")) starts = true;
            Matcher match = PACKAGE.matcher(line);
            if (match.find()) packageName = match.group(1);
            match = TYPE.matcher(bare);
            if (match.find()) {
                // A private helper does not name the file it sits in.
                if (typeLine == 0 && !match.group(1).startsWith("_")) {
                    type = match.group(1);
                    typeLine = i + 1;
                }
                continue;
            }
            match = METHOD.matcher(bare);
            if (!match.find()) continue;
            String name = match.group(1) != null ? match.group(1)
                : match.group(2) != null ? match.group(2) : match.group(3);
            boolean constructor = path.matches(".*\\.(java|cs)") && (name.equals(type) || name.equals(file));
            if (constructor || ACCESSOR.matcher(name).matches()) continue;
            String header = line.strip();
            boolean visible = header.startsWith("public ") || header.startsWith("export ")
                || python && !name.startsWith("_");
            methods.putIfAbsent(name, new Method(name, i + 1, length(lines, i, python), visible));
        }
        return new Parsed(new Source(path, packageName, type, Math.max(1, typeLine), codeLines, command,
            starts && codeLines < 30, List.copyOf(methods.values()), List.of(), List.of()), lines, code);
    }

    /** Lines the declaration spans: to its closing brace, or for Python its indented block. */
    private static int length(List<String> lines, int start, boolean indented) {
        int depth = 0;
        boolean opened = false;
        int indent = lines.get(start).length() - lines.get(start).stripLeading().length();
        for (int i = start; i < lines.size(); i++) {
            if (indented) {
                String line = lines.get(i);
                if (i > start && !line.isBlank() && line.length() - line.stripLeading().length() <= indent) {
                    return i - start;
                }
                continue;
            }
            String code = lines.get(i).replaceAll("\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|//.*", "");
            for (char c : code.toCharArray()) {
                if (c == '{') {
                    depth++;
                    opened = true;
                } else if (c == '}') {
                    depth--;
                }
            }
            if (opened && depth <= 0 || !opened && code.strip().endsWith(";")) return i - start + 1;
        }
        return lines.size() - start;
    }
}
