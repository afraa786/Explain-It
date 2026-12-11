package io.explainit.cli;

import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import io.explainit.inference.LocalInferenceConfiguration;
import io.explainit.inference.OllamaClient;
import java.io.File;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

@Command(name = "doctor", mixinStandardHelpOptions = true,
    description = "Check the local Ollama runtime and selected model.")
public final class DoctorCommand implements Callable<Integer> {
    @Option(names = "--model", description = "Local model name (overrides EXPLAINIT_MODEL).")
    private String selectedModel;

    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;
    private final Supplier<LocalInference> inference;
    private final Supplier<Boolean> executableOnPath;
    private final Supplier<String> configuredModel;

    public DoctorCommand() {
        this(OllamaClient::new, DoctorCommand::isOllamaOnPath,
            () -> LocalInferenceConfiguration.fromEnvironment().model());
    }

    DoctorCommand(LocalInference inference, Supplier<Boolean> executableOnPath, Supplier<String> configuredModel) {
        this(() -> inference, executableOnPath, configuredModel);
    }

    private DoctorCommand(Supplier<LocalInference> inference, Supplier<Boolean> executableOnPath,
                          Supplier<String> configuredModel) {
        this.inference = inference;
        this.executableOnPath = executableOnPath;
        this.configuredModel = configuredModel;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        out.println("Java runtime: " + Runtime.version());
        out.println("Ollama executable: " + (executableOnPath.get()
            ? "found on PATH" : "not found on PATH (it may be installed elsewhere)"));
        String model = selectedModel != null ? selectedModel : configuredModel.get();
        boolean configured = model != null && !model.isBlank();
        if (configured) {
            try {
                LocalInference.validateModelName(model);
            } catch (IllegalArgumentException e) {
                out.println("Configured model: invalid (" + e.getMessage() + ")");
                out.println("Local inference: not ready");
                return 2;
            }
        }
        out.println("Configured model: " + (configured ? model : "not set"));
        try {
            List<LocalInference.Model> models = inference.get().listModels();
            out.println("Ollama runtime: available at 127.0.0.1:11434");
            out.printf("Discovered models: %d (%d verified local GGUF)%n", models.size(),
                models.stream().filter(LocalInference.Model::local).count());
            if (!configured) {
                out.println("Model availability: unknown");
                out.println("Choose a local instruct model for your hardware and set EXPLAINIT_MODEL or use --model.");
            } else {
                List<LocalInference.Model> matches = models.stream()
                    .filter(value -> OllamaClient.matchesModel(model, value.name())).toList();
                if (matches.isEmpty()) {
                    out.println("Model availability: not downloaded");
                    out.println("Download the selected local model explicitly: ollama pull " + model);
                } else if (matches.stream().anyMatch(value -> !value.local())) {
                    out.println("Model availability: not verified as local; remote and non-GGUF models are rejected.");
                } else {
                    out.println("Model availability: verified local");
                    out.println("Local inference: ready");
                    out.println("Ollama's cloud-disabled setting cannot be verified through its API.");
                    return 0;
                }
            }
        } catch (InferenceException e) {
            out.println("Ollama runtime: unavailable or invalid (" + e.getMessage() + ")");
            out.println("Model availability: unknown");
            out.println("Install Ollama from https://ollama.com/download and start it with ollama serve.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.println("Ollama check was cancelled.");
        }
        out.println("Local inference: not ready");
        return 1;
    }

    private static boolean isOllamaOnPath() {
        String path = System.getenv("PATH");
        if (path == null) return false;
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        String executable = windows ? "ollama.exe" : "ollama";
        for (String directory : path.split(Pattern.quote(File.pathSeparator))) {
            if (directory.isBlank()) continue;
            try {
                Path candidate = Path.of(directory).resolve(executable);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) return true;
            } catch (InvalidPathException | SecurityException e) {
                // An unusable PATH entry is not evidence that Ollama is absent.
            }
        }
        return false;
    }
}
