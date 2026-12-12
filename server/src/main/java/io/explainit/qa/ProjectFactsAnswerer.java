package io.explainit.qa;

import io.explainit.inference.InferenceException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Answers entry point, run, build and dependency questions from manifests and conventional files,
 * without a model. Every item is a verbatim source line checked by the grounded validator.
 */
public final class ProjectFactsAnswerer implements QuestionAnswerer {
    private enum Topic { ENTRY, RUN, BUILD, DEPENDENCIES }

    private static final Pattern ASK = Pattern.compile("(?i)^\\s*(?:(?:what|which)\\s+(?:are|is)\\s+(?:the\\s+)?"
        + "(?:(?<entry>(?:main\\s+)?entry\\s*-?\\s*points?)|(?<build>build\\s+(?:tool|system)s?)|(?<deps>dependencies))"
        + "|(?:what|which)\\s+(?<build2>build\\s+(?:tool|system))\\s+.{0,40}"
        + "|(?:what|which)\\s+(?<deps2>dependencies|libraries)\\s+.{0,40}"
        + "|how\\s+(?:do|can|should)\\s+(?:i|we|you)\\s+(?<run>run|start|launch|test|build)\\b.{0,40}"
        + "|how\\s+to\\s+(?<run2>run|start|test|build)\\b.{0,40}"
        + "|list\\s+(?:the\\s+)?(?:(?<deps3>dependencies)|(?<entry2>entry\\s*points?)))"
        + "(?:\\s+(?:of|in|for)\\s+[\\w .-]{1,40})?\\s*\\??\\s*$");
    private static final int MAX_ITEMS = 12;
    private static final long MAX_BYTES = 1024 * 1024;

    private final QuestionAnswerer fallback;
    private final GroundedAnswerService validator;

    public ProjectFactsAnswerer(GroundedAnswerService grounded) {
        this(grounded, grounded);
    }

    private ProjectFactsAnswerer(QuestionAnswerer fallback, GroundedAnswerService validator) {
        this.fallback = fallback;
        this.validator = validator;
    }

    /** The answer read from manifests alone, or null when they say nothing about the question. */
    public static String fromManifests(Path project, String question) throws IOException, InterruptedException {
        var none = new Answer(Status.INSUFFICIENT_EVIDENCE, "");
        try {
            Answer answer = new ProjectFactsAnswerer((folder, asked) -> none,
                new GroundedAnswerService(null, (io.explainit.inference.ChatInference) null, () -> ""))
                .answer(project, question);
            return answer.status() == Status.ANSWERED ? answer.text() : null;
        } catch (InferenceException e) {
            return null;
        }
    }

    @Override
    public Answer answer(Path project, String question)
        throws IOException, InferenceException, InterruptedException {
        return answer(project, question, List.of());
    }

    @Override
    public Answer answer(Path project, String question, List<Turn> history)
        throws IOException, InferenceException, InterruptedException {
        Topic topic = topic(question);
        if (topic != null) {
            String prefix = namedChild(project, question);
            // A repository often holds several modules; one with a long list must not hide the others.
            List<String> modules = prefix.isEmpty() ? ProjectModules.find(project) : List.of(prefix);
            List<EvidenceRetriever.Snippet> facts = new ArrayList<>();
            for (String module : modules) {
                facts(project.resolve(module), topic).stream()
                    .map(value -> module.isEmpty() ? value : new EvidenceRetriever.Snippet(module + "/" + value.path(),
                        value.startLine(), value.endLine(), value.content()))
                    .filter(validator::verifiesExcerpt)
                    .limit(modules.size() > 1 ? MAX_ITEMS / 2 : Long.MAX_VALUE).forEach(facts::add);
            }
            if (!facts.isEmpty()) return render(facts);
        }
        return fallback.answer(project, question, history);
    }

    /** True when the question is normally answered from manifests, without a model. */
    public static boolean handles(String question) {
        return topic(question) != null;
    }

    private static Topic topic(String question) {
        if (question == null || question.length() > 200) return null;
        var match = ASK.matcher(question);
        if (!match.matches()) return null;
        if (match.group("entry") != null || match.group("entry2") != null) return Topic.ENTRY;
        if (match.group("run") != null || match.group("run2") != null) return Topic.RUN;
        if (match.group("build") != null || match.group("build2") != null) return Topic.BUILD;
        return Topic.DEPENDENCIES;
    }

    private static String namedChild(Path project, String question) throws IOException {
        if (!Files.isDirectory(project)) return "";
        String asked = question.toLowerCase(Locale.ROOT);
        try (var entries = Files.list(project)) {
            return entries.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                .map(path -> path.getFileName().toString())
                .filter(name -> name.length() > 2 && !name.startsWith(".") && !name.equalsIgnoreCase("src")
                    && Pattern.compile("(?<![a-z0-9])" + Pattern.quote(name.toLowerCase(Locale.ROOT))
                        + "(?![a-z0-9])").matcher(asked).find())
                .findFirst().orElse("");
        }
    }

    private Answer render(List<EvidenceRetriever.Snippet> facts) {
        StringBuilder text = new StringBuilder("Answer from project files (read directly, no model):");
        // A line that only opens a JSON block says nothing by itself.
        List<EvidenceRetriever.Snippet> telling = facts.stream().filter(value -> {
            String line = value.content().substring(value.content().indexOf(": ") + 2).strip();
            return !line.endsWith("\": {") && !line.startsWith("import ") && !line.startsWith("const ");
        }).toList();
        if (!telling.isEmpty()) facts = telling;
        facts.stream().limit(MAX_ITEMS * 2).forEach(value -> text.append('\n').append(value.citation())
            .append("  ").append(value.content().substring(value.content().indexOf(": ") + 2).strip()));
        if (facts.size() > MAX_ITEMS * 2) text.append('\n').append(facts.size() - MAX_ITEMS * 2).append(" more not shown.");
        return new Answer(Status.ANSWERED, text.toString());
    }

    /** Entry point lines of one project directory, for the overview answer. */
    public static List<EvidenceRetriever.Snippet> entryPoints(Path root) throws IOException {
        return facts(root, Topic.ENTRY);
    }

    private static List<EvidenceRetriever.Snippet> facts(Path root, Topic topic) throws IOException {
        Set<EvidenceRetriever.Snippet> found = new LinkedHashSet<>();
        boolean run = topic == Topic.ENTRY || topic == Topic.RUN;
        boolean build = topic == Topic.BUILD;
        boolean deps = topic == Topic.DEPENDENCIES;

        List<String> json = lines(root, "package.json");
        String section = "";
        for (int i = 0; i < json.size(); i++) {
            String line = json.get(i).strip();
            var open = Pattern.compile("^\"([A-Za-z]+)\"\\s*:\\s*\\{\\s*$").matcher(line);
            if (open.find()) section = open.group(1);
            else if (line.startsWith("}")) section = "";
            boolean script = section.equals("scripts") && line.contains("\":") && !line.endsWith("{");
            boolean entry = line.matches("^\"(main|bin)\"\\s*:.*")
                || section.equals("bin") && line.contains("\":") && !line.endsWith("{");
            boolean dependency = section.matches("dependencies|devDependencies") && line.contains("\":")
                && !line.endsWith("{");
            if (run && (entry || script && line.matches(topic == Topic.RUN
                ? "^\"(start|dev|serve|preview|build|test)\".*" : "^\"(start|dev|serve)\".*"))
                || deps && dependency || build && (script && line.startsWith("\"build\"")
                || line.startsWith("\"packageManager\""))) add(found, "package.json", json, i);
        }

        List<String> pom = lines(root, "pom.xml");
        boolean inDependency = false;
        for (int i = 0; i < pom.size(); i++) {
            String line = pom.get(i).strip();
            if (line.equals("<dependency>")) inDependency = true;
            if (line.equals("</dependency>")) inDependency = false;
            boolean plugin = line.contains("spring-boot-maven-plugin");
            if (run && (plugin || line.startsWith("<mainClass>"))
                || build && (plugin || line.startsWith("<packaging>") || line.startsWith("<modelVersion>")
                    || !inDependency && line.startsWith("<artifactId>"))
                || deps && inDependency && line.startsWith("<artifactId>")) add(found, "pom.xml", pom, i);
        }

        for (String gradle : List.of("build.gradle", "build.gradle.kts")) {
            List<String> script = lines(root, gradle);
            for (int i = 0; i < script.size(); i++) {
                String line = script.get(i).strip();
                if (run && line.startsWith("mainClass") || build && line.startsWith("id")
                    || deps && line.matches("^(implementation|api|runtimeOnly|testImplementation)\\b.*")) {
                    add(found, gradle, script, i);
                }
            }
        }

        List<String> requirements = lines(root, "requirements.txt");
        for (int i = 0; i < requirements.size(); i++) {
            String line = requirements.get(i).strip();
            // Options and URLs can carry credentials, so only plain requirement lines are shown.
            if ((deps || build) && line.matches("^[A-Za-z0-9][^@:/]*$")) add(found, "requirements.txt", requirements, i);
        }

        if (run) {
            for (String name : List.of("manage.py", "app.py", "main.py", "src/main.py")) {
                List<String> python = lines(root, name);
                int at = first(python, "__main__|\\.run\\(|=\\s*(Flask|FastAPI)\\(");
                if (at < 0) at = first(python, "\\S");
                if (at >= 0) add(found, name, python, at);
            }
            for (String name : List.of("src/index.js", "src/index.ts", "src/main.js", "src/main.ts", "src/main.tsx",
                "src/main.jsx", "src/index.tsx", "index.js", "server.js", "src/pages/index.astro",
                "src/pages/index.tsx", "src/pages/index.js", "app/page.tsx", "astro.config.mjs", "vite.config.ts",
                "vite.config.js", "next.config.js", "next.config.mjs", "main.go")) {
                List<String> source = lines(root, name);
                int at = first(source, "createServer|\\.listen\\(|createRoot|defineConfig|^func main\\(");
                if (at < 0) at = first(source, "^(import|export|const|function)\\b");
                if (at >= 0) add(found, name, source, at);
            }
            javaMains(root, found);
            for (String name : topic == Topic.ENTRY ? pages(root) : List.<String>of()) {
                List<String> source = lines(root, name);
                int at = first(source, "^(import|export|const|function)\\b");
                if (at >= 0) add(found, name, source, at);
            }
            List<String> docker = lines(root, "Dockerfile");
            for (int i = 0; i < docker.size(); i++) {
                // A continued line belongs to another instruction, such as a health check.
                if (docker.get(i).strip().matches("^(CMD|ENTRYPOINT)\\b.*")
                    && (i == 0 || !docker.get(i - 1).strip().endsWith("\\"))) add(found, "Dockerfile", docker, i);
            }
            List<String> compose = lines(root, "docker-compose.yml");
            int services = first(compose, "^services:");
            if (services >= 0) add(found, "docker-compose.yml", compose, services);
        }
        return new ArrayList<>(found);
    }

    private static List<String> pages(Path root) throws IOException {
        Path pages = root.resolve("src/pages");
        if (!Files.isDirectory(pages, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var entries = Files.list(pages)) {
            return entries.map(path -> "src/pages/" + path.getFileName())
                .filter(name -> name.matches(".*\\.(astro|tsx|jsx|ts|js)")).sorted().limit(5).toList();
        }
    }

    private static void javaMains(Path root, Set<EvidenceRetriever.Snippet> found) throws IOException {
        Path sources = root.resolve("src/main/java");
        if (!Files.isDirectory(sources, LinkOption.NOFOLLOW_LINKS)) return;
        List<Path> files;
        try (var walk = Files.walk(sources, 12)) {
            files = walk.filter(path -> path.toString().endsWith(".java")).limit(2000).sorted().toList();
        }
        for (Path file : files) {
            String name = root.relativize(file).toString().replace('\\', '/');
            List<String> source = lines(root, name);
            int at = first(source, "static\\s+void\\s+main\\s*\\(");
            if (at >= 0) add(found, name, source, at);
        }
    }

    private static int first(List<String> lines, String pattern) {
        Pattern wanted = Pattern.compile(pattern);
        for (int i = 0; i < lines.size(); i++) if (wanted.matcher(lines.get(i).strip()).find()) return i;
        return -1;
    }

    private static List<String> lines(Path root, String name) throws IOException {
        Path file = root.resolve(name);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_BYTES) return List.of();
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).lines().toList();
    }

    private static void add(Set<EvidenceRetriever.Snippet> found, String path, List<String> lines, int index) {
        String line = lines.get(index).strip();
        if (line.isEmpty() || line.length() > 300) return;
        found.add(new EvidenceRetriever.Snippet(path, index + 1, index + 1,
            (index + 1) + ": " + lines.get(index) + "\n"));
    }
}
