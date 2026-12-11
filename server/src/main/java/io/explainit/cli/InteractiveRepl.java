package io.explainit.cli;

import io.explainit.discovery.DiscoveredProject;
import io.explainit.discovery.DiscoveryStatus;
import io.explainit.discovery.ProjectDiscoveryResult;
import io.explainit.discovery.ProjectDiscoveryService;
import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.IndexedProject;
import io.explainit.indexing.EmbeddingGenerationService;
import io.explainit.indexing.SemanticIndexer;
import io.explainit.inference.InferenceException;
import io.explainit.inference.InferenceProviders;
import io.explainit.inference.LocalInferenceConfiguration;
import io.explainit.qa.GroundedAnswerService;
import io.explainit.qa.HybridEvidenceRetriever;
import io.explainit.qa.IndexUnavailableException;
import io.explainit.qa.QuestionAnswerer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Reader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import picocli.CommandLine;

final class InteractiveRepl {
    private static final int MAX_QUESTION = 2000;
    private static final int MAX_TURNS = 3;
    private final BufferedReader input;
    private final PrintWriter out;
    private final PrintWriter err;
    private final Path project;
    private final CodeIndexService index;
    private final ProjectDiscoveryService discovery;
    private final QuestionAnswerer answerer;
    private final DoctorCommand doctor;
    private final boolean handleShutdown;
    private final Supplier<SemanticIndexer> semanticIndexer;
    private final Supplier<String> semanticStatus;
    private final List<QuestionAnswerer.Turn> history = new ArrayList<>();

    InteractiveRepl(Reader input, PrintWriter out, PrintWriter err, Path project,
                    CodeIndexService index, ProjectDiscoveryService discovery,
                    QuestionAnswerer answerer, DoctorCommand doctor, boolean handleShutdown) {
        this(input, out, err, project, index, discovery, answerer, doctor, handleShutdown,
            EmbeddingGenerationService::create);
    }

    InteractiveRepl(Reader input, PrintWriter out, PrintWriter err, Path project,
                    CodeIndexService index, ProjectDiscoveryService discovery,
                    QuestionAnswerer answerer, DoctorCommand doctor, boolean handleShutdown,
                    Supplier<SemanticIndexer> semanticIndexer) {
        this(input, out, err, project, index, discovery, answerer, doctor, handleShutdown, semanticIndexer,
            () -> "Semantic retrieval: not checked; lexical fallback is available");
    }

    InteractiveRepl(Reader input, PrintWriter out, PrintWriter err, Path project,
                    CodeIndexService index, ProjectDiscoveryService discovery,
                    QuestionAnswerer answerer, DoctorCommand doctor, boolean handleShutdown,
                    Supplier<SemanticIndexer> semanticIndexer, Supplier<String> semanticStatus) {
        this.input = new BufferedReader(input);
        this.out = out;
        this.err = err;
        this.project = project.toAbsolutePath().normalize();
        this.index = index;
        this.discovery = discovery;
        this.answerer = answerer;
        this.doctor = doctor;
        this.handleShutdown = handleShutdown;
        this.semanticIndexer = semanticIndexer;
        this.semanticStatus = semanticStatus;
    }

    static InteractiveRepl create(Reader input, PrintWriter out, PrintWriter err) {
        CodeIndexService index = new CodeIndexService();
        HybridEvidenceRetriever retriever = HybridEvidenceRetriever.create(index);
        QuestionAnswerer answerer = new GroundedAnswerService(
            retriever, (model, messages) -> InferenceProviders.chat().inferJson(model, messages),
            () -> LocalInferenceConfiguration.fromEnvironment().model());
        return new InteractiveRepl(input, out, err, Path.of("."), index,
            new ProjectDiscoveryService(), answerer, new DoctorCommand(), true,
            EmbeddingGenerationService::create, () -> retriever.status(Path.of(".")));
    }

    int run() {
        Thread hook = null;
        if (handleShutdown) {
            hook = new Thread(() -> {
                out.println("\nInterrupted. Goodbye.");
                out.flush();
            }, "explainit-repl-shutdown");
            Runtime.getRuntime().addShutdownHook(hook);
        }
        try {
            out.println("Explain-It interactive assistant. Type /help for commands.");
            showStatus();
            if (!indexIfMissing()) return 0;
            while (true) {
                out.print("explainit> ");
                out.flush();
                String line = input.readLine();
                if (line == null) {
                    out.println("\nGoodbye.");
                    return 0;
                }
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                if (trimmed.startsWith("/")) {
                    switch (trimmed.toLowerCase(Locale.ROOT)) {
                        case "/help" -> printHelp();
                        case "/status" -> showStatus();
                        case "/index" -> {
                            if (!refreshIndex(false)) return 0;
                        }
                        case "/retry-embeddings" -> {
                            if (!refreshIndex(true)) return 0;
                        }
                        case "/clear" -> {
                            history.clear();
                            out.println("Conversation context cleared.");
                        }
                        case "/exit", "/quit" -> {
                            out.println("Goodbye.");
                            return 0;
                        }
                        default -> err.println("Unknown command. Type /help for available commands.");
                    }
                    continue;
                }
                InputQuestion question = readQuestion(line);
                if (question.eof()) {
                    out.println("Input ended; unfinished question discarded. Goodbye.");
                    return 0;
                }
                if (question.tooLong()) {
                    err.println("Question must contain at most 2000 characters.");
                    continue;
                }
                if (!question.text().isBlank() && !answer(question.text())) return 0;
            }
        } catch (IOException e) {
            err.println("ERROR: Terminal input could not be read: " + e.getMessage());
            return 1;
        } finally {
            if (hook != null) {
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException e) {
                    // Shutdown is already in progress.
                }
            }
        }
    }

    private void showStatus() {
        out.println("Project directory: " + project);
        ProjectDiscoveryResult discovered = discovery.discover(project);
        Optional<DiscoveredProject> current = currentProject(discovered);
        if (discovered.getStatus() == DiscoveryStatus.FAILED) {
            out.println("Project: unavailable. Open a readable project directory and restart.");
            out.println("Index: unavailable.");
        } else if (current.isEmpty() && discovered.getStatus() == DiscoveryStatus.PARTIAL) {
            out.println("Project: discovery incomplete; the current project could not be determined.");
            out.println("Index: unavailable until discovery succeeds.");
        } else if (current.isEmpty()) {
            out.println("Project: no analyzable project found in this directory.");
            out.println("Index: unavailable. Start Explain-It from a supported project root.");
        } else {
            out.println("Project: " + current.get().getName()
                + (discovered.getStatus() == DiscoveryStatus.PARTIAL ? " (discovery incomplete)" : ""));
            try {
                Optional<IndexedProject> saved = index.restoreProject(project);
                if (saved.isEmpty()) {
                    out.println("Index: missing. It will be created on startup; use /index to refresh.");
                } else {
                    IndexedProject snapshot = saved.get();
                    out.printf("Index: %s (%d files, %d symbols)%n",
                        snapshot.getStatus(), snapshot.getFiles().size(), snapshot.getSymbols().size());
                    if (discovered.getStatus() != DiscoveryStatus.COMPLETE) {
                        out.println("Current project ownership is incomplete; questions cannot be answered until resolved.");
                    }
                }
            } catch (IOException | SecurityException e) {
                String detail = e.getMessage() == null ? "access failed" : e.getMessage();
                out.println("Index: unavailable or invalid (" + detail
                    + "). Run /index; if corrupt, back it up and remove it manually.");
            }
        }
        out.println(semanticStatus.get());
        CommandLine check = new CommandLine(doctor);
        check.setOut(out);
        check.setErr(err);
        check.execute();
        out.println("Local chat model selection comes from EXPLAINIT_MODEL; cloud uses separate configuration.");
        out.flush();
    }

    private Optional<DiscoveredProject> currentProject(ProjectDiscoveryResult result) {
        return result.getProjects().stream()
            .filter(value -> ".".equals(value.getRelativePath()) && value.isAnalyzable())
            .findFirst();
    }

    private boolean indexIfMissing() {
        ProjectDiscoveryResult found = discovery.discover(project);
        if (found.getStatus() != DiscoveryStatus.COMPLETE || currentProject(found).isEmpty()) return true;
        try {
            if (index.restoreProject(project).isPresent()) return true;
        } catch (IOException | SecurityException e) {
            return true;
        }
        out.println("No saved index; indexing the current project.");
        return refreshIndex(false);
    }

    private boolean refreshIndex(boolean retryEmbeddings) {
        ProjectDiscoveryResult found = discovery.discover(project);
        if (found.getStatus() == DiscoveryStatus.FAILED || currentProject(found).isEmpty()) {
            err.println("Cannot index: start Explain-It from a readable supported project root.");
            return true;
        }
        history.clear();
        out.println("Conversation context cleared for index refresh.");
        CommandLine command = new CommandLine(new IndexCommand(index, semanticIndexer));
        command.setOut(out);
        command.setErr(err);
        int exit = retryEmbeddings
            ? command.execute("--retry-embeddings", project.toString())
            : command.execute(project.toString());
        if (exit == 130) {
            out.println("Interrupted. Goodbye.");
            return false;
        }
        return true;
    }

    private boolean answer(String question) {
        try {
            QuestionAnswerer.Answer result = answerer.answer(project, question, List.copyOf(history));
            out.println(result.text());
            if (result.status() != QuestionAnswerer.Status.REJECTED) {
                history.add(new QuestionAnswerer.Turn(limit(question, 500), limit(result.text(), 1200)));
                if (history.size() > MAX_TURNS) history.remove(0);
            }
        } catch (IndexUnavailableException e) {
            err.println("ERROR: " + e.getMessage() + " Run /index; a corrupt index may need manual backup and removal.");
        } catch (InferenceException e) {
            err.println("ERROR: Inference failed: " + e.getMessage());
            err.println("Check provider configuration or run /status and explainit doctor for Ollama.");
        } catch (IllegalArgumentException e) {
            err.println("ERROR: " + e.getMessage());
            err.println("Check the selected provider and model configuration, then restart Explain-It.");
        } catch (IOException e) {
            err.println("ERROR: Project evidence could not be read: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.println("Interrupted. Goodbye.");
            return false;
        }
        return true;
    }

    private InputQuestion readQuestion(String first) throws IOException {
        StringBuilder text = new StringBuilder();
        String line = first;
        boolean tooLong = false;
        while (true) {
            String endTrimmed = line.stripTrailing();
            boolean continued = endTrimmed.endsWith("\\")
                && (endTrimmed.length() == 1
                    || Character.isWhitespace(endTrimmed.charAt(endTrimmed.length() - 2)));
            String part = continued ? endTrimmed.substring(0, endTrimmed.length() - 1).stripTrailing() : line;
            if (!tooLong) {
                if (text.length() + part.length() + (text.isEmpty() ? 0 : 1) > MAX_QUESTION) {
                    tooLong = true;
                    text.setLength(0);
                } else {
                    if (!text.isEmpty()) text.append('\n');
                    text.append(part);
                }
            }
            if (!continued) return new InputQuestion(text.toString(), false, tooLong);
            out.print("...> ");
            out.flush();
            line = input.readLine();
            if (line == null) return new InputQuestion("", true, tooLong);
        }
    }

    private void printHelp() {
        out.println("/help   Show commands");
        out.println("/status Show project, index, and model status");
        out.println("/index  Refresh the current project's index");
        out.println("/retry-embeddings  Refresh the index and retry semantic indexing");
        out.println("/clear  Clear conversation context");
        out.println("/exit or /quit  Exit");
        out.println("Enter a question, or end a line with a standalone \\ to continue it.");
    }

    private static String limit(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private record InputQuestion(String text, boolean eof, boolean tooLong) { }
}
