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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

@Command(name = "doctor", mixinStandardHelpOptions = true,
    description = "Check Java (required), and Ollama and its models (optional). Installs nothing.")
public final class DoctorCommand implements Callable<Integer> {
    /** MISSING can be downloaded; UNUSABLE is installed but refused; UNKNOWN means Ollama did not answer. */
    enum State { INSTALLED, MISSING, UNUSABLE, UNKNOWN }

    /** @param exit 0 unless something required is missing or a setting is invalid */
    record Report(int exit, boolean running, String chatModel, State chat, String embeddingModel, State embedding) { }

    @Option(names = "--model", description = "Local model name (overrides EXPLAINIT_MODEL).")
    private String selectedModel;

    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;
    private final Supplier<LocalInference> inference;
    private final Supplier<Boolean> executableOnPath;
    private final Supplier<String> configuredModel;
    private final Supplier<String> embeddingModel;
    private final int java;

    public DoctorCommand() {
        this(OllamaClient::new, () -> findOllama() != null,
            () -> LocalInferenceConfiguration.fromEnvironment().model(),
            () -> EmbeddingConfiguration.fromEnvironment().model(), Runtime.version().feature());
    }

    DoctorCommand(LocalInference inference, Supplier<Boolean> executableOnPath, Supplier<String> configuredModel) {
        this(() -> inference, executableOnPath, configuredModel,
            () -> EmbeddingConfiguration.DEFAULT_MODEL, Runtime.version().feature());
    }

    DoctorCommand(Supplier<LocalInference> inference, Supplier<Boolean> executableOnPath,
                  Supplier<String> configuredModel, Supplier<String> embeddingModel, int java) {
        this.inference = inference;
        this.executableOnPath = executableOnPath;
        this.configuredModel = configuredModel;
        this.embeddingModel = embeddingModel;
        this.java = java;
    }

    @Override
    public Integer call() {
        return inspect(spec.commandLine().getOut(), selectedModel).exit();
    }

    /** Prints the checks and returns what they found. */
    Report inspect(PrintWriter out, String selected) {
        boolean javaOk = java >= 17;
        out.println((javaOk ? "[PASS]" : "[FAIL]") + " Java runtime: " + java + " (required: 17 or newer)");
        if (!javaOk) out.println("  Fix: install Java 17+ from https://adoptium.net/");
        boolean onPath = executableOnPath.get();
        out.println("[INFO] Ollama executable: " + (onPath ? "found on PATH"
            : "not found on PATH (it may be installed elsewhere)"));

        String chatModel = null;
        String embedding = null;
        try {
            chatModel = selected != null ? selected : configuredModel.get();
            if (chatModel != null && !chatModel.isBlank()) LocalInference.validateModelName(chatModel);
            embedding = embeddingModel.get();
        } catch (IllegalArgumentException e) {
            out.println("[INFO] Model setting: invalid (" + e.getMessage() + ")");
            out.println("  Fix: set EXPLAINIT_MODEL and EXPLAINIT_EMBEDDING_MODEL to local model names, or unset them.");
            out.println(javaOk ? "Ready: scan and chat work. The optional extras are off until the setting is fixed."
                : "Not ready: Java 17 or newer is required.");
            out.flush();
            return new Report(2, false, chatModel, State.UNKNOWN, embedding, State.UNKNOWN);
        }
        if (chatModel != null && chatModel.isBlank()) chatModel = null;

        List<LocalInference.Model> models = null;
        try {
            models = inference.get().listModels();
            out.println("[PASS] Ollama runtime: available at 127.0.0.1:11434");
        } catch (InferenceException e) {
            out.println("[OPTIONAL] Ollama: " + (onPath ? "installed but not running" : "not installed or not running")
                + " (" + e.getMessage() + ")");
            out.println("  It runs the two local models below. " + (onPath ? "Start it with: ollama serve"
                : "Get it from https://ollama.com/download"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            out.println("Ollama check was cancelled.");
        }

        State semantic = state(embedding, models);
        State chat = chatModel == null ? State.UNKNOWN : state(chatModel, models);
        line(out, "Embedding model " + embedding, embedding, semantic, adds(embedding,
            EmbeddingConfiguration.DEFAULT_MODEL, "better understanding of vague questions", "about 270 MB"));
        if (chatModel == null) {
            out.println("[OPTIONAL] Chat model: not set. Set EXPLAINIT_MODEL to choose one.");
        } else {
            line(out, "Chat model " + chatModel, chatModel, chat, adds(chatModel,
                LocalInferenceConfiguration.DEFAULT_MODEL, "AI-written wording", "about 5 GB"));
            if (chat == State.MISSING && chatModel.equals(LocalInferenceConfiguration.DEFAULT_MODEL)) {
                LocalInferenceConfiguration.fallback(models).ifPresent(name ->
                    out.println("  Until then, chat uses the installed model " + name + "."));
            }
        }

        if (!javaOk) {
            out.println("Not ready: Java 17 or newer is required.");
        } else if (models == null) {
            out.println("Ready: scan and chat work. Optional extras not available: Ollama did not answer, so the "
                + "models could not be checked. Add them with: explainit setup");
        } else {
            List<String> absent = new ArrayList<>();
            if (semantic != State.INSTALLED) absent.add("embedding model " + embedding);
            if (chat != State.INSTALLED) absent.add("chat model" + (chatModel == null ? "" : " " + chatModel));
            out.println(absent.isEmpty() ? "Ready: scan and chat work. All optional extras are installed."
                : "Ready: scan and chat work. Optional extras not installed: " + String.join(", ", absent)
                    + ". Add them with: explainit setup");
            if (chat == State.INSTALLED) {
                out.println("Ollama's cloud-disabled setting cannot be verified through its API.");
            }
        }
        out.flush();
        return new Report(javaOk ? 0 : 1, models != null, chatModel, chat, embedding, semantic);
    }

    private static String adds(String model, String usual, String what, String size) {
        return what + " (" + (model.equals(usual) ? size : "size not known") + ")";
    }

    private static State state(String model, List<LocalInference.Model> models) {
        if (models == null) return State.UNKNOWN;
        List<LocalInference.Model> matches = models.stream()
            .filter(value -> OllamaClient.matchesModel(model, value.name())).toList();
        if (matches.isEmpty()) return State.MISSING;
        return matches.stream().anyMatch(value -> !value.local()) ? State.UNUSABLE : State.INSTALLED;
    }

    private static void line(PrintWriter out, String label, String model, State state, String adds) {
        switch (state) {
            case INSTALLED -> out.println("[PASS] " + label + ": installed. Adds " + adds + ".");
            case MISSING -> {
                out.println("[OPTIONAL] " + label + ": not installed. Adds " + adds + ".");
                out.println("  Install: explainit setup  (or: ollama pull " + model + ")");
            }
            case UNUSABLE -> {
                out.println("[OPTIONAL] " + label + ": not verified as local; remote and non-GGUF models are rejected.");
                out.println("  Fix: choose a downloaded local GGUF model.");
            }
            case UNKNOWN -> out.println("[OPTIONAL] " + label + ": not checked. Adds " + adds + ".");
        }
    }

    /** The Ollama command as found on PATH, or null. */
    static Path findOllama() {
        return find("ollama", System.getenv("PATH"),
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows"));
    }

    static Path find(String name, String path, boolean windows) {
        if (path == null) return null;
        String executable = windows ? name + ".exe" : name;
        for (String directory : path.split(Pattern.quote(File.pathSeparator))) {
            if (directory.isBlank()) continue;
            try {
                Path candidate = Path.of(directory).resolve(executable);
                if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) return candidate;
            } catch (InvalidPathException | SecurityException e) {
                // An unusable PATH entry is not evidence that Ollama is absent.
            }
        }
        return null;
    }
}
