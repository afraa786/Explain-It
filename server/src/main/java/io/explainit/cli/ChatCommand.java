package io.explainit.cli;

import io.explainit.indexing.CodeIndexService;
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
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "chat", mixinStandardHelpOptions = true,
    description = "Ask questions across all indexed projects in a folder. Run index on the folder first.")
public final class ChatCommand implements Callable<Integer> {
    @Parameters(index = "0", arity = "0..1", paramLabel = "PROJECTS_FOLDER",
        description = "Folder containing indexed projects (default: current directory).")
    private Path folder = Path.of(".");

    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;
    private final Supplier<QuestionAnswerer> answerer;
    private final Reader input;

    public ChatCommand() {
        this(() -> new io.explainit.qa.ProjectFactsAnswerer(new GroundedAnswerService(
            new WorkspaceEvidenceRetriever(HybridEvidenceRetriever.create(new CodeIndexService())),
            InferenceProviders.chat(),
            () -> LocalInferenceConfiguration.fromEnvironment().model())), new InputStreamReader(System.in));
    }

    ChatCommand(Supplier<QuestionAnswerer> answerer, Reader input) {
        this.answerer = answerer;
        this.input = input;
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
        List<QuestionAnswerer.Turn> history = new ArrayList<>();
        BufferedReader reader = new BufferedReader(input);
        out.println("Ask about your projects. Type /exit to leave.");
        try {
            while (true) {
                out.print("> ");
                out.flush();
                String line = reader.readLine();
                if (line == null || line.strip().equals("/exit") || line.strip().equals("/quit")) return 0;
                String question = line.strip();
                if (question.isEmpty()) continue;
                if (question.length() > 2000) {
                    err.println("ERROR: Question must contain 1 to 2000 characters.");
                    continue;
                }
                try {
                    QuestionAnswerer.Answer result = service.answer(folder, question, List.copyOf(history));
                    out.println(result.text());
                    if (result.status() != QuestionAnswerer.Status.REJECTED) {
                        history.add(new QuestionAnswerer.Turn(question,
                            result.text().substring(0, Math.min(1200, result.text().length()))));
                        if (history.size() > 3) history.remove(0);
                    }
                } catch (IndexUnavailableException e) {
                    err.println("ERROR: " + e.getMessage() + " Run: explainit index <project-folder>");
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
}
