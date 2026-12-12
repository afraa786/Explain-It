package io.explainit.cli;

import io.explainit.discovery.ProjectRootFinder;
import io.explainit.qa.ProjectFactsAnswerer;
import io.explainit.qa.ProjectMap;
import io.explainit.qa.ProjectModules;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The parts of a folder, and what the files of each say about it. Every item carries its line. */
final class ProjectParts {
    private static final long MAX_BYTES = 1024 * 1024;
    private static final List<String> MANIFESTS = List.of("package.json", "pom.xml", "build.gradle",
        "build.gradle.kts", "requirements.txt", "pyproject.toml", "setup.py", "Pipfile", "go.mod", "Cargo.toml",
        "composer.json", "Gemfile", "pubspec.yaml", "CMakeLists.txt", "Makefile", "manifest.json");

    /** A text and the line that shows it, written "[path:line-line]". */
    record Fact(String text, String cite) { }

    private ProjectParts() { }

    static List<String> lines(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_BYTES) return List.of();
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).replace("\uFEFF", "").lines().toList();
    }

    static boolean hasManifest(Path directory) {
        return manifest(directory) != null;
    }

    /** The build manifest of a folder by name, including .NET project files; null when it has none. */
    static String manifest(Path directory) {
        for (String name : MANIFESTS) {
            if (Files.isRegularFile(directory.resolve(name))) return name;
        }
        try (var entries = Files.list(directory)) {
            return entries.map(path -> path.getFileName().toString())
                .filter(name -> name.endsWith(".csproj") || name.endsWith(".sln")).sorted().findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /** Folder names that are a layer of one project, never a project of their own. */
    private static final Set<String> STRUCTURE = Set.of("src", "lib", "include", "scripts", "docs", "doc", "test",
        "tests", "examples", "public", "static", "assets", "resources");

    /** Folders with their own build manifest, and top-level folders that hold code without one. */
    static List<String> find(Path root, ProjectMap map) throws IOException {
        Set<String> parts = new LinkedHashSet<>();
        for (String module : ProjectModules.find(root)) if (!module.isEmpty()) parts.add(module);
        for (String file : PlainFiles.list(root)) {
            int slash = file.indexOf('/');
            if (slash < 0) continue;
            String top = file.substring(0, slash);
            if (top.startsWith(".") || STRUCTURE.contains(top.toLowerCase(Locale.ROOT))
                || ProjectRootFinder.SKIPPED_NAMES.contains(top.toLowerCase(Locale.ROOT))) continue;
            if (parts.stream().noneMatch(part -> part.equals(top) || part.startsWith(top + "/"))) parts.add(top);
        }
        return parts.stream().sorted().toList();
    }

    /** True for a folder that only holds other projects. */
    static boolean several(Path root, List<String> parts) {
        return !hasManifest(root) && parts.size() >= 2;
    }

    // ---- descriptions ----

    /** Text a project generator wrote; it says nothing about this project. */
    private static final Pattern BOILERPLATE = Pattern.compile("(?i)create-next-app|This template provides a minimal setup"
        + "|Getting Started with Create React App|bootstrapped with \\[?`?(?:Create React App|create-vite)"
        + "|Astro Starter Kit|^# (?:React \\+ (?:TypeScript \\+ )?Vite|Vite \\+ React)\\b|This project was generated "
        + "(?:with|using) \\[?Angular CLI|^# sv$|npm create svelte|create-expo-app|Welcome to your (?:Lovable|Expo)"
        + "|A new Flutter project|This README would normally document whatever steps|alt=\"Laravel Logo\"|^## About Laravel"
        + "|^### Reference Documentation|Nuxt (?:3 )?Minimal Starter|This is a starter (?:template|project) for"
        + "|django-admin startproject|A minimal Flask application");

    static boolean boilerplate(List<String> readme) {
        return readme.stream().anyMatch(line -> BOILERPLATE.matcher(line.strip()).find());
    }

    /** Markdown and HTML removed, cut at the end of a sentence. */
    static String clean(String value, int max) {
        String text = AnswerLayout.plain(value.replaceAll("<[^>]*>", " ").replaceAll("\\[!\\[[^\\]]*\\][^\\]]*\\]"
            + "\\([^)]*\\)", "")).replaceAll("__(\\S[^_]*?)__", "$1").replaceAll("\\s+", " ").strip();
        if (text.length() <= max) return text;
        int stop = -1;
        Matcher end = Pattern.compile("[.!?](?=\\s)").matcher(text.substring(0, max));
        while (end.find()) stop = end.end();
        if (stop > 40) return text.substring(0, stop);
        int space = text.lastIndexOf(' ', max - 3);
        return text.substring(0, space > 0 ? space : max - 3) + "...";
    }

    private static boolean prose(String line) {
        String value = line.strip();
        return !value.isEmpty() && !value.startsWith("#") && !value.startsWith("!") && !value.startsWith("[") && !value.startsWith(">")
            && !value.startsWith("<") && !value.startsWith("```") && !value.startsWith("|") && !value.startsWith("---")
            && !value.startsWith("===") && !value.matches("\\*\\*[^*]+\\*\\*:?");
    }

    /** The first paragraph of a README that somebody wrote for this project, or null. */
    static Fact readme(Path root, String part) throws IOException {
        List<String> readme = lines(root.resolve(part).resolve("README.md"));
        if (boilerplate(readme)) return null;
        boolean fenced = false;
        for (int i = 0; i < readme.size(); i++) {
            if (readme.get(i).strip().startsWith("```")) fenced = !fenced;
            if (fenced || !prose(readme.get(i))) continue;
            int end = i;
            while (end + 1 < readme.size() && end - i < 3 && prose(readme.get(end + 1))) end++;
            String text = clean(String.join(" ", readme.subList(i, end + 1).stream()
                .map(line -> line.strip().replaceFirst("^(?:[-*+]|\\d+\\.)\\s+", "")).toList()), 300);
            if (text.length() < 12 || placeholder(text)) continue;
            if (!text.matches(".*[.!?]$")) text = text.replaceAll("[:;,]$", "") + ".";
            return new Fact(text, CodeViews.cite(prefix(part) + "README.md", i + 1));
        }
        return null;
    }

    private static final Pattern PLACEHOLDER = Pattern.compile("(?i)^(todo\\b.*|tbd\\b.*|a new \\w+ project\\.?"
        + "|demo project for spring boot\\.?|my (?:awesome )?(?:project|app)\\.?|write (?:a|your) .{0,30}here\\.?"
        + "|add (?:a |your )?description.*|project description\\.?)$");

    /** Text a generator or an unfinished draft left where a description belongs. */
    static boolean placeholder(String text) {
        return PLACEHOLDER.matcher(text.strip()).matches();
    }

    static String prefix(String part) {
        return part.isEmpty() || part.equals(".") ? "" : part + "/";
    }

    private static final Map<String, Pattern> DESCRIPTIONS = Map.of(
        "manifest.json", Pattern.compile("^\\s*\"description\"\\s*:\\s*\"([^\"]{8,300})\""),
        "package.json", Pattern.compile("^\\s*\"description\"\\s*:\\s*\"([^\"]{8,300})\""),
        "composer.json", Pattern.compile("^\\s*\"description\"\\s*:\\s*\"([^\"]{8,300})\""),
        "pubspec.yaml", Pattern.compile("^description:\\s*[\"']?([^\"'>|]{8,300})"),
        "Cargo.toml", Pattern.compile("^description\\s*=\\s*\"([^\"]{8,300})\""),
        "pyproject.toml", Pattern.compile("^description\\s*=\\s*\"([^\"]{8,300})\""),
        "pom.xml", Pattern.compile("^ {0,4}<description>([^<]{8,300})</description>"));

    /** What the part says it is: its README, a manifest description, or the header of its main file. */
    static Fact description(Path root, String part, List<ProjectMap.Source> files) throws IOException {
        Fact readme = readme(root, part);
        if (readme != null) return readme;
        for (String manifest : List.of("manifest.json", "package.json", "composer.json", "pubspec.yaml", "Cargo.toml",
            "pyproject.toml", "pom.xml")) {
            List<String> lines = lines(root.resolve(part).resolve(manifest));
            for (int i = 0; i < lines.size(); i++) {
                Matcher match = DESCRIPTIONS.get(manifest).matcher(lines.get(i));
                if (match.find() && !placeholder(match.group(1))) {
                    return new Fact(sentence(clean(match.group(1), 300)), CodeViews.cite(prefix(part) + manifest, i + 1));
                }
            }
        }
        StaticSite.Site site = StaticSite.of(root.resolve(part));
        if (site != null && !site.pages().get(0).title().isEmpty()) {
            StaticSite.Page page = site.pages().get(0);
            return new Fact("Web pages, the first titled \"" + page.title() + "\".",
                CodeViews.cite(prefix(part) + page.path(), page.line()));
        }
        // Only the file a part starts from can say what the whole part is for.
        List<String> own = PlainFiles.under(PlainFiles.list(root), part).stream()
            .filter(path -> path.substring(prefix(part).length()).matches("(src/)?(app|main|index|server|cli|__main__)\\.\\w+"))
            .toList();
        for (String path : own) {
            Fact comment = comment(lines(root.resolve(path)), path, 0);
            if (comment != null) return comment;
        }
        for (String path : PlainFiles.under(PlainFiles.list(root), part)) {
            if (!path.endsWith(".ipynb")) continue;
            List<Fact> headings = PlainFiles.headings(root, path, 1);
            if (!headings.isEmpty()) {
                return new Fact("Its notebook is headed \"" + headings.get(0).text() + "\".", headings.get(0).cite());
            }
        }
        return null;
    }

    private static String sentence(String text) {
        return text.matches(".*[.!?]$") ? text : text + ".";
    }

    /**
     * The first comment or docstring of a file, or with {@code declaration} above 0 the one just above
     * or inside the declaration on that line. Null when there is none with words in it.
     */
    static Fact comment(List<String> lines, String path, int declaration) {
        int from = 0;
        int to = Math.min(lines.size(), 40);
        if (declaration > 0) {
            from = declaration - 1;
            while (from > 0 && lines.get(from - 1).strip().matches("(//|#|\\*|/\\*|@).*")) from--;
            to = Math.min(lines.size(), declaration + 3);
        }
        for (int i = from; i < to; i++) {
            String line = lines.get(i).strip();
            boolean docstring = path.endsWith(".py") && (line.startsWith("\"\"\"") || line.startsWith("'''"));
            boolean block = line.startsWith("/*");
            boolean single = line.startsWith("//") || path.endsWith(".py") && line.startsWith("#")
                && !line.startsWith("#!") && !line.contains("coding");
            if (!docstring && !block && !single) {
                // A file's own comment stands before its imports and code.
                if (declaration > 0 || line.isEmpty() || line.matches("(package |['\"]use |<\\?php).*")
                    || line.startsWith("#!") || line.startsWith("# -*-")) continue;
                return null;
            }
            StringBuilder words = new StringBuilder();
            for (int j = i; j < lines.size() && j < i + 8; j++) {
                String text = lines.get(j).strip();
                if (single && !(text.startsWith("//") || text.startsWith("#"))) break;
                String said = text.replaceAll("^(\"\"\"|'''|/\\*+|//+|#+|\\*+(?!/))\\s*", "")
                    .replaceAll("\\s*(\"\"\"|'''|\\*/)$", "").strip();
                // File names, separators and tags are not a description.
                boolean noise = said.isEmpty() || said.matches("[\\W_]*") || said.matches("[\\w./-]+\\.\\w{1,5}")
                    || said.startsWith("@") || said.startsWith("eslint");
                if (!noise) words.append(words.isEmpty() ? "" : " ").append(said.replaceAll("^-+|-+$", "").strip());
                else if (!words.isEmpty()) break;
                if (block && text.contains("*/") || docstring && (j > i && (text.contains("\"\"\"")
                    || text.contains("'''")) || j == i && text.length() > 5 && (text.endsWith("\"\"\"")
                    || text.endsWith("'''")))) break;
            }
            if (words.toString().split(" ").length >= 3) {
                return new Fact(sentence(clean(words.toString(), 220)), CodeViews.cite(path, i + 1));
            }
            if (declaration == 0 && !single) return null;
        }
        return null;
    }

    // ---- what it is made of ----

    static List<ProjectMap.Source> files(ProjectMap map, String part, List<String> parts) {
        String prefix = prefix(part);
        return map.core().stream().filter(source -> prefix.isEmpty()
            ? parts.stream().noneMatch(other -> source.path().startsWith(other + "/"))
            : source.path().startsWith(prefix)).toList();
    }

    private static final Map<String, String> FRAMEWORKS = Map.ofEntries(Map.entry("react", "React"),
        Map.entry("next", "Next.js"), Map.entry("vue", "Vue"), Map.entry("svelte", "Svelte"),
        Map.entry("astro", "Astro"), Map.entry("express", "Express"), Map.entry("vite", "Vite"),
        Map.entry("tailwindcss", "Tailwind CSS"), Map.entry("fastify", "Fastify"), Map.entry("@nestjs/core", "NestJS"),
        Map.entry("@angular/core", "Angular"), Map.entry("flask", "Flask"), Map.entry("django", "Django"),
        Map.entry("fastapi", "FastAPI"), Map.entry("streamlit", "Streamlit"), Map.entry("sklearn", "scikit-learn"),
        Map.entry("scikit-learn", "scikit-learn"), Map.entry("numpy", "NumPy"), Map.entry("pandas", "pandas"),
        Map.entry("torch", "PyTorch"), Map.entry("tensorflow", "TensorFlow"), Map.entry("picocli", "picocli"),
        Map.entry("spring-boot", "Spring Boot"), Map.entry("laravel/framework", "Laravel"),
        Map.entry("symfony/framework-bundle", "Symfony"), Map.entry("rails", "Ruby on Rails"),
        Map.entry("sinatra", "Sinatra"), Map.entry("flutter", "Flutter"), Map.entry("actix-web", "Actix Web"),
        Map.entry("axum", "Axum"), Map.entry("rocket", "Rocket"), Map.entry("tokio", "Tokio"),
        Map.entry("github.com/gin-gonic/gin", "Gin"), Map.entry("github.com/labstack/echo", "Echo"),
        Map.entry("github.com/gofiber/fiber", "Fiber"), Map.entry("microsoft.net.sdk.web", "ASP.NET Core"));

    private static final Map<String, Pattern> DECLARED = Map.of(
        "package.json", Pattern.compile("^\\s*\"([^\"]+)\"\\s*:\\s*\"(?:[\\^~\\d*]|latest|workspace:)"),
        "composer.json", Pattern.compile("^\\s*\"([^\"]+/[^\"]+)\"\\s*:"),
        "pom.xml", Pattern.compile("<artifactId>(spring-boot|picocli)[\\w-]*<"),
        "build.gradle", Pattern.compile("(spring-boot|picocli)"),
        "requirements.txt", Pattern.compile("^\\s*([A-Za-z0-9_-]+)"),
        "Gemfile", Pattern.compile("^\\s*gem\\s+['\"]([\\w-]+)['\"]"),
        "pubspec.yaml", Pattern.compile("^\\s+(flutter):"),
        "Cargo.toml", Pattern.compile("^([\\w-]+)\\s*=\\s*[\"{]"),
        "go.mod", Pattern.compile("(github\\.com/[\\w.-]+/[\\w.-]+)(?:/v\\d+)?\\s+v"));

    /** Languages by file count, then the frameworks a manifest or an import names, each cited. */
    static List<Fact> madeOf(Path root, String part, List<String> files) throws IOException {
        return madeOf(root, part, files, null);
    }

    /** With a map, a language is shown by the declaration of its most central file. */
    static List<Fact> madeOf(Path root, String part, List<String> files, ProjectMap map) throws IOException {
        List<Fact> facts = new ArrayList<>();
        Map<String, List<String>> languages = new LinkedHashMap<>();
        for (String path : files) {
            if (!PlainFiles.aside(path) && (PlainFiles.readable(root, path) || path.endsWith(".ipynb"))) {
                languages.computeIfAbsent(PlainFiles.language(path), key -> new ArrayList<>()).add(path);
            }
        }
        Map<String, Integer> declarations = new LinkedHashMap<>();
        if (map != null) {
            map.core().forEach(source -> declarations.put(source.path(), source.typeLine()));
            List<String> central = List.copyOf(declarations.keySet());
            languages.values().forEach(paths -> paths.sort(Comparator.comparingInt(path ->
                central.contains(path) ? central.indexOf(path) : central.size())));
        }
        languages.entrySet().stream()
            .sorted(Comparator.comparingInt((Map.Entry<String, List<String>> entry) -> -entry.getValue().size())
                .thenComparing(Map.Entry::getKey)).limit(3)
            .forEach(entry -> facts.add(new Fact(entry.getKey(), CodeViews.cite(entry.getValue().get(0),
                declarations.getOrDefault(entry.getValue().get(0), 1)))));
        Set<String> seen = new LinkedHashSet<>();
        List<String> manifest = lines(root.resolve(part).resolve("manifest.json"));
        for (int i = 0; i < manifest.size(); i++) {
            if (manifest.get(i).contains("\"manifest_version\"")) {
                facts.add(new Fact("browser extension", CodeViews.cite(prefix(part) + "manifest.json", i + 1)));
            }
        }
        List<String> names = new ArrayList<>(DECLARED.keySet().stream().sorted().toList());
        String build = manifest(root.resolve(part));
        if (build != null && build.endsWith(".csproj")) names.add(build);
        for (String name : names) {
            List<String> lines = lines(root.resolve(part).resolve(name));
            Pattern declared = name.endsWith(".csproj") ? Pattern.compile("Sdk=\"(Microsoft\\.NET\\.Sdk\\.Web)\"")
                : DECLARED.get(name);
            for (int i = 0; i < lines.size(); i++) {
                Matcher match = declared.matcher(lines.get(i));
                if (!match.find()) continue;
                String framework = FRAMEWORKS.get(match.group(1).toLowerCase(Locale.ROOT));
                if (framework != null && seen.add(framework)) {
                    facts.add(new Fact(framework, CodeViews.cite(prefix(part) + name, i + 1)));
                }
            }
        }
        for (String path : files) {
            if (!path.endsWith(".py") && !path.endsWith(".ipynb") || PlainFiles.aside(path)
                || !PlainFiles.readable(root, path)) continue;
            List<String> lines = lines(root.resolve(path));
            for (int i = 0; i < lines.size(); i++) {
                Matcher match = Pattern.compile("^(?:from|import)\\s+(\\w+)").matcher(PlainFiles.shown(path, lines.get(i)));
                if (!match.find()) continue;
                String framework = FRAMEWORKS.get(match.group(1));
                if (framework != null && seen.add(framework)) facts.add(new Fact(framework, CodeViews.cite(path, i + 1)));
            }
        }
        return facts.stream().limit(8).toList();
    }

    /** The most central files of a part, each with a few of its functions. */
    static List<Fact> mainFiles(List<ProjectMap.Source> files, int limit) {
        // Entry files first, and vendored-style widget folders last, ahead of sheer size.
        return files.stream().filter(source -> !source.methods().isEmpty())
            .sorted(Comparator.comparing((ProjectMap.Source value) -> value.path().matches("(.*/)?(ui|vendor|shared)/[^/]+")))
            .limit(limit).map(source -> {
            String file = source.path().substring(source.path().lastIndexOf('/') + 1);
            int line = source.typeLine() > 1 ? source.typeLine() : source.methods().get(0).line();
            List<String> names = MapAnswers.names(source, 3);
            return new Fact(file + " (" + String.join(", ", names) + ")", CodeViews.cite(source.path(), line));
        }).toList();
    }

    /** "a.js uses b.js" for references between files of the part. */
    static List<Fact> links(ProjectMap map, List<ProjectMap.Source> files, int limit) {
        return CodeViews.flow(map, files, limit).stream()
            .map(row -> new Fact(row.get(0) + " " + row.get(1), row.get(2))).toList();
    }

    private static final Pattern STARTS = Pattern.compile("createRoot\\(|createServer|\\.listen\\(|__main__"
        + "|static\\s+(?:async\\s+\\w+\\s+|void\\s+|int\\s+)[Mm]ain|^\\s*void main\\(|^func main\\(|^fn main\\(|\\bapp\\.run\\(|\"service_worker\""
        + "|\"default_popup\"|runApp\\(|\\bint main\\(|WebApplication\\.CreateBuilder"
        + "|\"(?:dev|start)\"\\s*:");

    /** Where the part begins: what an extension loads, a start script, or a main function. */
    static List<Fact> starts(Path root, String part, List<ProjectMap.Source> files) throws IOException {
        Set<String> candidates = new LinkedHashSet<>(List.of("manifest.json", "package.json"));
        for (var fact : ProjectFactsAnswerer.entryPoints(root.resolve(part))) {
            if (fact.path().matches(".*\\.(java|kt|js|jsx|ts|tsx|py|go|cs|rs)") && !fact.path().contains(".config.")) {
                candidates.add(fact.path());
            }
        }
        candidates.addAll(List.of("app.py", "main.py", "manage.py", "Program.cs", "index.php", "public/index.php",
            "lib/main.dart", "main.c", "src/main.c", "main.cpp", "src/main.cpp", "main.rb", "app.rb", "config.ru"));
        List<Fact> found = new ArrayList<>();
        for (String name : candidates) {
            List<String> lines = lines(root.resolve(part).resolve(name));
            for (int i = 0; i < lines.size() && found.size() < 3; i++) {
                String line = lines.get(i).strip();
                if (line.startsWith("import ") || !STARTS.matcher(line).find()) continue;
                found.add(new Fact(name + ": " + shorten(line.replaceAll(",$", ""), 60),
                    CodeViews.cite(prefix(part) + name, i + 1)));
                break;
            }
        }
        return found;
    }

    static String shorten(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 3) + "...";
    }

    // ---- how the parts call each other ----

    private static final Pattern ROUTE = Pattern.compile("@\\w+\\.(?:route|get|post|put|delete)\\(\\s*[\"'](/[\\w/-]{3,})[\"']"
        + "|\\b(?:app|router)\\.(?:get|post|put|delete)\\(\\s*[\"'`](/[\\w/-]{3,})[\"'`]"
        + "|@(?:Get|Post|Put|Delete|Request)Mapping\\(\\s*(?:value\\s*=\\s*)?\"(/[\\w/-]{3,})\"");

    /** A call in one part to a web route another part declares, with both lines. */
    static List<Fact> calls(Path root, ProjectMap map, List<String> parts) throws IOException {
        record Route(String part, String path, String file, int line) { }
        List<Route> routes = new ArrayList<>();
        Map<String, List<String>> contents = new LinkedHashMap<>();
        for (ProjectMap.Source source : map.sources()) {
            List<String> lines = lines(root.resolve(source.path()));
            contents.put(source.path(), lines);
            for (int i = 0; i < lines.size(); i++) {
                Matcher match = ROUTE.matcher(lines.get(i));
                if (!match.find()) continue;
                String path = match.group(1) != null ? match.group(1)
                    : match.group(2) != null ? match.group(2) : match.group(3);
                routes.add(new Route(partOf(source.path(), parts), path, source.path(), i + 1));
            }
        }
        List<Fact> found = new ArrayList<>();
        Set<String> said = new LinkedHashSet<>();
        for (Route route : routes) {
            Pattern call = Pattern.compile("(?:fetch|axios|requests\\.|\\.get\\(|\\.post\\().*[\"'`}]"
                + Pattern.quote(route.path()) + "[\"'`?]");
            for (var file : contents.entrySet()) {
                String part = partOf(file.getKey(), parts);
                if (part.equals(route.part())) continue;
                for (int i = 0; i < file.getValue().size() && found.size() < 4; i++) {
                    // A part declaring a route of the same name is not calling anybody's.
                    if (ROUTE.matcher(file.getValue().get(i)).find()
                        || !call.matcher(file.getValue().get(i)).find() || !said.add(part + route.path())) continue;
                    found.add(new Fact(part + " calls " + route.path() + " of " + route.part(),
                        CodeViews.cite(file.getKey(), i + 1) + CodeViews.cite(route.file(), route.line())));
                }
            }
        }
        return found;
    }

    private static String partOf(String path, List<String> parts) {
        return parts.stream().filter(part -> path.startsWith(part + "/")).findFirst().orElse("the root");
    }

    /** Method names of a file, public and long ones first. */
    private static final class MapAnswers {
        static List<String> names(ProjectMap.Source source, int limit) {
            return io.explainit.qa.MapAnswers.methodNames(source, List.of(), limit);
        }
    }
}
