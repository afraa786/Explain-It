package io.explainit.cli;

import io.explainit.qa.MapAnswers;
import io.explainit.qa.ProjectFactsAnswerer;
import io.explainit.qa.ProjectMap;
import io.explainit.qa.RunCommands;
import io.explainit.cli.QuestionUnderstanding.Intent;
import io.explainit.cli.QuestionUnderstanding.Kind;
import io.explainit.cli.QuestionUnderstanding.Result;
import io.explainit.cli.QuestionUnderstanding.Target;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One chat: understands each question, answers it from the files, and remembers what was asked so
 * that "tell me more", "why" or "2" can follow.
 */
final class Conversation {
    record Reply(String text, boolean rewritable) { }

    private record Cited(String path, List<Integer> lines) { }

    private final FileAnswers files;
    private final QuestionUnderstanding understanding;
    private Result last;
    private Intent topic;
    private Target subject;
    private List<Cited> sources = List.of();
    private int unclear;
    private String previous;
    private int repeats;
    /** Null without a local model: every answer then comes from names and manifests. */
    private CodeExplainer explainer;
    private java.util.function.BooleanSupplier modelReady = () -> false;
    private Runnable reading = () -> { };
    private String codeQuestion;

    Conversation(FileAnswers files, QuestionUnderstanding understanding) {
        this.files = files;
        this.understanding = understanding;
    }

    /** Questions about behaviour go to the local model, with the code, whenever it is ready. */
    void explainWith(CodeExplainer explainer, java.util.function.BooleanSupplier ready, Runnable reading) {
        this.explainer = explainer;
        this.modelReady = ready;
        this.reading = reading;
    }

    /** The model's answer from the code, or null when this is not for the model or it gave none. */
    private String explained(Path root, ProjectMap map, String question, Result result)
        throws IOException, InterruptedException {
        if (explainer == null) return null;
        boolean follows = result.intent() == Intent.FOLLOW_UP;
        String asked = question;
        if (follows) {
            // "why?" or "and if it fails?" carries on from the code just explained; a number opens it.
            if (codeQuestion == null || question.matches("\\s*\\d+\\s*")
                || !question.toLowerCase(Locale.ROOT).matches(".*\\b(why|how|what happens|when)\\b.*")) return null;
            asked = codeQuestion + " " + question;
        } else {
            Target target = result.target();
            boolean named = result.intent() == Intent.EXPLAIN_FILE_OR_SYMBOL && target != null
                && (target.kind() == Kind.FILE || target.kind() == Kind.CLASS || target.kind() == Kind.FUNCTION);
            // A how or why question is about the code, whatever words about technology it uses.
            if (!named && !CodeExplainer.explains(question)) return null;
        }
        if (map.sources().isEmpty() || !modelReady.getAsBoolean()) return null;
        reading.run();
        try {
            String text = explainer.answer(root, map, asked.substring(0, Math.min(1000, asked.length())),
                result.target() == null ? null : result.target().path());
            if (text != null && !follows) codeQuestion = question;
            return text;
        } catch (io.explainit.inference.InferenceException e) {
            return null;
        }
    }

    /** What the last question was taken to mean, for /explain-intent. */
    String explainIntent() {
        if (last == null) return "No question has been asked yet.";
        return String.format(Locale.ROOT, "intent=%s target=%s confidence=%.2f method=%s", last.intent(),
            last.target() == null ? "none" : last.target().kind() + " " + last.target().path(),
            last.confidence(), last.method());
    }

    Result understand(Path folder, String question) throws IOException, InterruptedException {
        Path root = folder.toAbsolutePath().normalize();
        PlainFiles.forget();
        ProjectMap map = files.map(root);
        return understanding.understand(question, targets(root, map));
    }

    /** Classifies without answering, so that /explain-intent can take a question of its own. */
    String explainIntent(Path folder, String question) throws IOException, InterruptedException {
        last = understand(folder, question);
        return explainIntent();
    }

    void forget() {
        last = null;
        topic = null;
        subject = null;
        sources = List.of();
        codeQuestion = null;
    }

    private List<Target> targets(Path root, ProjectMap map) throws IOException {
        List<String> parts = ProjectParts.find(root, map);
        List<String> directories = new ArrayList<>(map.sources().stream().map(ProjectMap.Source::directory)
            .filter(directory -> !directory.isEmpty()).distinct().toList());
        directories.removeAll(parts);
        List<String> others = new ArrayList<>();
        List<String> places = new ArrayList<>(List.of(""));
        places.addAll(parts);
        others.addAll(PlainFiles.list(root).stream().filter(path -> map.source(path) == null).toList());
        for (String part : places) {
            for (String name : List.of("README.md", "package.json", "pom.xml", "manifest.json", "requirements.txt",
                "Dockerfile", "docker-compose.yml")) {
                if (Files.isRegularFile(root.resolve(part).resolve(name))) others.add(ProjectParts.prefix(part) + name);
            }
        }
        return QuestionUnderstanding.targets(parts, directories, map, others);
    }

    Reply answer(Path folder, String question) throws IOException, InterruptedException {
        Path root = folder.toAbsolutePath().normalize();
        PlainFiles.forget();
        ProjectMap map = files.map(root);
        Result result = understanding.understand(question, targets(root, map));
        last = result;
        String explained = explained(root, map, question, result);
        if (explained != null) {
            if (result.intent() != Intent.FOLLOW_UP) remember(result.intent(), result.target(), explained);
            else sources = cited(explained);
            previous = explained;
            return new Reply(explained, false);
        }
        if (result.intent() == Intent.FOLLOW_UP) return followUp(root, map, question, result);
        String text = handle(root, map, question, result.intent(), result.target(), result.words());
        if (text == null) text = unknown(root, map, question);
        text = varied(text);
        remember(result.intent(), result.target(), text);
        boolean rewritable = result.intent() == Intent.PROJECT_OVERVIEW || result.intent() == Intent.ARCHITECTURE
            || result.intent() == Intent.EXPLAIN_FILE_OR_SYMBOL;
        return new Reply(text, rewritable && text.contains(AnswerLayout.SOURCES) && !text.contains(ProjectBrief.LABEL));
    }

    /** An answer with nothing to cite is never printed the same way twice running. */
    private String varied(String text) {
        boolean again = text.equals(previous) && !text.contains(AnswerLayout.SOURCES);
        previous = text;
        if (!again) return text;
        return (repeats++ % 2 == 0 ? "Nothing new on that: " : "Again, the same applies: ")
            + Character.toLowerCase(text.charAt(0)) + text.substring(1);
    }

    private void remember(Intent intent, Target target, String text) {
        List<Cited> cited = cited(text);
        if (!cited.isEmpty()) sources = cited;
        if (intent == Intent.UNKNOWN || intent == Intent.SMALLTALK) return;
        topic = intent;
        subject = target;
    }

    private static final Pattern SOURCE = Pattern.compile("^  \\[(\\d+)\\] (.+?):([\\d,]+)(?:,\\.\\.\\.)?$");

    private static List<Cited> cited(String text) {
        int at = text.indexOf(AnswerLayout.SOURCES);
        if (at < 0) at = text.indexOf(CodeExplainer.HEADER);
        if (at < 0) at = text.indexOf(CodeExplainer.NEAREST);
        if (at < 0) return List.of();
        List<Cited> found = new ArrayList<>();
        text.substring(at).lines().forEach(line -> {
            Matcher match = SOURCE.matcher(line);
            if (match.matches()) {
                found.add(new Cited(match.group(2), java.util.Arrays.stream(match.group(3).split(","))
                    .filter(value -> !value.isEmpty()).map(Integer::parseInt).toList()));
            }
        });
        return found;
    }

    /** "/open 2": more of a cited source than a bare number shows. */
    String openMore(Path folder, int number) throws IOException {
        return open(folder.toAbsolutePath().normalize(), number, 60);
    }

    /** A folder of web pages is answered from its pages, for every question about the whole of it. */
    private String site(Path directory, String prefix, Intent intent) throws IOException {
        if (intent == Intent.SMALLTALK || intent == Intent.FIND_SYMBOL || intent == Intent.COMPARE_PROJECTS) return null;
        StaticSite.Site site = StaticSite.of(directory);
        if (site == null) return null;
        StaticSite.Page first = site.pages().get(0);
        String cite = CodeViews.cite(prefix + first.path(), first.line());
        return switch (intent) {
            case HOW_TO_RUN -> new AnswerLayout().text("No command runs it: these are web pages. Open "
                + prefix + first.path() + " in a browser. " + cite).build();
            case ENTRY_POINTS -> new AnswerLayout().text("Start with " + prefix + first.path() + ": open it in a browser. "
                + cite).build();
            case TECH_STACK, DEPENDENCIES -> {
                List<List<String>> rows = new ArrayList<>();
                rows.add(List.of("HTML", site.pages().size() + " file(s)", cite));
                if (!site.styles().isEmpty()) {
                    rows.add(List.of("CSS", site.styles().size() + " file(s)",
                        CodeViews.cite(prefix + site.styles().get(0), 1)));
                }
                if (!site.scripts().isEmpty()) {
                    rows.add(List.of("JavaScript", site.scripts().size() + " file(s)",
                        CodeViews.cite(prefix + site.scripts().get(0), 1)));
                }
                yield new AnswerLayout().text("Plain web pages: no build manifest declares any dependency.")
                    .section("Languages", rows).build();
            }
            default -> StaticSite.describe(site, prefix);
        };
    }

    /** The handler for an intent; null when there is nothing to say about it. */
    private String handle(Path root, ProjectMap map, String question, Intent intent, Target target, String words)
        throws IOException, InterruptedException {
        List<String> parts = ProjectParts.find(root, map);
        List<String> all = PlainFiles.list(root);
        boolean inPart = target != null && (target.kind() == Kind.PART || target.kind() == Kind.FOLDER);
        String asked = question.toLowerCase(Locale.ROOT);
        if (target == null || inPart) {
            String site = inPart ? site(root.resolve(target.path()), target.path() + "/", intent)
                : site(root, "", intent);
            if (site != null) return site;
        }
        if (intent != Intent.SMALLTALK && all.isEmpty() && !ProjectParts.hasManifest(root) && parts.isEmpty()
            && ProjectParts.readme(root, "") == null) {
            return nothingHere(root, intent);
        }
        return switch (intent) {
            case SMALLTALK -> "I answer questions about the code in this folder, from its files.\nTry: what is this "
                + "project about, how do i run it, where do i start, what tech is used,\n" + example(map, "explain ")
                + ", or where is <name> used.";
            case PROJECT_OVERVIEW, ARCHITECTURE -> {
                if (inPart) yield part(root, map, target.path(), parts);
                if (target != null) yield explain(root, map, question, target, words);
                String body = ProjectParts.several(root, parts) ? overview(root, map, parts)
                    : mostlyUnparsed(map, all) ? plain(root, "", all) : noted(files.explanation(root), all);
                yield withBrief(root, map, body);
            }
            case ENTRY_POINTS -> files.entryPoints(root, inPart ? target.path() : null);
            case HOW_TO_RUN -> run(inPart ? root.resolve(target.path()) : root);
            case TECH_STACK -> technologies(inPart ? root.resolve(target.path()) : root, asked);
            case DEPENDENCIES -> dependencies(inPart ? root.resolve(target.path()) : root, map, question);
            case EXPLAIN_FILE_OR_SYMBOL -> explain(root, map, question, target, words);
            case FIND_SYMBOL -> find(root, map, question, target, words);
            case COMPARE_PROJECTS -> ProjectParts.several(root, parts) ? across(root, parts, question)
                : compare(root, question);
            case LIST_PROJECTS -> ProjectParts.several(root, parts) ? list(root, map, parts)
                : files.facts(root, "what are my projects about");
            case FOLLOW_UP, UNKNOWN -> null;
        };
    }

    private static String nothingHere(Path root, Intent intent) {
        String what = switch (intent) {
            case HOW_TO_RUN -> "There is nothing to run here";
            case ENTRY_POINTS -> "There is no place to start";
            case TECH_STACK, DEPENDENCIES -> "No technology can be named";
            case EXPLAIN_FILE_OR_SYMBOL, FIND_SYMBOL -> "There is no code to look in";
            case PROJECT_OVERVIEW, ARCHITECTURE -> "What this folder is for is unclear";
            default -> "No readable source or text files to answer from";
        };
        return what + ": no source files, manifest or README were found in " + root.getFileName()
            + ".\nRun: explainit chat <your project folder>";
    }

    private static boolean mostlyUnparsed(ProjectMap map, List<String> all) {
        long unparsed = all.stream().filter(path -> !PlainFiles.parsed(path) && !path.endsWith(".css")).count();
        return map.sources().isEmpty() || unparsed > map.sources().size();
    }

    private static String noted(String answer, List<String> all) {
        String note = PlainFiles.notAnalyzed(all);
        if (note == null) return answer;
        int at = answer.indexOf("\n\n" + AnswerLayout.SOURCES);
        String line = "\n\n" + new AnswerLayout().text(note).build();
        return at < 0 ? answer + line : answer.substring(0, at) + line + answer.substring(at);
    }

    /** What can be said of a folder whose language has no symbol parser here. */
    private String plain(Path root, String part, List<String> all) throws IOException {
        List<String> code = PlainFiles.under(all, part);
        AnswerLayout layout = new AnswerLayout();
        ProjectParts.Fact description = ProjectParts.description(root, part, List.of());
        String name = part.isEmpty() ? String.valueOf(root.getFileName()) : part;
        layout.text(description == null ? "What " + name + " is for is unclear: no README or manifest says."
            : description.text() + " " + description.cite());
        if (description == null) {
            List<String> facts = PartProfile.facts(root, files.map(root), part, List.of());
            if (!facts.isEmpty()) layout.gap().block("From its files: " + String.join(" ", facts));
        }
        List<ProjectParts.Fact> madeOf = ProjectParts.madeOf(root, part, code);
        if (!madeOf.isEmpty()) layout.gap().block("Made of: " + cites(madeOf));
        List<List<String>> rows = new ArrayList<>();
        for (String path : PlainFiles.important(root, code, 8)) {
            List<ProjectParts.Fact> headings = path.endsWith(".ipynb") ? PlainFiles.headings(root, path, 2) : List.of();
            rows.add(List.of(path, headings.isEmpty() ? CodeViews.cite(path, 1)
                : ProjectParts.shorten(headings.get(0).text(), 40) + " " + headings.get(0).cite()));
        }
        layout.section("Key parts", rows);
        if (code.isEmpty()) layout.gap().text("No source files were found, so what it does is unclear.");
        String note = PlainFiles.notAnalyzed(code);
        if (note != null) layout.gap().text(note);
        return layout.build();
    }

    /** Commands from the manifests; what has no command is said to have none. */
    private String run(Path directory) throws IOException {
        String found = FileAnswers.commands(RunCommands.of(directory), false);
        List<String> all = PlainFiles.list(directory);
        AnswerLayout extra = new AnswerLayout();
        List<String> parts = new ArrayList<>(List.of(""));
        parts.addAll(ProjectParts.find(directory, files.map(directory)));
        for (String part : parts) {
            List<String> manifest = ProjectParts.lines(directory.resolve(part).resolve("manifest.json"));
            for (int i = 0; i < manifest.size(); i++) {
                if (manifest.get(i).contains("\"manifest_version\"")) {
                    extra.text((part.isEmpty() ? "This" : part) + " is a browser extension: no command runs it; load the "
                        + "folder on the browser's extensions page. " + CodeViews.cite(ProjectParts.prefix(part)
                        + "manifest.json", i + 1));
                }
            }
        }
        boolean none = found.startsWith("How to run this is unknown");
        List<String> notebooks = all.stream().filter(path -> path.endsWith(".ipynb")).limit(4).toList();
        if (none && !notebooks.isEmpty()) {
            extra.text("The work here is in notebooks, which are opened and run in Jupyter:");
            extra.section("Notebooks", notebooks.stream().map(path -> List.of(path, CodeViews.cite(path, 1))).toList());
        } else if (none && all.stream().anyMatch(path -> path.endsWith(".html"))
            && all.stream().allMatch(path -> path.matches(".*\\.(html|css|js|php)"))) {
            String page = all.stream().filter(path -> path.endsWith(".html"))
                .sorted(java.util.Comparator.comparing((String path) -> !path.endsWith("index.html"))).findFirst()
                .orElseThrow();
            extra.text("These are plain web pages: open one in a browser, for example " + page + ". "
                + CodeViews.cite(page, 1));
        }
        String more = extra.build();
        if (more.isEmpty()) return found;
        return none ? more : found + "\n\n" + more;
    }

    /** The projects of the folder with what each is made of and says it is. */
    private String list(Path root, ProjectMap map, List<String> parts) throws IOException {
        List<String> all = PlainFiles.list(root);
        AnswerLayout layout = new AnswerLayout().text("This folder holds " + parts.size() + " projects.").gap()
            .block("Key parts");
        for (String part : parts) {
            List<ProjectParts.Fact> madeOf = ProjectParts.madeOf(root, part, PlainFiles.under(all, part));
            ProjectParts.Fact description = ProjectParts.description(root, part, ProjectParts.files(map, part, parts));
            layout.block("  " + part + (madeOf.isEmpty() ? "" : ": " + cites(madeOf)));
            layout.block("    " + (description == null ? undescribed(root, map, part, parts)
                : description.text() + " " + description.cite()));
        }
        return layout.build();
    }

    /** What stands in for a missing description: facts from the manifest, folders and entry file. */
    private static String undescribed(Path root, ProjectMap map, String part, List<String> parts) throws IOException {
        List<String> facts = PartProfile.facts(root, map, part, parts);
        return facts.isEmpty() ? "It holds no readable source files."
            : "No README describes it. " + String.join(" ", facts);
    }

    /** "which projects use X" and "what do i know", over the same projects the overview names. */
    private String across(Path root, List<String> parts, String question) throws IOException {
        List<String> all = PlainFiles.list(root);
        Map<String, List<ProjectParts.Fact>> users = new LinkedHashMap<>();
        for (String part : parts) {
            for (ProjectParts.Fact fact : ProjectParts.madeOf(root, part, PlainFiles.under(all, part))) {
                users.computeIfAbsent(fact.text(), key -> new ArrayList<>()).add(new ProjectParts.Fact(part, fact.cite()));
            }
        }
        String asked = question.toLowerCase(Locale.ROOT);
        String wanted = users.keySet().stream().filter(name -> (" " + asked.replaceAll("[^a-z0-9#+. ]", " ") + " ")
                .contains(" " + name.toLowerCase(Locale.ROOT) + " ")
                || asked.replaceAll("[^a-z0-9#+]", " ").matches(".*\\b" + java.util.regex.Pattern.quote(
                    FileAnswers.alias(name)) + "\\b.*"))
            .findFirst().orElse(null);
        AnswerLayout layout = new AnswerLayout();
        if (wanted != null) {
            List<ProjectParts.Fact> found = users.get(wanted);
            layout.text("Projects using " + wanted + ": " + found.size() + " of " + parts.size() + ".");
            return layout.section("Key parts", found.stream().map(fact -> List.of(fact.text(), fact.cite())).toList())
                .build();
        }
        Matcher named = Pattern.compile("(?i)\\b(?:use[sd]?|using|written in|built with)\\s+(?:a\\s+)?([\\w.#+-]{2,30})"
            + "(?:\\s+anywhere)?\\s*[?.!]*\\s*$").matcher(question);
        if (named.find() && !named.group(1).matches("(?i)it|them|this|most|folder|here|best")) {
            return "No evidence of " + named.group(1) + " was found in " + parts.size() + " projects.";
        }
        layout.text("Across " + parts.size() + " projects, by how many use it. File evidence is not a measure of skill.");
        return layout.section("Key parts", users.entrySet().stream()
            .sorted((a, b) -> b.getValue().size() - a.getValue().size()).limit(10)
            .map(entry -> List.of(entry.getKey(), String.join(", ", entry.getValue().stream()
                .map(fact -> fact.text() + " " + fact.cite()).toList()))).toList()).build();
    }

    private static String example(ProjectMap map, String before) {
        return map.core().isEmpty() ? before + "<file>"
            : before + map.core().get(0).path().substring(map.core().get(0).path().lastIndexOf('/') + 1);
    }

    private String withBrief(Path root, ProjectMap map, String body) throws IOException {
        if (!Files.exists(ProjectMap.cacheDirectory(root).resolve("brief.json"))) return body;
        String brief = ProjectBrief.cached(root, ProjectBrief.factSheet(root, map));
        if (brief == null) return body;
        AnswerLayout lead = new AnswerLayout().text(ProjectBrief.LABEL + ": " + brief.replaceAll("\\[\\d+\\]", ""));
        return lead.build() + "\n\n" + body;
    }

    private static String cites(List<ProjectParts.Fact> facts) {
        return String.join(", ", facts.stream().map(fact -> fact.text() + " " + fact.cite()).toList());
    }

    /** What the folder is, then what each of its parts is, how they call each other and where they start. */
    private String overview(Path root, ProjectMap map, List<String> parts) throws IOException {
        AnswerLayout layout = new AnswerLayout();
        ProjectParts.Fact about = ProjectParts.readme(root, "");
        List<String> named = parts.stream().map(part -> {
            String manifest = ProjectParts.manifest(root.resolve(part));
            return manifest == null ? part : part + " " + CodeViews.cite(part + "/" + manifest, 1);
        }).toList();
        if (about != null) layout.text(about.text() + " " + about.cite()).gap();
        boolean projects = parts.stream().filter(part -> ProjectParts.hasManifest(root.resolve(part))
            || Files.isRegularFile(root.resolve(part).resolve("README.md"))).count() >= 2;
        layout.text((projects ? "This folder holds " + parts.size() + " projects: " : "Its code is in these folders: ")
            + String.join(", ", named) + ".");
        layout.gap().block("Key parts");
        for (String part : parts.stream().limit(6).toList()) {
            List<ProjectMap.Source> code = ProjectParts.files(map, part, parts);
            List<ProjectParts.Fact> madeOf = ProjectParts.madeOf(root, part,
                PlainFiles.under(PlainFiles.list(root), part));
            layout.block("  " + part + (madeOf.isEmpty() ? "" : ": " + cites(madeOf)));
            ProjectParts.Fact description = ProjectParts.description(root, part, code);
            String unread = PlainFiles.notAnalyzed(PlainFiles.under(PlainFiles.list(root), part));
            layout.block("    " + (description == null ? undescribed(root, map, part, parts)
                : description.text() + " " + description.cite()));
            if (unread != null) layout.block("    " + unread);
            List<ProjectParts.Fact> main = PartProfile.keyFiles(root, map, part, parts);
            if (!main.isEmpty()) layout.block("    Key files: " + cites(main));
            List<ProjectParts.Fact> links = ProjectParts.links(map, code, 3);
            if (!links.isEmpty()) layout.block("    Inside: " + cites(links));
            List<ProjectParts.Fact> starts = ProjectParts.starts(root, part, code);
            if (!starts.isEmpty()) layout.block("    Starts at " + cites(starts.subList(0, 1)));
        }
        List<ProjectParts.Fact> calls = ProjectParts.calls(root, map, parts);
        layout.gap().block(calls.isEmpty() ? "No web call from one project to another was found in the code."
            : "How they fit together: " + cites(calls) + ".");
        return layout.build();
    }

    private String part(Path root, ProjectMap map, String part, List<String> parts) throws IOException {
        List<ProjectMap.Source> code = map.core().stream()
            .filter(source -> source.path().startsWith(part + "/")).toList();
        if (code.isEmpty() && PartProfile.sources(root, part, parts).isEmpty()) {
            return plain(root, part, PlainFiles.list(root));
        }
        AnswerLayout layout = new AnswerLayout();
        ProjectParts.Fact description = ProjectParts.description(root, part, code);
        layout.text(description == null ? part + ": " + undescribed(root, map, part, parts)
            : description.text() + " " + description.cite());
        List<ProjectParts.Fact> madeOf = ProjectParts.madeOf(root, part,
            PlainFiles.under(PlainFiles.list(root), part));
        if (!madeOf.isEmpty()) layout.gap().block("Made of: " + cites(madeOf));
        layout.section("Key parts", CodeViews.keyParts(map, code));
        List<ProjectParts.Fact> main = PartProfile.keyFiles(root, map, part, parts);
        if (!main.isEmpty()) layout.gap().block("Key files: " + cites(main));
        layout.section("How it fits together", CodeViews.flow(map, code, 5));
        List<ProjectParts.Fact> starts = ProjectParts.starts(root, part, code);
        if (!starts.isEmpty()) layout.gap().block("Starts at " + cites(starts));
        for (ProjectParts.Fact call : ProjectParts.calls(root, map, parts)) {
            if (call.text().contains(part)) layout.block(call.text() + " " + call.cite());
        }
        return layout.build();
    }

    private String technologies(Path root, String asked) throws IOException {
        String question = asked.contains("framework") ? "what frameworks are used"
            : asked.contains("database") ? "what databases are used"
            : asked.matches(".*\\blanguages?\\b.*") ? "what languages are used"
            : asked.matches(".*\\btools?\\b.*") ? "what tools are used" : "what is the tech stack";
        String found = files.facts(root, question);
        if (found != null && !found.startsWith("No evidence")) return found;
        List<ProjectParts.Fact> madeOf = ProjectParts.madeOf(root, "", PlainFiles.list(root));
        return madeOf.isEmpty() ? "No technology could be read from the files here."
            : new AnswerLayout().text("This is what the files show.").section("Key parts",
                madeOf.stream().map(fact -> List.of(fact.text(), fact.cite())).toList()).build();
    }

    private String dependencies(Path root, ProjectMap map, String question)
        throws IOException, InterruptedException {
        String manifests = question.toLowerCase(Locale.ROOT).contains("build")
            ? "what is the build tool" : "what are the dependencies";
        String found = ProjectFactsAnswerer.fromManifests(root, manifests);
        if (found != null) return FileAnswers.manifestLines(manifests, found);
        AnswerLayout layout = new AnswerLayout().text("No manifest lists them, so these are the import lines.");
        List<List<String>> rows = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (ProjectMap.Source source : map.sources()) {
            for (ProjectMap.Link imported : source.imports()) {
                if (rows.size() < 20 && !imported.target().contains("./") && seen.add(imported.target())) {
                    rows.add(List.of(ProjectParts.shorten(imported.target(), 60),
                        CodeViews.cite(source.path(), imported.line())));
                }
            }
        }
        return rows.isEmpty() ? "No dependencies were found in manifests or imports."
            : layout.section("Imports", rows).build();
    }

    private String compare(Path root, String question) throws IOException {
        if (FileAnswers.topic(question) == FileAnswers.Topic.PROJECTS_USING) return files.facts(root, question);
        Matcher use = Pattern.compile("(?i)\\b(?:use[sd]?|using|written in|built with|in|with|have|has)\\s+"
            + "(?:a\\s+)?([\\w.#+-]{2,30})\\s*[?.!]*\\s*$").matcher(question);
        if (question.toLowerCase(Locale.ROOT).contains("project") && use.find()
            && !use.group(1).matches("(?i)it|them|this|most|folder|here")) {
            return files.facts(root, "which projects use " + use.group(1));
        }
        return files.facts(root, "what do i know");
    }

    /** The name as typed, for messages about something the folder does not have. */
    private static String typed(String question, String words) {
        if (words == null) return null;
        for (String token : question.split("[^A-Za-z0-9_./-]+")) {
            if (token.length() > 1 && words.contains(token.toLowerCase(Locale.ROOT))) return token;
        }
        return words;
    }

    private String explain(Path root, ProjectMap map, String question, Target target, String words)
        throws IOException {
        if (target != null) {
            if (target.kind() == Kind.PART || target.kind() == Kind.FOLDER) {
                return part(root, map, target.path(), ProjectParts.find(root, map));
            }
            if (target.kind() == Kind.FUNCTION) return symbol(root, map, target);
            ProjectMap.Source source = map.source(target.path());
            if (source != null) return files.explainSource(root, map, source);
            return opening(root, target.path());
        }
        String name = typed(question, words);
        if (name == null) return null;
        if (name.matches("[^\\s]+\\.\\w+") && !name.contains("..") && Files.isRegularFile(root.resolve(name))) {
            return name + " is there, but it is not readable text (an image, an archive or a very large file).";
        }
        List<String> stems = MapAnswers.stems(name.contains(" ") ? name : words);
        if (!name.matches(".*\\.\\w+|.*[a-z][A-Z].*|.*_.*") && !stems.isEmpty()
            && !MapAnswers.matching(map, stems).isEmpty()) {
            return FileAnswers.mechanism(map, stems, words, "");
        }
        if (name.matches(".*\\.\\w+|.*[a-z][A-Z].*|.*_.*")) {
            return FileAnswers.parts(new AnswerLayout()
                .text("No source file or class named " + name + " was found in this folder."), map, false).build();
        }
        return null;
    }

    /** A file without parsed symbols: how it begins, what it imports, and what is not known. */
    private static String opening(Path root, String path) throws IOException {
        List<String> lines = ProjectParts.lines(root.resolve(path));
        if (lines.isEmpty()) return path + " is empty or too large to read, so what it does is unclear.";
        AnswerLayout layout = new AnswerLayout();
        List<List<String>> rows = new ArrayList<>();
        if (path.endsWith(".ipynb")) {
            layout.text(path + " is a notebook. These are its headings.");
            PlainFiles.headings(root, path, 8).forEach(fact -> rows.add(List.of(fact.text(), fact.cite())));
        } else {
            layout.text(path + " has " + lines.size() + " lines. It begins like this.");
        }
        List<String> imported = PlainFiles.imports(root, path, 200).stream().map(row -> row.get(1)).toList();
        for (int i = 0; rows.isEmpty() && i < lines.size(); i++) {
            for (int j = i; j < lines.size() && rows.size() < 8; j++) {
                if (!lines.get(j).isBlank() && !imported.contains(CodeViews.cite(path, j + 1))
                    && !lines.get(j).strip().matches("(//|/\\*|\\*|<\\?php$|\\}+;?$|\\)+;?$).*")) {
                    rows.add(List.of(ProjectParts.shorten(PlainFiles.shown(path, lines.get(j)), 80),
                        CodeViews.cite(path, j + 1)));
                }
            }
        }
        layout.section("Key parts", rows);
        layout.section("Imports", PlainFiles.imports(root, path, 8));
        String note = PlainFiles.language(path) == null ? null : PlainFiles.notAnalyzed(List.of(path));
        if (note != null) layout.gap().text(note);
        return layout.build();
    }

    /** Lines of the other source files that write the name. */
    private static List<List<String>> usages(Path root, ProjectMap map, String name, String declaredIn, int declared,
                                             int limit) throws IOException {
        // A file of an import-based language uses another only when it imports or loads it.
        ProjectMap.Source declaring = map.source(declaredIn);
        java.util.Set<String> linked = new java.util.HashSet<>();
        if (declaring != null) {
            map.usedBy(declaredIn).forEach(link -> linked.add(link.target()));
            PlainFiles.naming(root, declaredIn).forEach(cite -> linked.add(cite.substring(1, cite.lastIndexOf(':'))));
            linked.add(declaredIn);
        }
        boolean wholeFile = declared == 0 && declaredIn.matches(".*\\.(py|js|jsx|ts|tsx|mjs|cjs|java|kt)");
        Pattern wanted = Pattern.compile("(?<![\\w$])" + Pattern.quote(name) + "(?![\\w$])");
        List<List<String>> rows = new ArrayList<>();
        for (String path : PlainFiles.list(root)) {
            List<String> lines = ProjectParts.lines(root.resolve(path));
            if (declaring != null && !linked.contains(path)) {
                // The same word imported from somewhere else is someone else's.
                if (wholeFile || lines.stream().anyMatch(line -> line.matches("\\s*(from\\s|import\\s|.*require\\().*")
                    && wanted.matcher(line).find())) continue;
            }
            boolean documentation = false;
            for (int i = 0; i < lines.size() && rows.size() < limit; i++) {
                if (path.endsWith(".py")) {
                    boolean inside = documentation;
                    int quotes = lines.get(i).split("\"\"\"|'''", -1).length - 1;
                    if (quotes % 2 == 1) documentation = !documentation;
                    if (inside) continue;
                }
                if (path.equals(declaredIn) && (declared == 0 || i + 1 == declared)) continue;
                String line = PlainFiles.shown(path, lines.get(i));
                if (!wanted.matcher(line).find() || line.startsWith("//") || line.startsWith("*")
                    || line.startsWith("#")) continue;
                rows.add(List.of(ProjectParts.shorten(line, 70), CodeViews.cite(path, i + 1)));
            }
        }
        return rows;
    }

    private static final int SHORT = 8;
    private static final int LONG = 20;

    private String symbol(Path root, ProjectMap map, Target target) throws IOException {
        return symbol(root, map, target, SHORT);
    }

    /** A function's declaration and up to {@code shown} lines of it; never the rest of the file. */
    private String symbol(Path root, ProjectMap map, Target target, int shown) throws IOException {
        ProjectMap.Source source = map.source(target.path());
        ProjectMap.Method method = source.methods().stream()
            .filter(value -> value.name().equals(target.name())).findFirst().orElse(null);
        if (method == null) return files.explainSource(root, map, source);
        AnswerLayout layout = new AnswerLayout().text(method.name() + " is a function of " + method.length()
            + " lines in " + source.path() + " " + CodeViews.cite(source.path(), method.line()) + ".");
        List<String> lines = ProjectParts.lines(root.resolve(source.path()));
        ProjectParts.Fact comment = ProjectParts.comment(lines, source.path(), method.line());
        if (comment != null) layout.gap().text("Its comment: " + comment.text() + " " + comment.cite());
        List<List<String>> body = new ArrayList<>();
        int end = Math.min(lines.size(), method.line() - 1 + method.length());
        for (int i = method.line() - 1; i < end && i <= method.line() - 1 + shown; i++) {
            if (!lines.get(i).isBlank()) {
                body.add(List.of(ProjectParts.shorten(lines.get(i).strip(), 76), CodeViews.cite(source.path(), i + 1)));
            }
        }
        layout.section("Declaration", body);
        List<List<String>> used = usages(root, map, method.name(), source.path(), method.line(), 8);
        if (used.isEmpty()) layout.gap().text("Who calls it: no other line in the source files names it.");
        layout.section("Who calls it", used);
        java.util.Set<String> declared = new java.util.HashSet<>();
        map.sources().forEach(other -> {
            other.methods().forEach(value -> declared.add(value.name()));
            declared.add(other.type());
        });
        declared.remove(method.name());
        List<List<String>> calls = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        Pattern call = Pattern.compile("(?<![\\w$])([A-Za-z_$][\\w$]*)\\s*\\(");
        for (int i = method.line() - 1; i < end && calls.size() < 8; i++) {
            Matcher match = call.matcher(lines.get(i).replaceAll("(//|#).*", ""));
            while (match.find()) {
                if (declared.contains(match.group(1)) && seen.add(match.group(1))) {
                    calls.add(List.of(match.group(1), CodeViews.cite(source.path(), i + 1)));
                }
            }
        }
        if (calls.isEmpty()) layout.gap().text("What it calls: nothing declared in this folder.");
        layout.section("What it calls", calls);
        return layout.gap().text("/open 1 shows more.").build();
    }

    /** "tell me more" about one file or class: what a file declares, or how a class begins. Never a whole file. */
    private String moreOf(Path root, ProjectMap map, Target target) throws IOException {
        List<String> lines = ProjectParts.lines(root.resolve(target.path()));
        ProjectMap.Source source = map.source(target.path());
        if (source == null) return null;
        if (target.kind() != Kind.CLASS) return new AnswerLayout().block(MapAnswers.explain(map, target.path())).build();
        int from = Math.max(0, source.typeLine() - 1);
        List<List<String>> rows = new ArrayList<>();
        for (int i = from; i < lines.size() && i <= from + LONG; i++) {
            if (!lines.get(i).isBlank()) {
                rows.add(List.of(ProjectParts.shorten(AnswerLayout.ascii(lines.get(i).strip()), 76),
                    CodeViews.cite(target.path(), i + 1)));
            }
        }
        AnswerLayout layout = new AnswerLayout().text("How " + source.type() + " begins, in " + target.path() + ".");
        return layout.section("Declaration", rows).gap().text("/open 1 shows more.").build();
    }

    private String find(Path root, ProjectMap map, String question, Target target, String words) throws IOException {
        if (target != null && target.kind() == Kind.FUNCTION) return symbol(root, map, target);
        if (target != null && (target.kind() == Kind.FILE || target.kind() == Kind.CLASS)) {
            ProjectMap.Source source = map.source(target.path());
            String name = source == null ? target.name() : target.kind() == Kind.CLASS ? source.type()
                : target.name().replaceFirst("\\.[a-z]+$", "");
            AnswerLayout layout = new AnswerLayout().text(name + " is defined in " + target.path() + " "
                + CodeViews.cite(target.path(), source == null ? 1 : source.typeLine()) + ".");
            List<List<String>> used = usages(root, map, name, target.path(), 0, 10);
            if (used.isEmpty()) layout.gap().text("No other source file names it.");
            return layout.section("Used by", used).build();
        }
        if (target != null) return part(root, map, target.path(), ProjectParts.find(root, map));
        String name = typed(question, words);
        if (name == null) return null;
        if (!name.contains(" ") && name.matches(".*\\.\\w+|.*[a-z][A-Z].*|.*_.*")) {
            List<List<String>> used = usages(root, map, name, "", 0, 10);
            if (!used.isEmpty()) {
                return new AnswerLayout().text("No file or function is named " + name + "; these lines write it.")
                    .section("Key parts", used).build();
            }
        }
        // A name written like code that no line contains is simply not here.
        if (!name.contains(" ") && name.matches(".*_.*|.*[a-z][A-Z].*|.*\\.\\w+")) {
            return "No file, function or line in the source files names " + name + ".";
        }
        List<String> stems = MapAnswers.stems(words);
        LiveSearch.Result search = LiveSearch.run(root, words);
        if (!search.strong() && !stems.isEmpty() && !MapAnswers.matching(map, stems).isEmpty()) {
            return FileAnswers.mechanism(map, stems, words, "Closest match. ");
        }
        if (search.strong()) return new AnswerLayout().block(search.text()).build();
        // The exact word, in whatever language the files are written.
        List<List<String>> written = name.contains(" ") ? List.of() : usages(root, map, name, "", 0, 10);
        return written.isEmpty() ? null : new AnswerLayout()
            .text("Functions are not analyzed for this language; these lines write " + name + ".")
            .section("Key parts", written).build();
    }

    /** Keyword search as the last resort, then a question back that differs from the one before. */
    private String unknown(Path root, ProjectMap map, String question) throws IOException {
        LiveSearch.Result search = LiveSearch.run(root, question);
        if (!search.readable() && map.sources().isEmpty()) {
            return "No readable source or text files were found in " + root
                + ".\nRun: explainit chat <your project folder>";
        }
        if (search.strong() && !MapAnswers.stems(question).isEmpty()) {
            return new AnswerLayout().block(search.text()).build();
        }
        String first = example(map, "explain ");
        String second = map.core().size() < 2 ? "how is it structured"
            : "where is " + map.core().get(1).type() + " used";
        return switch (unclear++ % 3) {
            case 0 -> "I am not sure what you mean. Do you mean: what this project does, how to run it,\n"
                + "or where it starts?";
            case 1 -> "That is still not clear to me. Try one of these: \"" + first + "\", \"" + second
                + "\",\nor \"what tech is used\".";
            default -> "I cannot match that to the code. Pick one: \"how is it structured\", \"what are the\n"
                + "dependencies\", or \"list my projects\".";
        };
    }

    // ---- follow-ups ----

    private Reply followUp(Path root, ProjectMap map, String question, Result result)
        throws IOException, InterruptedException {
        String words = result.words() == null ? "" : result.words();
        if (words.matches("\\d+")) return new Reply(open(root, Integer.parseInt(words), 15), false);
        if (words.startsWith("why") || words.equals("how so")) {
            return new Reply(evidence(root), false);
        }
        String text;
        if (words.startsWith("about ")) {
            Intent intent = topic == null || topic == Intent.COMPARE_PROJECTS || topic == Intent.LIST_PROJECTS
                || topic == Intent.PROJECT_OVERVIEW || topic == Intent.ARCHITECTURE
                ? Intent.EXPLAIN_FILE_OR_SYMBOL : topic;
            text = handle(root, map, question, intent, result.target(), words.substring(6));
            if (text != null) remember(intent, result.target(), text);
        } else if (words.matches(".*\\b(?:it|that|this|one)\\b.*") && !words.matches(".*\\bmore\\b.*")) {
            Target target = subject != null ? subject : null;
            if (target == null && sources.size() > 0 && topic != Intent.PROJECT_OVERVIEW && topic != null) {
                String path = sources.get(0).path();
                if (map.source(path) != null) target = new Target(Kind.FILE, path, path);
            }
            Intent intent = target == null ? Intent.PROJECT_OVERVIEW : Intent.EXPLAIN_FILE_OR_SYMBOL;
            text = handle(root, map, question, intent, target, null);
            if (text != null) remember(intent, target, text);
        } else {
            text = more(root, map);
            if (text != null) remember(topic, subject, text);
        }
        return new Reply(varied(text != null ? text
            : "There is nothing more to add to that. Ask about a file, a function or how to run it."), false);
    }

    /** The longer form of the last answer. */
    private String more(Path root, ProjectMap map) throws IOException, InterruptedException {
        if (topic == null) return null;
        if (subject != null && subject.kind() == Kind.FUNCTION && map.source(subject.path()) != null) {
            return symbol(root, map, subject, LONG);
        }
        if (subject != null && (subject.kind() == Kind.FILE || subject.kind() == Kind.CLASS)) {
            return moreOf(root, map, subject);
        }
        if (subject != null) {
            return Files.isRegularFile(root.resolve(subject.path())) ? null
                : part(root, map, subject.path(), ProjectParts.find(root, map));
        }
        return switch (topic) {
            case PROJECT_OVERVIEW -> new AnswerLayout().block(MapAnswers.core(map)).build();
            case ARCHITECTURE -> new AnswerLayout().block(MapAnswers.core(map)).build();
            case HOW_TO_RUN -> FileAnswers.commands(RunCommands.of(root), true);
            case ENTRY_POINTS -> FileAnswers.commands(RunCommands.of(root), false);
            case TECH_STACK, COMPARE_PROJECTS, LIST_PROJECTS -> {
                List<String> parts = ProjectParts.find(root, map);
                yield ProjectParts.several(root, parts) ? list(root, map, parts)
                    : files.facts(root, "what are my projects about");
            }
            case DEPENDENCIES -> technologies(root, "tech stack");
            default -> null;
        };
    }

    private String open(Path root, int number, int length) throws IOException {
        if (number < 1 || number > sources.size()) {
            return sources.isEmpty() ? "There is no earlier source to open. Ask a question first."
                : sources.size() == 1 ? "The last answer has only source 1."
                : "The last answer has sources 1 to " + sources.size() + ".";
        }
        Cited cited = sources.get(number - 1);
        Path file = root.resolve(cited.path()).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return "That file can no longer be read: " + cited.path();
        }
        List<String> lines = ProjectParts.lines(file);
        int from = Math.max(1, Math.min(cited.lines().get(0) - 4, lines.size() - length + 1));
        StringBuilder text = new StringBuilder("[").append(number).append("] ").append(cited.path());
        for (int i = from; i <= Math.min(lines.size(), from + length - 1); i++) {
            text.append('\n').append(String.format(Locale.ROOT, "%s%4d  ", cited.lines().contains(i) ? ">" : " ", i))
                .append(ProjectParts.shorten(AnswerLayout.ascii(lines.get(i - 1).replace("\t", "    ")), 88));
        }
        return text.toString();
    }

    /** "why": the lines the last answer rests on. */
    private String evidence(Path root) throws IOException {
        if (sources.isEmpty()) return "There is no earlier answer to explain. Ask a question first.";
        StringBuilder text = new StringBuilder("The last answer rests on these lines (type a number to open one):");
        for (int number = 1; number <= Math.min(6, sources.size()); number++) {
            Cited cited = sources.get(number - 1);
            List<String> lines = ProjectParts.lines(root.resolve(cited.path()));
            int line = cited.lines().get(0);
            if (line > lines.size()) continue;
            text.append("\n  [").append(number).append("] ").append(cited.path()).append(':').append(line)
                .append("\n      ").append(ProjectParts.shorten(AnswerLayout.ascii(lines.get(line - 1).strip()), 88));
        }
        return text.toString();
    }
}
