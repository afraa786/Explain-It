package io.explainit.cli;

import io.explainit.inference.InferenceException;
import io.explainit.qa.MapAnswers;
import io.explainit.qa.ProjectMap;
import io.explainit.qa.ProjectFactsAnswerer;
import io.explainit.qa.ProjectModules;
import io.explainit.qa.QuestionAnswerer;
import io.explainit.qa.RunCommands;
import io.explainit.qa.Summary;
import io.explainit.util.FileScanResult;
import io.explainit.util.FileTraversal;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.ObjectMapper;

/**
 * Answers technology, overview and portfolio questions from the scan inventory and the files
 * themselves. Needs no index, no embeddings and no model. Every other question goes to the next
 * answerer unchanged.
 */
final class FileAnswers implements QuestionAnswerer {
    enum Topic { TECHNOLOGIES, OVERVIEW, PROJECTS_USING, STRENGTHS, ABOUT, LOGIC, EXPLAIN, HOW }

    static final String LABEL = AnswerLayout.SOURCES;
    static final String MODEL_HEADING = "Additional (model)";
    private static final Duration SCAN_TIMEOUT = Duration.ofSeconds(30);
    private static final long MAX_BYTES = 1024 * 1024;

    /** Words that may follow a question without changing what it asks. */
    private static final String FILLER = "(?:\\s+(?:are|is|do|does|did|used|use|uses|using|being|in|of|for|on|this|the|my|our"
        + "|these|it|we|i|you|here|project|projects|repo|repository|codebase|code|app|application|folder|have|has"
        + "|built|with|written|all|main|overall|programming))*\\s*[?.!]*\\s*";
    private static final Pattern TECHNOLOGIES = Pattern.compile("(?i)^\\s*(?:(?:what|which)(?:'s|\\s+is|\\s+are)?"
        + "(?:\\s+(?:the|all))?|list|show)(?:\\s+(?:the|all|me))*\\s+(?:programming\\s+)?"
        + "(?:languages?|technolog(?:y|ies)|frameworks?|tools|databases?|tech\\s*stack|stack)"
        + "(?:\\s+(?:and|,)\\s*(?:languages?|technolog(?:y|ies)|frameworks?|tools|databases?))*" + FILLER + "$"
        + "|^\\s*what(?:'s|\\s+is|\\s+are)?\\s+(?:this|it|the\\s+project|this\\s+project|this\\s+repo)\\s+"
        + "(?:built|written|made)\\s+(?:with|in|using)\\s*[?.!]*\\s*$");
    private static final Pattern OVERVIEW = Pattern.compile("(?i)^\\s*(?:"
        + "(?:(?:what(?:'s|\\s+is|\\s+are)?|describe|explain|show|summari[sz]e|give\\s+me)\\s+)?(?:(?:the|a|an|me)\\s+)*"
        + "(?:(?:project|code|overall|high[- ]level)\\s+)?(?:architecture|structure|layout|overview)"
        + "|what\\s+does\\s+(?:this|the|my)\\s+(?:project|repo|repository|codebase|app|code)\\s+do"
        + "|what(?:'s|\\s+is)\\s+this(?:\\s+(?:project|repo|repository|codebase|app))?(?:\\s+about)?"
        + "|(?:describe|explain|summari[sz]e)\\s+(?:this|the|my)\\s+(?:project|repo|repository|codebase|app))"
        + FILLER + "$");
    private static final Pattern PROJECTS_USING = Pattern.compile("(?i)^\\s*(?:(?:which|what)\\s+(?:of\\s+)?"
        + "(?:(?:my|the|these)\\s+)?projects?\\s+|which\\s+(?=(?:use|uses|are|have)\\b))(?:(?:use|uses|using|used|have"
        + "|has|include|includes|contain|contains|are|is)\\s+)(?:(?:written|built|made)\\s+)?"
        + "(?:(?:in|with|on|using)\\s+)?(?:a\\s+)?(?<technology>[\\w.#+ /-]{1,40}?)\\s*[?.!]*\\s*$");
    private static final Pattern ABOUT = Pattern.compile("(?i)^\\s*(?:what\\s+(?:are|is)\\s+(?:all\\s+(?:of\\s+)?)?"
        + "(?:my|these|the)\\s+projects?\\s+(?:about|for)|what\\s+do\\s+(?:my|these|the)\\s+projects\\s+do"
        + "|(?:list|show|describe|summari[sz]e)\\s+(?:all\\s+)?(?:(?:my|these|the)\\s+)?projects)\\s*[?.!]*\\s*$");
    private static final Pattern LOGIC = Pattern.compile("(?i)\\b(?:(?:main|core|business|key)\\s+"
        + "(?:logic|code|parts?|modules?|implementation|functionality)|how\\s+(?:does\\s+(?:it|this|the\\s+"
        + "(?:app|tool|project|code))|is\\s+(?:it|this)|it)\\s+(?:work|works|implemented|built))\\b");
    private static final Pattern EXPLAIN = Pattern.compile("(?i)^\\s*(?:(?:please\\s+)?(?:explain|describe|summari[sz]e)\\s+"
        + "(?:the\\s+)?(?:file\\s+|class\\s+)?(?<a>[\\w$./\\\\-]+)(?:\\s+(?:class|file))?"
        + "|what\\s+does\\s+(?:the\\s+)?(?<b>[\\w$./\\\\-]+)(?:\\s+(?:class|file))?\\s+do)\\s*[?.!]*\\s*$");
    private static final Pattern HOW = Pattern.compile("(?i)^\\s*(?:how\\s+(?:does|do|is|are)\\s+(?<how>.{2,60}?)\\s+"
        + "(?<verb>works?|done|implemented|verified|validated|handled|computed|calculated|generated|ranked|stored|saved"
        + "|checked|processed|built|created)|where\\s+(?:is|are|does|do)\\s+(?<where>.{2,60}?))\\s*[?.!]*\\s*$");
    private static final Set<String> PRONOUNS = Set.of("this", "it", "that", "the", "code", "project", "repo");
    private static final Pattern STRENGTHS = Pattern.compile("(?i)^\\s*(?:what\\s+(?:do\\s+i|am\\s+i)\\s+"
        + "(?:know|use|good|experienced|familiar|skilled)\\b.{0,30}"
        + "|(?:what|which)\\s+(?:technolog(?:y|ies)|languages?|skills)\\s+(?:do\\s+i|have\\s+i|am\\s+i)\\b.{0,40}"
        + "|(?:what(?:'s|\\s+is|\\s+are)\\s+)?my\\s+(?:skills|experience|strengths|top\\s+\\w+|strongest\\b.{0,20}))"
        + "\\s*[?.!]*\\s*$");

    private final QuestionAnswerer next;
    private final Map<Path, BoundedScan.Outcome> scans = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Path, ProjectMap> maps = new java.util.concurrent.ConcurrentHashMap<>();

    FileAnswers(QuestionAnswerer next) {
        this.next = next;
    }

    @Override
    public Answer answer(Path project, String question) throws IOException, InferenceException, InterruptedException {
        return answer(project, question, List.of());
    }

    @Override
    public Answer answer(Path project, String question, List<Turn> history)
        throws IOException, InferenceException, InterruptedException {
        Topic topic = topic(question);
        String facts = topic == Topic.LOGIC || topic == Topic.EXPLAIN || topic == Topic.HOW
            || topic == Topic.ABOUT ? null : facts(project, question);
        if (facts == null) return next.answer(project, question, history);
        String additional = additional(project, question, history);
        return new Answer(Status.ANSWERED, additional == null ? facts : facts + "\n\n" + additional);
    }

    /**
     * Model statements to add below an overview answer, or null for other topics. Only statements the
     * validator accepted are shown; a failing or absent model costs one line, never the answer above.
     */
    String additional(Path project, String question, List<Turn> history)
        throws IOException, InterruptedException {
        if (topic(question) != Topic.OVERVIEW) return null;
        try {
            Answer answer = next.answer(project, question, history);
            if (answer.status() == Status.ANSWERED) return MODEL_HEADING + ":\n" + answer.text();
            // After a timeout the retrieved evidence, labelled as unverified, is still worth showing.
            return answer.text().contains("timed out") ? MODEL_HEADING + ": the model timed out.\n" + answer.text()
                : MODEL_HEADING + ": no statement could be verified.";
        } catch (InferenceException e) {
            return MODEL_HEADING + ": unavailable. " + SetupHint.chat(e);
        } catch (IOException e) {
            return MODEL_HEADING + ": unavailable. " + e.getMessage();
        }
    }

    private static String named(Matcher explain) {
        return explain.group("a") != null ? explain.group("a") : explain.group("b");
    }

    /** Topics where a model's summary adds something to what the files already say. */
    static boolean wantsModel(Topic topic) {
        return topic == Topic.OVERVIEW || topic == Topic.LOGIC || topic == Topic.EXPLAIN
            || topic == Topic.HOW;
    }

    /** Forgets cached scans, after the files or the index changed. */
    void refresh() {
        scans.clear();
        maps.clear();
    }

    static Topic topic(String question) {
        if (question == null || question.length() > 200) return null;
        if (STRENGTHS.matcher(question).matches()) return Topic.STRENGTHS;
        if (TECHNOLOGIES.matcher(question).matches()) return Topic.TECHNOLOGIES;
        if (OVERVIEW.matcher(question).matches()) return Topic.OVERVIEW;
        if (PROJECTS_USING.matcher(question).matches()) return Topic.PROJECTS_USING;
        if (ABOUT.matcher(question).matches()) return Topic.ABOUT;
        if (LOGIC.matcher(question).find()) return Topic.LOGIC;
        if (ProjectFactsAnswerer.handles(question)) return null;
        Matcher explain = EXPLAIN.matcher(question);
        if (explain.matches() && !PRONOUNS.contains(named(explain).toLowerCase(Locale.ROOT))) return Topic.EXPLAIN;
        if (HOW.matcher(question).matches()) return Topic.HOW;
        return null;
    }

    /** The answer read from files, or null when this is not a question the files can answer. */
    String facts(Path folder, String question) throws IOException {
        Topic topic = topic(question);
        if (topic == null || !Files.isDirectory(folder)) return null;
        Path root = folder.toAbsolutePath().normalize();
        if (topic == Topic.OVERVIEW || topic == Topic.LOGIC) return explanation(root);
        if (topic == Topic.EXPLAIN) return explain(root, question);
        if (topic == Topic.HOW) return how(root, question);
        ProjectInventory.Inventory inventory = scan(root).inventory();
        if (inventory.projects().isEmpty()) return null;
        return switch (topic) {
            case TECHNOLOGIES -> technologies(root, inventory, question);
            case STRENGTHS -> new AnswerLayout().block(strengths(root, inventory) + about(root, inventory)).build();
            case ABOUT -> new AnswerLayout().block(about(root, inventory).strip()).build();
            default -> {
                Matcher match = PROJECTS_USING.matcher(question);
                yield match.matches() ? new AnswerLayout()
                    .block(projectsUsing(root, inventory, match.group("technology").strip())).build() : null;
            }
        };
    }

    private BoundedScan.Outcome scan(Path root) {
        return scans.computeIfAbsent(root, path -> {
            var analyzer = BoundedScan.analyzer(SCAN_TIMEOUT);
            return BoundedScan.run(path, 4, 50, SCAN_TIMEOUT, analyzer, analyzer,
                new PrintWriter(Writer.nullWriter()));
        });
    }

    /** The answer for any question, without an index or a model; never empty. */
    String reply(Path folder, String question) throws IOException, InterruptedException {
        Path root = folder.toAbsolutePath().normalize();
        if (RunCommands.asks(question)) return commands(RunCommands.of(root), false);
        if (ProjectFactsAnswerer.handles(question)) {
            String found = ProjectFactsAnswerer.fromManifests(root, question);
            if (found != null) return manifestLines(question, found);
        }
        String facts = facts(root, question);
        if (facts != null) return facts;
        ProjectMap map = map(root);
        List<String> stems = MapAnswers.stems(question);
        String named = stems.isEmpty() ? null : MapAnswers.about(map, stems);
        LiveSearch.Result search = LiveSearch.run(root, question);
        if (named != null && !search.strong()) return mechanism(map, stems, "Closest match. ");
        if (search.strong()) return new AnswerLayout().block(search.text()).build();
        if (!search.readable() && map.sources().isEmpty()) {
            return "No readable source or text files were found in " + root
                + ".\nRun: explainit chat <your project folder>";
        }
        AnswerLayout layout = new AnswerLayout()
            .text("Nothing in the files matches that closely, so this is what the project contains.");
        if (search.text() != null) layout.gap().block(search.text());
        return parts(layout, map).build();
    }

    ProjectMap map(Path root) throws IOException {
        ProjectMap map = maps.get(root.toAbsolutePath().normalize());
        if (map == null) {
            map = ProjectMap.load(root);
            maps.put(root.toAbsolutePath().normalize(), map);
        }
        return map;
    }

    /** Reads the folder ahead of the first question. */
    void prepare(Path folder) throws IOException {
        Path root = folder.toAbsolutePath().normalize();
        map(root);
        scan(root);
    }

    /** Headline, a few plain lines, the key parts and how they use each other. */
    private String explanation(Path root) throws IOException {
        ProjectMap map = map(root);
        AnswerLayout layout = new AnswerLayout();
        List<String> summary = new ArrayList<>();
        String described = description(root);
        if (described == null) {
            layout.text(map.sources().isEmpty()
                ? "What this folder does is unclear: no README, manifest or functions were found."
                : "What this project is for is unclear: no README or manifest says.");
        } else {
            Matcher quoted = README_QUOTE.matcher(described);
            if (quoted.matches()) {
                String[] sentences = quoted.group(1).split("(?<=[.!?])\\s+(?=[A-Z])", 2);
                layout.text(sentences[0] + " " + quoted.group(2));
                if (sentences.length > 1) summary.add(sentences[1]);
            } else {
                layout.text(described);
            }
        }
        // The rest of a long description is left out when the parts need the room.
        List<CodeViews.Group> groups = CodeViews.groups(map);
        String chain = CodeViews.chain(map, groups.stream().flatMap(group -> group.files().stream()).toList());
        String start = start(root, map);
        if (!groups.isEmpty()) summary.clear();
        groups.stream().limit(2).forEach(group -> summary.add(CodeViews.purpose(group.files().get(0), group.role())));
        if (groups.isEmpty()) {
            map.core().stream().limit(2).forEach(source -> summary.add(CodeViews.purpose(source, "")));
            chain = CodeViews.chain(map, map.core());
        }
        if (chain != null) summary.add("Flow: " + chain + ".");
        if (start != null) summary.add("It is started from " + start + ".");
        if (!summary.isEmpty()) layout.gap().summary(summary, 5);
        return parts(layout, map).build();
    }

    private static final Pattern README_QUOTE = Pattern.compile("The README says: \"(.*)\" (\\[[^\\]]+\\])\\.");

    private static AnswerLayout parts(AnswerLayout layout, ProjectMap map) {
        List<List<String>> rows = CodeViews.keyParts(map);
        layout.section("Key parts", rows);
        // Too few files to group: they are still named.
        if (rows.isEmpty()) {
            layout.section("Main files", map.core().stream().limit(4).map(source -> List.of(source.type(),
                CodeViews.cite(source.path(), source.typeLine()))).toList());
        }
        return layout.section("How it fits together", CodeViews.flow(map, CodeViews.named(map, rows), 5));
    }

    /** "how does X work": the files named after X, their methods, and the references between them. */
    private static String mechanism(ProjectMap map, List<String> stems, String lead) {
        List<ProjectMap.Source> matches = MapAnswers.matching(map, stems);
        String words = "\"" + String.join("\", \"", stems) + "\"";
        AnswerLayout layout = new AnswerLayout().text(lead + "Code named after " + words + " is mainly in "
            + String.join(", ", matches.stream().limit(3).map(ProjectMap.Source::type).toList()) + ".");
        layout.gap().summary(List.of("These are matched by file, folder and method names.",
            "What happens inside those methods is unclear from names alone; start reading at "
                + CodeViews.cite(matches.get(0).path(), matches.get(0).typeLine()) + "."), 5);
        layout.section("Key parts", matches.stream().map(source -> List.of(source.type(),
            String.join(", ", MapAnswers.methodNames(source, stems, 3)),
            CodeViews.cite(source.path(), source.typeLine()))).toList());
        return layout.section("How it fits together", CodeViews.flow(map, matches, 5)).build();
    }

    private String explain(Path root, String question) throws IOException {
        Matcher match = EXPLAIN.matcher(question);
        if (!match.matches()) return null;
        String name = named(match);
        ProjectMap map = map(root);
        ProjectMap.Source source = MapAnswers.find(map, name);
        if (source == null) {
            // Only something that looks like a file or class name is reported as missing.
            return name.matches(".*\\.\\w+|.*[a-z][A-Z].*") ? parts(new AnswerLayout()
                .text("No source file or class named " + name + " was found in this folder."), map).build() : null;
        }
        String where = CodeViews.cite(source.path(), source.typeLine());
        AnswerLayout layout = new AnswerLayout().text(source.type() + " is " + source.codeLines()
            + " lines of code" + (source.packageName().isEmpty() ? "" : " in package " + source.packageName())
            + " " + where + ".");
        List<ProjectMap.Source> uses = source.uses().stream().map(use -> map.source(use.target())).toList();
        layout.gap().summary(List.of("It declares " + source.methods().size() + " method(s).",
            "It uses " + uses.size() + " other file(s) of this folder and is used by "
                + map.usedBy(source.path()).size() + "."), 5);
        List<String> methods = MapAnswers.methodNames(source, List.of(), 6);
        if (!methods.isEmpty()) {
            layout.section("Key methods", methods.stream().map(method -> List.of(method)).toList());
            if (source.methods().size() > methods.size()) {
                layout.text("  " + (source.methods().size() - methods.size()) + " more (/verbose lists them).");
            }
        }
        List<List<String>> links = new ArrayList<>();
        source.uses().stream().limit(4).forEach(use -> links.add(List.of(source.type(),
            "-> " + map.source(use.target()).type(), CodeViews.cite(source.path(), use.line()))));
        map.usedBy(source.path()).stream().limit(4).forEach(user -> links.add(List.of(
            map.source(user.target()).type(), "-> " + source.type(), CodeViews.cite(user.target(), user.line()))));
        return layout.section("How it fits together", links).build();
    }

    private String how(Path root, String question) throws IOException {
        Matcher match = HOW.matcher(question);
        if (!match.matches()) return null;
        String words = match.group("how") != null ? match.group("how") : match.group("where");
        String verb = match.group("verb");
        if (verb != null && !verb.matches("(?i)works?|done|implemented|built|handled|processed|created")) {
            words += " " + verb;
        }
        List<String> stems = MapAnswers.stems(words);
        if (stems.isEmpty() || MapAnswers.matching(map(root), stems).isEmpty()) return null;
        return mechanism(map(root), stems, "");
    }

    private static final Pattern COMMAND = Pattern.compile("^  (.*?)  (?:->  (.*?)  )?(?:\\((.*?)\\)  )?(\\[[^\\]]+\\])$");

    /** The run commands as aligned rows, one block per folder. */
    /** With several folders, install and one run command each; {@code all} shows every command. */
    private static String commands(String found, boolean all) {
        AnswerLayout layout = new AnswerLayout();
        List<String> lines = found.lines().toList();
        if (lines.size() < 2) return layout.text(found).build();
        boolean brief = !all && folders(lines) > 1;
        layout.text(brief ? "Install and run commands for each folder. /verbose lists the rest."
            : "These commands install, run and test the project.");
        List<String> folders = lines.stream().filter(line -> line.startsWith("In "))
            .map(line -> line.startsWith("In the folder itself") ? "the folder itself"
                : line.substring(3, line.indexOf(" (cd "))).toList();
        layout.gap().summary(List.of("Each command is read from a manifest or a start file.",
            "Commands were found in: " + String.join(", ", folders) + "."), 5);
        String title = null;
        List<List<String>> rows = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            Matcher row = COMMAND.matcher(line);
            if (line.startsWith("In ")) {
                if (title != null) layout.section(title, brief ? usual(rows) : rows);
                title = line.startsWith("In the folder itself") ? "In this folder" : line.replaceAll(":$", "");
                rows = new ArrayList<>();
            } else if (row.matches()) {
                String note = row.group(2) != null ? "-> " + shorten(row.group(2), 44)
                    : row.group(3) != null ? "(" + row.group(3) + ")" : "";
                rows.add(List.of(row.group(1), note, row.group(4)));
            } else {
                rows.add(List.of(line.strip()));
            }
        }
        if (title != null) layout.section(title, brief ? usual(rows) : rows);
        return layout.build();
    }

    private static long folders(List<String> lines) {
        return lines.stream().filter(line -> line.startsWith("In ")).count();
    }

    /** The install command and the one most likely used to run: dev or start, then build. */
    private static List<List<String>> usual(List<List<String>> rows) {
        List<List<String>> kept = new ArrayList<>();
        rows.stream().filter(row -> row.get(0).matches(".*\\binstall\\b.*")).findFirst().ifPresent(kept::add);
        for (String wanted : List.of(".* run dev", ".* run start", ".*spring-boot:run", ".*bootRun", "python .*",
            "(go|cargo|gradle\\S*) run.*", ".* run build", ".* (package|build)( .*)?", "node .*", "java .*")) {
            var found = rows.stream().filter(row -> row.get(0).matches(wanted)).findFirst();
            if (found.isPresent()) {
                kept.add(found.get());
                break;
            }
        }
        return kept.isEmpty() ? rows.stream().limit(2).toList() : kept;
    }

    private static final Pattern MANIFEST_LINE = Pattern.compile("^\\[?([^\\[\\]]+?):(\\d+)-\\d+\\]?  (.*)$");

    /** Entry point, build and dependency lines: what the line says, and which file it is from. */
    private static String manifestLines(String question, String found) {
        String asked = question.toLowerCase(Locale.ROOT);
        String kind = asked.contains("entry") ? "Entry points" : asked.contains("build") ? "Build setup"
            : "Dependencies";
        List<List<String>> rows = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (String line : found.lines().skip(1).toList()) {
            Matcher match = MANIFEST_LINE.matcher(line);
            if (!match.matches()) {
                notes.add(line);
                continue;
            }
            String file = match.group(1).substring(match.group(1).lastIndexOf('/') + 1);
            rows.add(List.of(file, shorten(match.group(3), 60),
                CodeViews.cite(match.group(1), Integer.parseInt(match.group(2)))));
        }
        AnswerLayout layout = new AnswerLayout().text(kind + ", as written in the project files.");
        layout.section(kind, rows);
        notes.forEach(layout::text);
        return layout.build();
    }

    private static String shorten(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 3) + "...";
    }

    /** The long form of an answer, for /verbose; null when there is nothing more to show. */
    String details(Path folder, String question) throws IOException {
        Topic topic = topic(question);
        Path root = folder.toAbsolutePath().normalize();
        if (RunCommands.asks(question)) {
            String found = RunCommands.of(root);
            return folders(found.lines().toList()) > 1 ? "Full detail:\n" + commands(found, true) : null;
        }
        if (topic == null) return null;
        if (topic == Topic.OVERVIEW) return overview(root);
        if (topic == Topic.LOGIC) return MapAnswers.core(map(root));
        Matcher match = EXPLAIN.matcher(question);
        if (topic == Topic.EXPLAIN && match.matches()) return MapAnswers.explain(map(root), named(match));
        if (topic == Topic.HOW && (match = HOW.matcher(question)).matches()) {
            List<String> stems = MapAnswers.stems(match.group("how") != null ? match.group("how") : match.group("where"));
            return stems.isEmpty() ? null : MapAnswers.about(map(root), stems);
        }
        return null;
    }

    /** One line per project: its folder and the first line of its README. */
    private static String about(Path root, ProjectInventory.Inventory inventory) throws IOException {
        StringBuilder text = new StringBuilder("\nProjects (").append(inventory.projects().size()).append("):");
        for (ProjectInventory.Project project : inventory.projects()) {
            String languages = String.join(", ", project.languages().keySet());
            text.append("\n  ").append(name(root, project.path()))
                .append(languages.isEmpty() ? "" : " (" + languages + ")").append(": ")
                .append(introduction(directory(root, project.path()), project.path()));
        }
        return text.toString();
    }

    private static Path directory(Path root, String project) {
        return project.equals(".") ? root : root.resolve(project);
    }

    private static String introduction(Path directory, String project) {
        try {
            List<String> readme = lines(directory.resolve("README.md"));
            for (int i = 0; i < readme.size(); i++) {
                if (!prose(readme.get(i))) continue;
                String prefix = project.equals(".") ? "" : project + "/";
                return clean(readme.get(i), 140) + " [" + prefix + "README.md:" + (i + 1) + "-" + (i + 1) + "]";
            }
        } catch (IOException e) {
            // An unreadable README is reported like a missing one.
        }
        return "no README description";
    }

    private static void readme(Path root, StringBuilder text) throws IOException {
        List<String> readme = lines(root.resolve("README.md"));
        int start = 0;
        while (start < readme.size() && !prose(readme.get(start))) start++;
        int end = start;
        while (end + 1 < readme.size() && end - start < 3 && prose(readme.get(end + 1))) end++;
        // An introduction ending in a colon continues in the list below it.
        if (start < readme.size() && readme.get(end).strip().endsWith(":")) {
            int next = end + 1;
            while (next < readme.size() && readme.get(next).isBlank()) next++;
            while (next < readme.size() && next - start < 8 && !readme.get(next).isBlank()) end = next++;
        }
        if (start < readme.size()) {
            text.append("\nREADME [README.md:").append(start + 1).append('-').append(end + 1).append("]: ")
                .append(clean(String.join(" ", readme.subList(start, end + 1)), 500));
        }
    }

    private String technologies(Path root, ProjectInventory.Inventory inventory, String question) throws IOException {
        AnswerLayout layout = new AnswerLayout();
        String asked = question.toLowerCase(Locale.ROOT);
        boolean everything = asked.contains("technolog") || asked.contains("stack") || asked.contains("built")
            || asked.contains("written") || asked.contains("made");
        List<List<String>> counted = new ArrayList<>();
        Map<String, List<ProjectInventory.Use>> languages = inventory.technologies().get("Languages");
        if ((everything || asked.contains("language")) && languages != null) {
            inventory.languages().entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .forEach(entry -> counted.add(List.of(entry.getKey(), entry.getValue() + " file(s)",
                    cite(root, "Languages", entry.getKey(), languages.get(entry.getKey())))));
        }
        Map<String, List<List<String>>> sections = new java.util.LinkedHashMap<>();
        for (String category : inventory.technologies().keySet()) {
            if (category.equals("Languages")) continue;
            String key = category.toLowerCase(Locale.ROOT);
            boolean wanted = everything || key.startsWith("framework") && asked.contains("framework")
                || key.startsWith("database") && asked.contains("database")
                || (key.equals("tools") || key.equals("build tools") || key.equals("ci") || key.equals("testing"))
                && asked.contains("tool");
            if (!wanted) continue;
            List<List<String>> rows = new ArrayList<>();
            inventory.technologies().get(category).forEach((name, uses) -> {
                String citation = cite(root, category, name, uses);
                if (!citation.isEmpty()) rows.add(List.of(name, citation));
            });
            if (!rows.isEmpty()) sections.put(category, rows);
        }
        if (counted.isEmpty() && sections.isEmpty()) {
            return layout.text("No evidence of that was found in the scanned manifests and files.").build();
        }
        if (counted.isEmpty()) {
            layout.text("This is what the manifests and files show.");
        } else {
            layout.text("The code is mostly " + counted.get(0).get(0) + ".");
            layout.gap().summary(List.of(counted.size() + " language(s) were found, ranked by file count.",
                "Each row cites one example file."), 5);
        }
        layout.section("Languages", counted);
        sections.forEach(layout::section);
        return layout.build();
    }

    private String strengths(Path root, ProjectInventory.Inventory inventory) {
        StringBuilder text = new StringBuilder(LABEL).append("\nAcross ").append(inventory.projects().size())
            .append(" project(s), ranked by number of projects. File evidence is not a measure of skill.");
        for (String category : List.of("Languages", "Frameworks", "Databases", "Testing", "Build tools", "Tools")) {
            Map<String, List<ProjectInventory.Use>> items = inventory.technologies().get(category);
            if (items == null) continue;
            text.append('\n').append(category).append(':');
            items.entrySet().stream().sorted(Comparator
                    .<Map.Entry<String, List<ProjectInventory.Use>>>comparingInt(entry -> entry.getValue().size())
                    .thenComparingInt(entry -> inventory.languages().getOrDefault(entry.getKey(), 0)).reversed())
                .limit(5).forEach(entry -> {
                    text.append("\n  ").append(entry.getKey()).append(" - ").append(entry.getValue().size())
                        .append(" project(s)");
                    Integer files = category.equals("Languages") ? inventory.languages().get(entry.getKey()) : null;
                    if (files != null) text.append(", ").append(files).append(" file(s)");
                    entry.getValue().stream().limit(3).forEach(use -> text.append("\n    ")
                        .append(name(root, use.project())).append(' ')
                        .append(cite(root, category, entry.getKey(), List.of(use))));
                });
        }
        return text.toString();
    }

    private String projectsUsing(Path root, ProjectInventory.Inventory inventory, String technology) {
        String wanted = alias(technology);
        StringBuilder text = new StringBuilder(LABEL);
        for (Map.Entry<String, Map<String, List<ProjectInventory.Use>>> category : inventory.technologies().entrySet()) {
            for (Map.Entry<String, List<ProjectInventory.Use>> item : category.getValue().entrySet()) {
                if (!alias(item.getKey()).equals(wanted)) continue;
                text.append("\nProjects using ").append(item.getKey()).append(" (").append(item.getValue().size())
                    .append(" of ").append(inventory.projects().size()).append("):");
                item.getValue().forEach(use -> text.append("\n  ").append(name(root, use.project())).append(' ')
                    .append(cite(root, category.getKey(), item.getKey(), List.of(use)))
                    .append(' ').append(introduction(directory(root, use.project()), use.project())));
                return text.toString();
            }
        }
        return text.append("\nNo evidence of ").append(technology.replaceAll("\\p{Cntrl}", " "))
            .append(" was found in ").append(inventory.projects().size()).append(" scanned project(s).").toString();
    }

    private static String alias(String name) {
        String key = name.toLowerCase(Locale.ROOT).replaceAll("[\\s.-]", "");
        return switch (key) {
            case "spring", "springboot" -> "springboot";
            case "node", "nodejs" -> "javascript";
            case "js" -> "javascript";
            case "ts" -> "typescript";
            case "postgres", "postgresql" -> "postgresql";
            case "mongo", "mongodb" -> "mongodb";
            case "express", "expressjs" -> "expressjs";
            case "tailwind", "tailwindcss" -> "tailwindcss";
            case "next", "nextjs" -> "nextjs";
            case "reactjs" -> "react";
            case "csharp" -> "c#";
            default -> key;
        };
    }

    private static String name(Path root, String project) {
        return project.equals(".") ? String.valueOf(root.getFileName()) : project;
    }

    /** "[path:line-line]" for the first use that a real line can be found for, or an empty string. */
    private String cite(Path root, String category, String technology, List<ProjectInventory.Use> uses) {
        if (uses == null) return "";
        for (ProjectInventory.Use use : uses) {
            Path directory = use.project().equals(".") ? root : root.resolve(use.project());
            String prefix = use.project().equals(".") ? "" : use.project() + "/";
            try {
                if (category.equals("Languages")) {
                    String example = example(directory, technology);
                    if (example != null) return "[" + prefix + example + ":1-1]";
                    continue;
                }
                String evidence = use.evidence();
                if (evidence.startsWith("analyzer:")) continue;
                int detail = evidence.indexOf(" (");
                int list = evidence.indexOf(", ");
                String path = detail >= 0 ? evidence.substring(0, detail)
                    : list >= 0 ? evidence.substring(0, list) : evidence;
                String needle = detail >= 0 ? evidence.substring(detail + 2, evidence.indexOf(')', detail)) : "";
                int line = line(directory.resolve(path), needle);
                if (line > 0) return "[" + prefix + path + ":" + line + "-" + line + "]";
            } catch (IOException | RuntimeException e) {
                // A file that cannot be read is not cited.
            }
        }
        return "";
    }

    private static String example(Path directory, String language) throws IOException {
        FileScanResult files = new FileTraversal(BoundedScan.policy(SCAN_TIMEOUT)).scan(directory);
        return files.getFiles().stream().map(file -> files.relativePath(file).replace('\\', '/'))
            .filter(path -> language.equals(ProjectInventory.LANGUAGES
                .get(path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT))))
            // Prefer application sources to tests and configuration.
            .sorted(Comparator.<String, Boolean>comparing(path -> !path.contains("src/main/") && !path.startsWith("src/"))
                .thenComparing(path -> path.toLowerCase(Locale.ROOT).contains("test"))
                .thenComparing(path -> path))
            .findFirst().orElse(null);
    }

    private static List<String> lines(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_BYTES) return List.of();
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).lines().toList();
    }

    /** 1-based line containing the text, or the first non-blank line for an empty text; 0 if none. */
    private static int line(Path file, String text) throws IOException {
        List<String> lines = lines(file);
        String wanted = text.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).isBlank() && lines.get(i).toLowerCase(Locale.ROOT).contains(wanted)) return i + 1;
        }
        return 0;
    }

    private static final Map<String, String> ROLES = Map.ofEntries(
        Map.entry("src", "source code"), Map.entry("src/main/java", "Java application sources"),
        Map.entry("src/test", "tests"), Map.entry("src/pages", "pages (routes)"),
        Map.entry("src/components", "UI components"), Map.entry("client", "front end"),
        Map.entry("server", "back end"), Map.entry("cloud", "cloud services"),
        Map.entry("cloud/worker", "cloud worker"), Map.entry("bin", "command-line launchers"),
        Map.entry("scripts", "build and helper scripts"), Map.entry("test", "tests"), Map.entry("tests", "tests"),
        Map.entry("public", "static assets"), Map.entry("static", "static assets"), Map.entry("docs", "documentation"));

    private static final Pattern NOTABLE = Pattern.compile("(?i)^(spring-boot-starter[\\w-]*|react|vite|astro|next|vue"
        + "|svelte|express|flask|django|fastapi|sqlite[\\w-]*|better-sqlite3|ollama|openai|@anthropic-ai/.*|langchain.*"
        + "|tailwindcss|mongoose|pg|postgresql|prisma|picocli|wrangler|hono|@nestjs/core)$");

    /** Three to five sentences, each from a cited fact: what it says it is, what names suggest, the flow. */
    private String paragraph(Path root) throws IOException {
        List<String> sentences = new ArrayList<>();
        String described = description(root);
        ProjectMap map = map(root);
        if (described != null) sentences.add(described);
        sentences.addAll(Summary.overall(map));
        String start = start(root, map);
        if (start != null) sentences.add("It is started from " + start + ".");
        if (described == null) {
            sentences.add("No README or manifest description says what it is for, so its purpose beyond the names "
                + "is unclear.");
        }
        return sentences.isEmpty() ? "What this folder does is unclear: no README, manifest or functions were found."
            : String.join(" ", sentences.stream().limit(5).toList());
    }

    /** The README's first paragraph, else what a manifest says, else null. */
    private static String description(Path root) throws IOException {
        List<String> readme = lines(root.resolve("README.md"));
        for (int i = 0; i < readme.size(); i++) {
            if (!prose(readme.get(i))) continue;
            int end = i;
            while (end + 1 < readme.size() && end - i < 3 && prose(readme.get(end + 1))) end++;
            if (readme.get(end).strip().endsWith(":")) {
                int next = end + 1;
                while (next < readme.size() && readme.get(next).isBlank()) next++;
                while (next < readme.size() && next - i < 8 && !readme.get(next).isBlank()) end = next++;
            }
            String value = clean(AnswerLayout.plain(String.join(" ", readme.subList(i, end + 1).stream()
                .map(line -> line.strip().replaceFirst("^(?:[-*+]|\\d+\\.)\\s+", "; ")).toList())), 300)
                // A list after a colon reads as one sentence.
                .replaceAll("\\s+", " ").replaceAll(":\\s*; ", ": ").replaceAll("\\.\\s*; ", "; ")
                .replaceFirst("^; ", "");
            // A list may follow; only the sentences before it are quoted.
            int stop = value.lastIndexOf('.');
            if (stop > 40) value = value.substring(0, stop + 1);
            else if (!value.endsWith(".")) value = value.replaceAll("[:;,]$", "") + ".";
            return "The README says: \"" + value + "\" [README.md:" + (i + 1) + "-" + (end + 1) + "].";
        }
        for (String module : ProjectModules.find(root)) {
            String prefix = module.isEmpty() ? "" : module + "/";
            List<String> manifest = lines(root.resolve(prefix + "package.json"));
            for (int i = 0; i < manifest.size(); i++) {
                Matcher match = Pattern.compile("^\\s*\"description\"\\s*:\\s*\"([^\"]{5,200})\"").matcher(manifest.get(i));
                if (match.find()) {
                    return "Its manifest describes it as \"" + match.group(1) + "\" [" + prefix + "package.json:"
                        + (i + 1) + "-" + (i + 1) + "].";
                }
            }
        }
        for (String module : ProjectModules.find(root)) {
            String prefix = module.isEmpty() ? "" : module + "/";
            for (var entry : Map.of("package.json", "JavaScript", "pom.xml", "Java Maven", "build.gradle", "Gradle",
                "requirements.txt", "Python", "pyproject.toml", "Python", "go.mod", "Go").entrySet()) {
                List<String> manifest = lines(root.resolve(prefix + entry.getKey()));
                if (manifest.isEmpty()) continue;
                List<String> notable = new ArrayList<>();
                for (int i = 0; i < manifest.size() && notable.size() < 3; i++) {
                    Matcher match = Pattern.compile("^\\s*(?:\"([^\"]+)\"\\s*:|<artifactId>([^<]+)<|([A-Za-z0-9_.-]+))")
                        .matcher(manifest.get(i));
                    if (!match.find()) continue;
                    String name = match.group(1) != null ? match.group(1)
                        : match.group(2) != null ? match.group(2) : match.group(3);
                    if (NOTABLE.matcher(name).matches()) notable.add(name);
                }
                return "It is a " + entry.getValue() + " project" + (notable.isEmpty() ? ""
                    : " that lists " + String.join(", ", notable)) + " [" + prefix + entry.getKey() + ":1-1].";
            }
        }
        return null;
    }

    /** A start file, preferring the one named as a command-line or server entry. */
    private static String start(Path root, ProjectMap map) throws IOException {
        List<String> found = new ArrayList<>();
        for (String module : ProjectModules.find(root)) {
            String prefix = module.isEmpty() ? "" : module + "/";
            ProjectFactsAnswerer.entryPoints(module.isEmpty() ? root : root.resolve(module)).stream()
                .filter(value -> value.path().matches(".*\\.(java|kt|js|jsx|ts|tsx|py|go|cs|rs)")
                    && !value.path().contains(".config.") && !value.path().startsWith("scripts/"))
                .forEach(value -> found.add(prefix + value.path() + ":" + value.startLine() + "-" + value.endLine()));
        }
        for (String module : ProjectModules.find(root)) {
            String main = mainScript(root, module);
            if (main != null) found.add(main);
        }
        return found.stream().min(Comparator.comparing((String value) -> !ENTRY_NAME.matcher(value).find())
                .thenComparing(value -> !value.contains("Cli")))
            .map(value -> value.substring(value.lastIndexOf('/') + 1, value.lastIndexOf(':')) + " [" + value + "]")
            .orElse(null);
    }

    /** Start files by their usual names; a component that is merely exported is not one. */
    private static final Pattern ENTRY_NAME = Pattern.compile(
        "(?i)(^|/)(main|index|app|server|cli|manage|__main__|program|\\w*Application|\\w*Cli)\\.\\w+:");

    /** The file package.json names as "main", cited at its first line. */
    private static String mainScript(Path root, String module) throws IOException {
        String prefix = module.isEmpty() ? "" : module + "/";
        for (String line : lines(root.resolve(prefix + "package.json"))) {
            Matcher match = Pattern.compile("^\\s*\"main\"\\s*:\\s*\"(?:\\./)?([\\w./-]+\\.[cm]?[jt]sx?)\"").matcher(line);
            if (match.find() && !lines(root.resolve(prefix + match.group(1))).isEmpty()) {
                return prefix + match.group(1) + ":1-1";
            }
        }
        return null;
    }

    private String overview(Path root) throws IOException {
        StringBuilder text = new StringBuilder("Full detail:");
        readme(root, text);

        text.append("\nModules:");
        ObjectMapper mapper = new ObjectMapper();
        for (String module : ProjectModules.find(root)) {
            Path directory = module.isEmpty() ? root : root.resolve(module);
            String prefix = module.isEmpty() ? "" : module + "/";
            List<String> facts = new ArrayList<>();
            Set<String> dependencies = new LinkedHashSet<>();
            for (String manifest : List.of("package.json", "pom.xml", "build.gradle", "build.gradle.kts",
                "requirements.txt", "pyproject.toml", "go.mod")) {
                List<String> content = lines(directory.resolve(manifest));
                if (content.isEmpty()) continue;
                String language = manifest.equals("package.json")
                    ? Files.exists(directory.resolve("tsconfig.json")) ? "TypeScript" : "JavaScript"
                    : manifest.equals("requirements.txt") || manifest.equals("pyproject.toml") ? "Python"
                    : manifest.equals("go.mod") ? "Go" : "Java";
                String build = manifest.equals("package.json") ? "npm" : manifest.equals("pom.xml") ? "Maven"
                    : manifest.startsWith("build.gradle") ? "Gradle" : manifest.equals("go.mod") ? "Go modules" : "pip";
                facts.add("language " + language + ", build tool " + build + " [" + prefix + manifest + ":1-1]");
                Set<String> declared = manifest.equals("package.json")
                    ? declared(mapper, String.join("\n", content)) : null;
                boolean inDependency = false;
                for (int i = 0; i < content.size(); i++) {
                    String line = content.get(i).strip();
                    if (line.equals("<dependency>")) inDependency = true;
                    if (line.equals("</dependency>")) inDependency = false;
                    Matcher match = (manifest.equals("package.json") ? Pattern.compile("^\"([^\"]+)\"\\s*:")
                        : manifest.equals("pom.xml") ? Pattern.compile("^<artifactId>\\s*([^<\\s]+)")
                        : manifest.startsWith("build.gradle") ? Pattern.compile("['\"][\\w.-]+:([\\w.-]+)")
                        : Pattern.compile("^([A-Za-z0-9_.-]+)")).matcher(line);
                    if (!match.find() || !NOTABLE.matcher(match.group(1)).matches()) continue;
                    if (manifest.equals("pom.xml") && !inDependency && !line.contains("spring-boot")) continue;
                    if (declared != null && !declared.contains(match.group(1))) continue;
                    if (dependencies.size() < 8) {
                        dependencies.add(match.group(1) + " [" + prefix + manifest + ":" + (i + 1) + "-" + (i + 1) + "]");
                    }
                }
            }
            if (facts.isEmpty()) continue;
            text.append("\n  ").append(module.isEmpty() ? root.getFileName() + " (root)" : module);
            facts.forEach(fact -> text.append("\n    ").append(fact));
            if (!dependencies.isEmpty()) {
                text.append("\n    depends on ").append(String.join(", ", dependencies));
            }
            ProjectFactsAnswerer.entryPoints(directory).stream()
                .filter(value -> !value.path().endsWith(".json") && !value.path().endsWith(".xml")
                    && !value.path().startsWith("docker"))
                .limit(3).forEach(value -> text.append("\n    entry ").append(prefix).append(value.path())
                    .append(':').append(value.startLine()).append('-').append(value.endLine()));
        }

        text.append('\n').append(MapAnswers.core(map(root)));

        text.append("\nLayout:");
        Set<String> directories = new LinkedHashSet<>();
        try (var entries = Files.list(root)) {
            entries.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                .map(path -> path.getFileName().toString())
                .filter(name -> !name.startsWith(".") && !io.explainit.discovery.ProjectRootFinder.SKIPPED_NAMES
                    .contains(name.toLowerCase(Locale.ROOT)) || name.equals("bin"))
                .sorted().limit(12).forEach(directories::add);
        }
        for (String nested : List.of("src/main/java", "src/pages", "src/components", "cloud/worker")) {
            if (Files.isDirectory(root.resolve(nested), LinkOption.NOFOLLOW_LINKS)) directories.add(nested);
        }
        directories.removeIf(name -> name.equals("test") || name.equals("tests") || name.equals("scripts"));
        for (String directory : directories) {
            String file = representative(root.resolve(directory));
            if (file == null) continue;
            text.append("\n  ").append(directory).append('/');
            if (ROLES.containsKey(directory)) text.append(" - ").append(ROLES.get(directory));
            text.append(" [").append(directory).append('/').append(file).append(":1-1]");
        }
        return text.toString();
    }

    private static Set<String> declared(ObjectMapper mapper, String json) {
        Set<String> names = new LinkedHashSet<>();
        try {
            var tree = mapper.readTree(json);
            names.addAll(tree.path("dependencies").propertyNames());
            names.addAll(tree.path("devDependencies").propertyNames());
        } catch (tools.jackson.core.JacksonException e) {
            // An invalid manifest declares nothing.
        }
        return names;
    }

    private static boolean prose(String line) {
        String value = line.strip();
        return !value.isEmpty() && !value.startsWith("#") && !value.startsWith("!") && !value.startsWith("[")
            && !value.startsWith("<") && !value.startsWith("```") && !value.startsWith("|") && !value.startsWith("---");
    }

    private static String clean(String value, int max) {
        String result = value.replaceAll("\\p{Cntrl}", " ").strip();
        return result.length() <= max ? result : result.substring(0, max) + "...";
    }

    /** One non-empty, non-sensitive file that shows what the directory holds. */
    private static String representative(Path directory) throws IOException {
        FileScanResult files = new FileTraversal(BoundedScan.policy(SCAN_TIMEOUT)).scan(directory);
        return files.getFiles().stream()
            .filter(file -> !files.isSensitiveFile(file))
            .map(file -> files.relativePath(file).replace('\\', '/'))
            .filter(path -> !path.startsWith(".") && !path.contains("/.")
                && (path.matches(".*\\.(java|kt|js|jsx|ts|tsx|py|go|cs|rs|astro|vue|svelte|md|json|html|css|toml)")))
            // Code shows a directory's purpose better than its notes.
            .sorted(Comparator.comparing((String path) -> path.endsWith(".md"))
                .thenComparingInt(path -> path.split("/").length).thenComparing(path -> path))
            .findFirst().orElse(null);
    }
}
