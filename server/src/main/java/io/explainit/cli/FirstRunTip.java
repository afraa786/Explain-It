package io.explainit.cli;

import io.explainit.inference.EmbeddingConfiguration;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import io.explainit.inference.OllamaClient;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/** Mentions "explainit setup" once on a machine, the first time the embedding model is found missing. */
final class FirstRunTip {
    static final String TEXT = "Tip: run explainit setup for better answers (optional, 270 MB)";

    private FirstRunTip() { }

    static void show(PrintWriter out) {
        LocalInference local = new OllamaClient(URI.create("http://127.0.0.1:11434"), Duration.ofMillis(300),
            Duration.ofSeconds(1));
        boolean dim = System.console() != null && System.getenv("NO_COLOR") == null
            && (System.getenv("WT_SESSION") != null || System.getenv("TERM") != null);
        try {
            show(out, marker(System.getenv(), System.getProperty("user.home", ".")), local,
                DoctorCommand.findOllama() != null, EmbeddingConfiguration.fromEnvironment().model(), dim);
        } catch (IllegalArgumentException e) {
            // A bad model setting is doctor's to report, never a reason to fail a scan or a chat.
        }
    }

    static Path marker(Map<String, String> environment, String home) {
        String local = environment.get("LOCALAPPDATA");
        Path base = local != null && !local.isBlank() ? Path.of(local) : Path.of(home, ".config");
        return base.resolve("explainit").resolve("setup-tip-shown");
    }

    static void show(PrintWriter out, Path marker, LocalInference local, boolean onPath, String model, boolean dim) {
        if (Files.exists(marker)) return;
        try {
            if (local.listModels().stream().anyMatch(value -> OllamaClient.matchesModel(model, value.name()))) return;
        } catch (InferenceException e) {
            // Installed but stopped: the model may well be there, so there is nothing to say yet.
            if (onPath) return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        try {
            Files.createDirectories(marker.getParent());
            Files.createFile(marker);
        } catch (FileAlreadyExistsException e) {
            return;
        } catch (IOException | SecurityException e) {
            // Saying it on every run would be worse than not saying it.
            return;
        }
        out.println(dim ? "\u001b[2m" + TEXT + "\u001b[0m" : TEXT);
        out.flush();
    }
}
