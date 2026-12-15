package io.explainit.cli;

import io.explainit.discovery.ProjectRootFinder;
import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.IndexedProject;
import io.explainit.inference.LocalInference;
import io.explainit.inference.OllamaClient;
import io.explainit.inference.InferenceException;
import io.explainit.inference.InferenceProviders;
import io.explainit.inference.LocalInferenceConfiguration;
import io.explainit.qa.GroundedAnswerService;
import io.explainit.qa.HybridEvidenceRetriever;
import io.explainit.qa.IndexUnavailableException;
import io.explainit.qa.QuestionAnswerer;
import io.explainit.qa.WorkspaceEvidenceRetriever;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "chat", mixinStandardHelpOptions = true,
    description = "Ask about the projects and code in a folder. Needs no index and no model.")
public final class ChatCommand implements Callable<Integer> {
    @Parameters(index = "0", arity = "0..1", paramLabel = "PROJECTS_FOLDER",
        description = "Folder with one or more projects (default: current directory).")
    private Path folder = Path.of(".");

    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;
    private static final int DEFAULT_TIMEOUT_SECONDS = 150;
    private static final String COMMANDS = "Commands: /help /index /scan /projects /model /verbose /exit";
    private static final Pattern REINDEX = Pattern.compile("(?i)^\\s*(?:please\\s+)?(?:re-?index(?:ing)?|retry\\s+indexing"
        + "|index\\s+(?:again|this|the\\s+folder|the\\s+project)|run\\s+(?:the\\s+)?index)"
        + "(?:\\s+(?:again|now|please|this|the\\s+project))*\\s*[.!?]*\\s*$");

    private final Supplier<QuestionAnswerer> answerer;
    private final Reader input;
    private final Supplier<String> preflight;
    private final Supplier<IndexCommand> indexer;
    private boolean verbose;
    private java.util.function.BiConsumer<PrintWriter, FileAnswers> startup = (out, files) -> { };
    private Rewriter rewriter;
    private final java.util.concurrent.atomic.AtomicInteger generation = new java.util.concurrent.atomic.AtomicInteger();
    private Thread rewriting;
    private QuestionUnderstanding.Embedder embedder;
    private QuestionUnderstanding.Chooser chooser;
    private java.util.function.BiConsumer<Path, FileAnswers> briefing = (root, files) -> { };
    private CodeExplainer explainer;
    private Conversation conversation;
    private QuestionUnderstanding understanding;

    /** Optional plain wording of an answer already shown; it says what happened either way. */
    interface Rewriter {
        ModelRewrite.Outcome rewrite(String facts, Runnable started) throws InterruptedException;
    }

    private volatile String summaryStatus = "not attempted";

    public ChatCommand() {
        this(() -> new FileAnswers(new io.explainit.qa.ProjectFactsAnswerer(new GroundedAnswerService(
            new WorkspaceEvidenceRetriever(HybridEvidenceRetriever.create(new CodeIndexService())),
            InferenceProviders.chat(),
            () -> LocalInferenceConfiguration.fromEnvironment().model()))), new InputStreamReader(System.in),
            () -> preflight(System.getenv(), new OllamaClient()), IndexCommand::new);
        this.startup = (out, files) -> {
            FirstRunTip.show(out);
            warmModel(out);
            prepare(files);
            background(files);
        };
        if ("local".equalsIgnoreCase(System.getenv().getOrDefault("EXPLAINIT_AI_PROVIDER", "local"))) {
            this.embedder = new OllamaIntent.Vectors();
            this.chooser = new OllamaIntent.Chooser(() -> preflight.get() == null);
            this.explainer = new CodeExplainer(new OllamaIntent.CodeVectors(), (system, user) -> {
                OllamaClient.deadline(Instant.now().plus(timeout(System.getenv("EXPLAINIT_CHAT_TIMEOUT"))));
                try {
                    return new OllamaClient().explain(LocalInferenceConfiguration.fromEnvironment().model(),
                        system, user);
                } finally {
                    OllamaClient.deadline(null);
                }
            });
            this.briefing = (root, files) -> OllamaIntent.brief(root, files, preflight.get() == null,
                timeout(System.getenv("EXPLAINIT_CHAT_TIMEOUT")));
        }
        this.rewriter = (facts, started) -> {
            if (!"local".equalsIgnoreCase(System.getenv().getOrDefault("EXPLAINIT_AI_PROVIDER", "local"))
                || preflight.get() != null) return ModelRewrite.Outcome.skipped("model unavailable");
            // An interrupted check reports no problem; it must not start the model.
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            started.run();
            Duration limit = timeout(System.getenv("EXPLAINIT_CHAT_TIMEOUT"));
            OllamaClient.deadline(Instant.now().plus(limit));
            try {
                return ModelRewrite.of(facts, new OllamaClient(), LocalInferenceConfiguration.fromEnvironment().model(),
                    limit);
            } finally {
                OllamaClient.deadline(null);
            }
        };
    }

    /** Reads the folder ahead of the first question. Chat adds no files to it. */
    private void prepare(FileAnswers files) {
        try {
            if (files != null) files.prepare(folder);
        } catch (IOException | RuntimeException e) {
            // The first question reads the folder again and reports any problem.
        }
    }

    /** Example vectors, then the project brief: both beside the prompt, neither awaited. */
    private void background(FileAnswers files) {
        QuestionUnderstanding ready = understanding;
        Path root = folder.toAbsolutePath().normalize();
        Thread thread = new Thread(() -> {
            try {
                if (ready != null) ready.prepare();
                if (files != null && explainer != null) explainer.prepare(root, files.map(root));
                if (files != null) briefing.accept(root, files);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException | LinkageError e) {
                // All of it is optional; rules and keywords still understand the question.
            }
        }, "chat-prepare");
        thread.setDaemon(true);
        thread.start();
    }

    /** One line and a model switch when the default is missing and another model is installed. */
    static String useInstalledModel(java.util.Map<String, String> env, LocalInference ollama) {
        if (!env.getOrDefault("EXPLAINIT_MODEL", "").isBlank()) return null;
        try {
            String fallback = LocalInferenceConfiguration.fallback(ollama.listModels()).orElse(null);
            if (fallback == null) return null;
            LocalInferenceConfiguration.useFallback(fallback);
            return "Model " + LocalInferenceConfiguration.DEFAULT_MODEL + " not found, using " + fallback
                + ". Run: ollama pull " + LocalInferenceConfiguration.DEFAULT_MODEL;
        } catch (InferenceException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** Loads the local model in the background; any problem is reported later by the preflight. */
    private static void warmModel(PrintWriter out) {
        if (!"local".equalsIgnoreCase(System.getenv().getOrDefault("EXPLAINIT_AI_PROVIDER", "local"))) return;
        // Startup waits for this one call, so an unresponsive Ollama may cost two seconds, not more.
        String switched = useInstalledModel(System.getenv(), new OllamaClient(
            java.net.URI.create("http://127.0.0.1:11434"), Duration.ofSeconds(1), Duration.ofSeconds(2)));
        if (switched != null) out.println(switched);
        Thread thread = new Thread(() -> {
            try {
                new OllamaClient().warm(LocalInferenceConfiguration.fromEnvironment().model());
            } catch (InferenceException | IllegalArgumentException e) {
                // The first question says what is wrong and how to fix it.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "chat-warm");
        thread.setDaemon(true);
        thread.start();
    }

    ChatCommand(Supplier<QuestionAnswerer> answerer, Reader input) {
        this(answerer, input, () -> null, IndexCommand::new);
    }

    ChatCommand(Supplier<QuestionAnswerer> answerer, Reader input, Supplier<String> preflight,
                Supplier<IndexCommand> indexer) {
        this.answerer = answerer;
        this.input = input;
        this.preflight = preflight;
        this.indexer = indexer;
    }

    /** One line saying how to make the local model usable, or null when it already is. */
    static String preflight(java.util.Map<String, String> env, LocalInference ollama) {
        if (!"local".equalsIgnoreCase(env.getOrDefault("EXPLAINIT_AI_PROVIDER", "local"))) return null;
        String model = LocalInferenceConfiguration.fromEnvironment().model();
        try {
            return ollama.listModels().stream().anyMatch(value -> OllamaClient.matchesModel(model, value.name()))
                ? null : "Model " + model + " not found. Run: ollama pull " + model;
        } catch (InferenceException e) {
            return "Ollama is not responding. Install it from https://ollama.com/download, then run: ollama serve";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    static Duration timeout(String configured) {
        try {
            int seconds = configured == null ? DEFAULT_TIMEOUT_SECONDS : Integer.parseInt(configured.strip());
            return Duration.ofSeconds(seconds > 0 ? seconds : DEFAULT_TIMEOUT_SECONDS);
        } catch (NumberFormatException e) {
            return Duration.ofSeconds(DEFAULT_TIMEOUT_SECONDS);
        }
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        PrintWriter err = spec.commandLine().getErr();
        if (!Files.isDirectory(folder)) {
            err.println("ERROR: Projects folder does not exist or is not a directory.");
            return 2;
        }
        QuestionAnswerer service = answerer.get();
        FileAnswers files = service instanceof FileAnswers value ? value : null;
        List<QuestionAnswerer.Turn> history = new ArrayList<>();
        BufferedReader reader = new BufferedReader(input);
        understanding = files == null ? null : new QuestionUnderstanding(embedder, chooser);
        conversation = files == null ? null : new Conversation(files, understanding);
        out.println("Ask about your projects. Type /help for commands, /exit to leave.");
        if (conversation != null) {
            conversation.explainWith(explainer, () -> preflight.get() == null, () -> {
                out.println("(reading the code and asking the local model)");
                out.flush();
            });
        }
        startup.accept(out, files);
        try {
            while (true) {
                out.print("> ");
                out.flush();
                String line = reader.readLine();
                if (line == null) return 0;
                stopRewriting();
                // Windows PowerShell pipes a byte order mark before the first line.
                String question = line.replace("\uFEFF", "").strip();
                if (question.isEmpty()) continue;
                if (question.startsWith("/")) {
                    String command = question.toLowerCase(Locale.ROOT);
                    if (conversation != null && (command.equals("/explain-intent")
                        || command.startsWith("/explain-intent "))) {
                        String asked = question.substring("/explain-intent".length()).strip();
                        out.println(asked.isEmpty() ? conversation.explainIntent()
                            : conversation.explainIntent(folder, asked));
                        out.println("ai-summary: " + summaryStatus);
                        out.flush();
                        continue;
                    }
                    if (command.equals("/exit") || command.equals("/quit")) return 0;
                    if (conversation != null && command.matches("/open \\d{1,3}")) {
                        out.println(conversation.openMore(folder, Integer.parseInt(command.substring(6))));
                        out.flush();
                        continue;
                    }
                    command(command, files, service, history, out, err);
                    continue;
                }
                if (REINDEX.matcher(question).matches()) {
                    out.println("Use /index to re-index.");
                    continue;
                }
                if (question.length() > 2000) {
                    err.println("ERROR: Question must contain 1 to 2000 characters.");
                    continue;
                }
                try {
                    ask(question, service, files, history, out, err);
                } catch (IndexUnavailableException e) {
                    err.println("ERROR: " + e.getMessage() + " Use /index to index this folder.");
                } catch (InferenceException e) {
                    err.println("ERROR: Inference failed: " + e.getMessage());
                    err.println(SetupHint.chat(e));
                }
            }
        } catch (IOException e) {
            err.println("ERROR: Could not read input or project evidence: " + e.getMessage());
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 130;
        }
    }

    private void ask(String question, QuestionAnswerer service, FileAnswers files,
                     List<QuestionAnswerer.Turn> history, PrintWriter out, PrintWriter err)
        throws IOException, InferenceException, InterruptedException {
        long started = System.nanoTime();
        String text;
        boolean rewritable = false;
        if (files != null) {
            Conversation.Reply reply = conversation.answer(folder, question);
            text = reply.text();
            rewritable = reply.rewritable();
        } else {
            QuestionAnswerer.Answer result = service.answer(folder, question, List.copyOf(history));
            text = result.text();
        }
        out.println(text);
        if (verbose && files != null) {
            String details = files.details(folder, question);
            if (details != null) out.println("\n" + details);
        }
        if (verbose) out.printf(Locale.ROOT, "(%.1fs)%n", (System.nanoTime() - started) / 1e9);
        out.flush();
        history.add(new QuestionAnswerer.Turn(question, text.substring(0, Math.min(1200, text.length()))));
        if (history.size() > 3) history.remove(0);
        summaryStatus = "not attempted";
        if (files != null && text.contains(ProjectBrief.LABEL)) {
            note(out, "added");
        } else if (files != null && rewriter != null && rewritable) {
            summaryStatus = "pending";
            rewrite(text, out);
        }
    }

    /** One quiet line, dimmed where the terminal is known to understand it. */
    private void note(PrintWriter out, String status) {
        summaryStatus = status;
        boolean dim = System.console() != null && System.getenv("NO_COLOR") == null
            && (System.getenv("WT_SESSION") != null || System.getenv("TERM") != null);
        String line = status.startsWith("skipped") ? "AI summary " + status : "AI summary: " + status;
        out.println(dim ? "\u001b[2m" + line + "\u001b[0m" : line);
        out.flush();
    }

    /** Runs beside the prompt: the facts are already shown, so a slow or failing model costs nothing. */
    private void rewrite(String facts, PrintWriter out) {
        int mine = generation.incrementAndGet();
        rewriting = new Thread(() -> {
            try {
                // Said once: a repeating timer would scroll the answer or overwrite what is being typed.
                long asked = System.nanoTime();
                ModelRewrite.Outcome outcome = rewriter.rewrite(facts, () -> {
                    synchronized (generation) {
                        if (generation.get() != mine) return;
                        out.print("\r(A model summary may follow. You can keep typing.)\n> ");
                        out.flush();
                    }
                });
                synchronized (generation) {
                    if (outcome != null && generation.get() == mine) {
                        double seconds = (System.nanoTime() - asked) / 1e9;
                        out.print("\r");
                        if (outcome.summary() != null) {
                            out.printf(Locale.ROOT, "%n(Ready after %.0f s.)%n", seconds);
                            out.println(ModelRewrite.HEADING + "\n"
                                + new AnswerLayout().block(outcome.summary()).build());
                        }
                        note(out, outcome.status());
                        out.print("> ");
                        out.flush();
                    }
                }
            } catch (InterruptedException e) {
                // A newer question replaced this one.
            } catch (RuntimeException | LinkageError e) {
                // The rewording is optional; the answer above already stands.
            }
        }, "chat-rewrite");
        rewriting.setDaemon(true);
        rewriting.start();
    }

    private void stopRewriting() {
        synchronized (generation) {
            generation.incrementAndGet();
        }
        if (rewriting != null) rewriting.interrupt();
        rewriting = null;
    }

    private void command(String command, FileAnswers files, QuestionAnswerer service,
                         List<QuestionAnswerer.Turn> history, PrintWriter out, PrintWriter err) throws IOException {
        switch (command) {
            case "/help" -> {
                out.println("/index     Re-index this folder");
                out.println("/scan      Show the technologies found in the files");
                out.println("/projects  List projects and their index state");
                out.println("/model     Show the chat model and time limit");
                out.println("/verbose   Toggle full detail, timings and the list of files not indexed");
                out.println("/exit      Leave chat");
            }
            case "/index" -> {
                picocli.CommandLine index = new picocli.CommandLine(indexer.get());
                index.setOut(out);
                index.setErr(err);
                if (verbose) index.execute("--verbose", folder.toString());
                else index.execute(folder.toString());
                if (files != null) files.refresh();
                if (conversation != null) conversation.forget();
                history.clear();
            }
            case "/scan" -> {
                FileAnswers reader = files != null ? files : new FileAnswers(service);
                reader.refresh();
                String found = reader.facts(folder, "what is the tech stack");
                out.println(found != null ? found : "No project files were found to scan.");
            }
            case "/projects" -> projects(out);
            case "/model" -> out.println("Chat model: " + LocalInferenceConfiguration.fromEnvironment().model()
                + " (set EXPLAINIT_MODEL to change it). Time limit: "
                + timeout(System.getenv("EXPLAINIT_CHAT_TIMEOUT")).toSeconds() + "s (EXPLAINIT_CHAT_TIMEOUT).");
            case "/verbose" -> {
                verbose = !verbose;
                out.println("Verbose " + (verbose ? "on." : "off."));
            }
            default -> out.println("Unknown command. " + COMMANDS);
        }
        out.flush();
    }

    private void projects(PrintWriter out) {
        Path root = folder.toAbsolutePath().normalize();
        List<Path> roots = ProjectRootFinder.find(root, ProjectRootFinder.DEFAULT_DEPTH,
            ProjectRootFinder.DEFAULT_PROJECTS).roots();
        int indexed = 0;
        for (Path project : roots.isEmpty() ? List.of(root) : roots) {
            String name = project.equals(root) ? String.valueOf(root.getFileName())
                : root.relativize(project).toString().replace('\\', '/');
            String state;
            try {
                IndexedProject saved = new CodeIndexService().restoreProject(project).orElse(null);
                if (saved != null) indexed++;
                state = saved == null ? "not indexed"
                    : "indexed, " + saved.getStatus() + ", " + saved.getFiles().size() + " files";
            } catch (IOException | SecurityException e) {
                state = "index unreadable";
            }
            out.println("  " + name + " - " + state);
        }
        if (indexed == 0) out.println("Use /index to index this folder.");
    }
}
