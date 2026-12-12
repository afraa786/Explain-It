package io.explainit.cli;

import io.explainit.indexing.CodeIndexService;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInferenceConfiguration;
import io.explainit.inference.InferenceProviders;
import io.explainit.qa.GroundedAnswerService;
import io.explainit.qa.HybridEvidenceRetriever;
import io.explainit.qa.IndexUnavailableException;
import io.explainit.qa.QuestionAnswerer;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "ask", mixinStandardHelpOptions = true,
    description = "Answer a question using the current project's local index and configured model.")
public final class AskCommand implements Callable<Integer> {
    @Parameters(index = "0", paramLabel = "QUESTION", description = "Question about the indexed project.")
    private String question;

    @Option(names = "--project", paramLabel = "DIRECTORY",
        description = "Indexed project directory (default: current directory).")
    private Path project = Path.of(".");

    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;
    private final Supplier<QuestionAnswerer> answerer;

    public AskCommand() {
        this(() -> new FileAnswers(new io.explainit.qa.ProjectFactsAnswerer(new GroundedAnswerService(
            HybridEvidenceRetriever.create(new CodeIndexService()),
            InferenceProviders.chat(),
            () -> LocalInferenceConfiguration.fromEnvironment().model()))));
    }

    AskCommand(QuestionAnswerer answerer) {
        this(() -> answerer);
    }

    private AskCommand(Supplier<QuestionAnswerer> answerer) {
        this.answerer = answerer;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        PrintWriter err = spec.commandLine().getErr();
        if (question.isBlank() || question.length() > 2000) {
            err.println("ERROR: Question must contain 1 to 2000 characters.");
            return 2;
        }
        try {
            QuestionAnswerer.Answer result = answerer.get().answer(project, question);
            out.println(result.text());
            return result.status() == QuestionAnswerer.Status.REJECTED ? 1 : 0;
        } catch (IndexUnavailableException e) {
            err.println("ERROR: " + e.getMessage());
            err.println("Run explainit index <project-directory> on this project, then try again.");
            return 1;
        } catch (InferenceException e) {
            err.println("ERROR: Inference failed: " + e.getMessage());
            err.println(SetupHint.chat(e));
            return 1;
        } catch (IllegalArgumentException e) {
            err.println("ERROR: " + e.getMessage());
            err.println("Check the selected provider and model configuration, then run explainit doctor.");
            return 2;
        } catch (IOException e) {
            err.println("ERROR: Project evidence could not be read: " + e.getMessage());
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.println("Question answering was cancelled.");
            return 1;
        }
    }
}
