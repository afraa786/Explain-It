package io.explainit.cli;

import io.explainit.scan.ProjectScanProjectResult;
import io.explainit.scan.ProjectScanResult;
import io.explainit.util.FileScanResult;
import io.explainit.util.FileTraversal;
import io.explainit.util.FileTraversalIssue;
import io.explainit.util.FileTraversalPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Per-project and aggregate technology inventory, each item tied to the file that shows it. */
final class ProjectInventory {
    record Project(String name, String path, String status, String ecosystem, Map<String, Integer> languages,
                   Map<String, Map<String, String>> technologies, List<String> problems) { }

    record Use(String project, String evidence) { }

    record Inventory(String root, List<Project> projects, Map<String, Integer> languages,
                     Map<String, Map<String, List<Use>>> technologies) { }

    private static final Map<String, String> LANGUAGES = Map.ofEntries(
        Map.entry("java", "Java"), Map.entry("kt", "Kotlin"), Map.entry("js", "JavaScript"),
        Map.entry("jsx", "JavaScript"), Map.entry("mjs", "JavaScript"), Map.entry("cjs", "JavaScript"),
        Map.entry("ts", "TypeScript"), Map.entry("tsx", "TypeScript"), Map.entry("py", "Python"),
        Map.entry("go", "Go"), Map.entry("cs", "C#"), Map.entry("rs", "Rust"), Map.entry("rb", "Ruby"),
        Map.entry("php", "PHP"), Map.entry("c", "C"), Map.entry("cpp", "C++"), Map.entry("swift", "Swift"),
        Map.entry("dart", "Dart"), Map.entry("html", "HTML"), Map.entry("css", "CSS"),
        Map.entry("astro", "Astro"), Map.entry("vue", "Vue"), Map.entry("svelte", "Svelte"));

    /** Dependency name, or name prefix ending in '*', to "category|technology". */
    private static final String[][] DEPENDENCIES = {
        {"react", "Frameworks|React"}, {"next", "Frameworks|Next.js"}, {"vue", "Frameworks|Vue"},
        {"astro", "Frameworks|Astro"}, {"svelte", "Frameworks|Svelte"}, {"@angular/core", "Frameworks|Angular"},
        {"express", "Frameworks|Express.js"}, {"@nestjs/core", "Frameworks|NestJS"},
        {"tailwindcss", "Frameworks|Tailwind CSS"}, {"flask", "Frameworks|Flask"}, {"django", "Frameworks|Django"},
        {"fastapi", "Frameworks|FastAPI"}, {"spring-boot*", "Frameworks|Spring Boot"},
        {"github.com/gin-gonic/gin", "Frameworks|Gin"}, {"Microsoft.AspNetCore*", "Frameworks|ASP.NET Core"},
        {"pg", "Databases|PostgreSQL"}, {"postgresql", "Databases|PostgreSQL"}, {"psycopg*", "Databases|PostgreSQL"},
        {"Npgsql*", "Databases|PostgreSQL"}, {"mysql*", "Databases|MySQL"}, {"mongoose", "Databases|MongoDB"},
        {"mongodb", "Databases|MongoDB"}, {"pymongo", "Databases|MongoDB"}, {"redis", "Databases|Redis"},
        {"sqlite*", "Databases|SQLite"}, {"better-sqlite3", "Databases|SQLite"},
        {"jest", "Testing|Jest"}, {"vitest", "Testing|Vitest"}, {"mocha", "Testing|Mocha"},
        {"@playwright/test", "Testing|Playwright"}, {"cypress", "Testing|Cypress"}, {"pytest", "Testing|pytest"},
        {"junit*", "Testing|JUnit"}, {"spring-boot-starter-test", "Testing|JUnit"}, {"xunit*", "Testing|xUnit"},
        {"NUnit*", "Testing|NUnit"}, {"github.com/stretchr/testify", "Testing|Testify"},
        {"typescript", "Tools|TypeScript compiler"}, {"vite", "Build tools|Vite"}, {"webpack", "Build tools|webpack"},
        {"eslint", "Tools|ESLint"}, {"prisma", "Tools|Prisma"}, {"sqlalchemy", "Tools|SQLAlchemy"}};

    private static final Pattern ARTIFACT = Pattern.compile("<artifactId>\\s*([^<\\s]+)\\s*</artifactId>");
    private static final Pattern GRADLE = Pattern.compile("['\"][\\w.-]+:([\\w.-]+)(?::[^'\"]*)?['\"]");
    private static final Pattern REQUIREMENT = Pattern.compile("(?m)^\\s*([A-Za-z0-9_.-]+)");
    private static final Pattern GO_MODULE = Pattern.compile("(github\\.com/[\\w.-]+/[\\w.-]+)\\s+v");
    private static final Pattern PACKAGE_REFERENCE = Pattern.compile("PackageReference\\s+Include=\"([^\"]+)\"");
    private static final Pattern PYPROJECT_DJANGO =
        Pattern.compile("(?im)^\\s*django\\s*=|[\"']django(?![\\w-])");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ProjectInventory() { }

    static final String FILE_CAP = "File limit reached; some files were not examined.";

    /** Inventory of one project root, including its sub-modules. */
    static Project of(Path directory, String path, ProjectScanResult result, FileTraversalPolicy policy) {
        String status = String.valueOf(result.getStatus());
        String ecosystem = result.getProjects().isEmpty() ? "UNKNOWN"
            : String.valueOf(result.getProjects().get(0).getEcosystem());
        Map<String, Integer> languages = new TreeMap<>();
        Map<String, Map<String, String>> found = new TreeMap<>();
        List<String> problems = new ArrayList<>();
        String django = inspect(directory, policy, languages, found, problems);
        result.getProjects().forEach(scanned -> analyzers(scanned, found));
        // The analyzer flags any "migrations" folder, so only the marker-based finding is kept.
        found.values().forEach(items -> items.remove("Django Migrations"));
        found.values().removeIf(Map::isEmpty);
        if (django != null) put(found, "Tools|Django Migrations", django);
        return new Project(String.valueOf(directory.getFileName()), path, status, ecosystem,
            languages, found, problems);
    }

    static Inventory total(Path root, List<Project> projects) {
        Map<String, Integer> totals = new TreeMap<>();
        Map<String, Map<String, List<Use>>> aggregate = new TreeMap<>();
        for (Project project : projects) {
            project.languages().forEach((name, count) -> totals.merge(name, count, Integer::sum));
            project.languages().forEach((name, count) -> add(aggregate, "Languages", name,
                new Use(project.path(), count + " file(s)")));
            project.technologies().forEach((category, items) -> items.forEach((name, evidence) ->
                add(aggregate, category, name, new Use(project.path(), evidence))));
        }
        return new Inventory(root.toString(), projects, totals, aggregate);
    }

    private static void add(Map<String, Map<String, List<Use>>> aggregate, String category, String name, Use use) {
        aggregate.computeIfAbsent(category, k -> new TreeMap<>(String.CASE_INSENSITIVE_ORDER))
            .computeIfAbsent(name, k -> new ArrayList<>()).add(use);
    }

    /** Returns the evidence for Django migrations, or null when there is no Django marker or no folder. */
    private static String inspect(Path directory, FileTraversalPolicy policy, Map<String, Integer> languages,
                                  Map<String, Map<String, String>> found, List<String> problems) {
        String marker = null;
        String migrations = null;
        try {
            FileScanResult files = new FileTraversal(policy).scan(directory);
            if (files.getIssues().stream().anyMatch(issue ->
                issue.getCode() == FileTraversalIssue.Code.MAX_FILES_REACHED)) problems.add(FILE_CAP);
            for (Path file : files.getFiles()) {
                String relative = files.relativePath(file).replace('\\', '/');
                String name = file.getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                String language = LANGUAGES.get(lower.substring(lower.lastIndexOf('.') + 1));
                if (language != null && lower.contains(".") && countable(files, file, policy)) {
                    languages.merge(language, 1, Integer::sum);
                }
                if (marker == null && lower.equals("manage.py")) marker = relative;
                if (lower.equals("dockerfile") || lower.startsWith("docker-compose.") || lower.equals("compose.yaml")) {
                    put(found, "Tools|Docker", relative);
                }
                if (lower.equals("jenkinsfile")) put(found, "CI|Jenkins", relative);
                if (lower.equals(".gitlab-ci.yml")) put(found, "CI|GitLab CI", relative);
                if (lower.endsWith("_test.go")) put(found, "Testing|Go test", relative);
                String build = buildTool(lower);
                if (build == null) continue;
                put(found, "Build tools|" + build, relative);
                var content = files.readTextFile(file);
                if (content.isEmpty()) {
                    problems.add("Could not read " + relative);
                    continue;
                }
                if (marker == null && lower.equals("pyproject.toml") && PYPROJECT_DJANGO.matcher(content.get()).find()) {
                    marker = relative + " (django)";
                }
                for (String dependency : dependencies(lower, content.get(), relative, problems)) {
                    if (marker == null && lower.equals("requirements.txt") && dependency.equalsIgnoreCase("django")) {
                        marker = relative + " (" + dependency + ")";
                    }
                    for (String[] rule : DEPENDENCIES) {
                        if (matches(rule[0], dependency)) put(found, rule[1], relative + " (" + dependency + ")");
                    }
                }
            }
            migrations = files.getDirectories().stream()
                .filter(path -> path.getFileName() != null
                    && path.getFileName().toString().equalsIgnoreCase("migrations"))
                .map(path -> files.relativePath(path).replace('\\', '/')).sorted().findFirst().orElse(null);
            workflows(directory, found);
            if (files.isPartial() && !problems.contains(FILE_CAP)) problems.add("Some files could not be read.");
        } catch (java.io.IOException | RuntimeException e) {
            problems.add("Project could not be inspected: " + e.getClass().getSimpleName());
        }
        return marker == null || migrations == null ? null : marker + ", " + migrations + "/";
    }

    /** Files over the size limit and binary files are not counted. Sensitive files are never opened. */
    private static boolean countable(FileScanResult files, Path file, FileTraversalPolicy policy) {
        try {
            if (Files.size(file) > policy.getMaxTextFileBytes()) return false;
            if (files.isSensitiveFile(file)) return true;
            try (var stream = Files.newInputStream(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                for (byte value : stream.readNBytes(8000)) if (value == 0) return false;
            }
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /** Adds what the existing analyzers detected and the manifest pass did not already show. */
    private static void analyzers(ProjectScanProjectResult scanned, Map<String, Map<String, String>> found) {
        List<TechnologyEvidence> detected = TechnologyProfile.evidenceFor(scanned);
        if (detected == null) return;
        for (TechnologyEvidence item : detected) {
            String category = switch (item.getCategory()) {
                case "Languages", "Libraries and dependencies" -> null;
                case "ORMs", "Data tools", "Infrastructure" -> "Tools";
                default -> item.getCategory();
            };
            if (category == null) continue;
            boolean known = found.values().stream().anyMatch(items ->
                items.keySet().stream().anyMatch(name -> name.equalsIgnoreCase(item.getName())));
            if (!known) put(found, category + "|" + item.getName(), "analyzer: " + item.getExplanation());
        }
    }

    private static void workflows(Path directory, Map<String, Map<String, String>> found) {
        Path workflows = directory.resolve(".github").resolve("workflows");
        if (!Files.isDirectory(workflows)) return;
        try (var entries = Files.list(workflows)) {
            entries.filter(path -> path.getFileName().toString().matches(".*\\.ya?ml")).findFirst()
                .ifPresent(path -> put(found, "CI|GitHub Actions",
                    ".github/workflows/" + path.getFileName()));
        } catch (java.io.IOException e) {
            // An unreadable workflow folder is not evidence either way.
        }
    }

    private static String buildTool(String name) {
        if (name.equals("pom.xml")) return "Maven";
        if (name.equals("build.gradle") || name.equals("build.gradle.kts")) return "Gradle";
        if (name.equals("package.json")) return "npm";
        if (name.equals("requirements.txt")) return "pip";
        if (name.equals("pyproject.toml")) return "pyproject";
        if (name.equals("go.mod")) return "Go modules";
        if (name.equals("cargo.toml")) return "Cargo";
        if (name.endsWith(".csproj")) return ".NET SDK";
        return null;
    }

    private static List<String> dependencies(String name, String content, String relative, List<String> problems) {
        List<String> names = new ArrayList<>();
        if (name.equals("package.json")) {
            try {
                JsonNode json = MAPPER.readTree(content);
                for (String section : List.of("dependencies", "devDependencies")) {
                    names.addAll(json.path(section).propertyNames());
                }
            } catch (tools.jackson.core.JacksonException e) {
                problems.add("Invalid JSON in " + relative);
            }
            return names;
        }
        Pattern pattern = name.equals("pom.xml") ? ARTIFACT
            : name.startsWith("build.gradle") ? GRADLE
            : name.equals("go.mod") ? GO_MODULE
            : name.endsWith(".csproj") ? PACKAGE_REFERENCE : REQUIREMENT;
        Matcher matcher = pattern.matcher(content);
        while (matcher.find()) names.add(matcher.group(1));
        return names;
    }

    private static boolean matches(String rule, String dependency) {
        String value = dependency.toLowerCase(Locale.ROOT);
        String wanted = rule.toLowerCase(Locale.ROOT);
        return wanted.endsWith("*") ? value.startsWith(wanted.substring(0, wanted.length() - 1))
            : value.equals(wanted);
    }

    private static void put(Map<String, Map<String, String>> found, String key, String evidence) {
        String[] parts = key.split("\\|", 2);
        found.computeIfAbsent(parts[0], k -> new LinkedHashMap<>()).putIfAbsent(parts[1], evidence);
    }
}
