package io.explainit.cli;

import io.explainit.inference.EmbeddingConfiguration;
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
    description = "Check Java, Ollama and required models. Installs nothing.")
public final class DoctorCommand implements Callable<Integer> {
    @Option(names = "--model", description = "Local model name (overrides EXPLAINIT_MODEL).")
    private String selectedModel;

    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;
    private final Supplier<LocalInference> inference;
    private final Supplier<Boolean> executableOnPath;
    private final Supplier<String> configuredModel;
    private final Supplier<String> embeddingModel = () -> EmbeddingConfiguration.fromEnvironment().model();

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
        int java = Runtime.version().feature();
        out.println((java >= 17 ? "[PASS]" : "[FAIL]") + " Java runtime: " + Runtime.version() + " (17+ required)");
        if (java < 17) out.println("  Fix: install Java 17+ from https://adoptium.net/");
        out.println("Ollama executable: " + (executableOnPath.get()
            ? "found on PATH" : "not found on PATH (it may be installed elsewhere)"));
        String model = selectedModel != null ? selectedModel : configuredModel.get();
        boolean configured = model != null && !model.isBlank();
        if (configured) {
            try {
                LocalInference.validateModelName(model);
            } catch (IllegalArgumentException e) {
                out.println("[FAIL] Configured model: invalid (" + e.getMessage() + ")");
                out.println("  Fix: set EXPLAINIT_MODEL to a local model name, or unset it.");
                out.println("Local inference: not ready");
                return 2;
            }
        }
        out.println("Configured model: " + (configured ? model : "not set"));
        try {
            List<LocalInference.Model> models = inference.get().listModels();
            out.println("[PASS] Ollama runtime: available at 127.0.0.1:11434");
            boolean chat = false;
            if (!configured) {
                out.println("[FAIL] Model availability: unknown");
                out.println("  Fix: set EXPLAINIT_MODEL or use --model.");
            } else {
                chat = checkModel(out, "Chat model " + model, model, models);
                if (!chat && model.equals(LocalInferenceConfiguration.DEFAULT_MODEL)) {
                    LocalInferenceConfiguration.fallback(models).ifPresent(name ->
                        out.println("  Until then, chat uses the installed model " + name + "."));
                }
            }
            String embedding = embeddingModel.get();
            boolean semantic = checkModel(out, "Embedding model " + embedding, embedding, models);
            out.println("Local inference: " + (chat ? "ready" : "not ready"));
            if (chat) out.println("Ollama's cloud-disabled setting cannot be verified through its API.");
            return java >= 17 && chat && semantic ? 0 : 1;
        } catch (InferenceException e) {
            out.println("[FAIL] Ollama runtime: unavailable or invalid (" + e.getMessage() + ")");
            out.println("  Fix: install Ollama from https://ollama.com/download and start it with: ollama serve");
            out.println("Model availability: unknown");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.println("Ollama check was cancelled.");
        }
        out.println("Local inference: not ready");
        return 1;
    }

    private static boolean checkModel(PrintWriter out, String label, String model,
                                      List<LocalInference.Model> models) {
        List<LocalInference.Model> matches = models.stream()
            .filter(value -> OllamaClient.matchesModel(model, value.name())).toList();
        if (matches.isEmpty()) {
            out.println("[FAIL] " + label + ": not downloaded");
            out.println("  Fix: ollama pull " + model);
            return false;
        }
        if (matches.stream().anyMatch(value -> !value.local())) {
            out.println("[FAIL] " + label + ": not verified as local; remote and non-GGUF models are rejected.");
            out.println("  Fix: choose a downloaded local GGUF model.");
            return false;
        }
        out.println("[PASS] " + label + ": verified local");
        return true;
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
