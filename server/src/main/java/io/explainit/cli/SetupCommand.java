package io.explainit.cli;

import io.explainit.cli.DoctorCommand.Report;
import io.explainit.cli.DoctorCommand.State;
import io.explainit.inference.EmbeddingConfiguration;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import io.explainit.inference.LocalInferenceConfiguration;
import io.explainit.inference.OllamaClient;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** Installs the optional pieces, each only after the user says yes or passes a flag. */
@Command(name = "setup", mixinStandardHelpOptions = true,
    description = "Check the setup and download the optional models, asking before each one.")
public final class SetupCommand implements Callable<Integer> {
    private static final String WINGET = "winget install -e --id Ollama.Ollama";
    private static final String LINUX = "curl -fsSL https://ollama.com/install.sh | sh";

    /** Starts other programs; replaced in tests. */
    interface Processes {
        /** Runs with this terminal's input and output, so that progress is visible. */
        int run(List<String> command) throws IOException, InterruptedException;

        /** Starts and does not wait. */
        void start(List<String> command) throws IOException;
    }

    @Option(names = "--yes", description = "Accept the default answers without asking. Never the 5 GB chat model.")
    private boolean yes;

    @Option(names = "--with-chat-model", description = "Also download the chat model (about 5 GB).")
    private boolean withChatModel;

    @Spec
    private picocli.CommandLine.Model.CommandSpec spec;
    private final DoctorCommand doctor;
    private final Supplier<LocalInference> inference;
    private final Supplier<Path> ollama;
    private final Processes processes;
    private final BufferedReader input;
    private final String os;
    private final long pauseMillis;

    public SetupCommand() {
        this(new DoctorCommand(), OllamaClient::new, DoctorCommand::findOllama, new SystemProcesses(),
            new BufferedReader(new InputStreamReader(System.in)), System.getProperty("os.name", ""), 500);
    }

    SetupCommand(DoctorCommand doctor, Supplier<LocalInference> inference, Supplier<Path> ollama,
                 Processes processes, BufferedReader input, String os, long pauseMillis) {
        this.doctor = doctor;
        this.inference = inference;
        this.ollama = ollama;
        this.processes = processes;
        this.input = input;
        this.os = os.toLowerCase(Locale.ROOT);
        this.pauseMillis = pauseMillis;
    }

    @Override
    public Integer call() throws InterruptedException {
        PrintWriter out = spec.commandLine().getOut();
        Report report = doctor.inspect(out, null);
        if (report.exit() != 0) return report.exit();
        out.println();
        Path executable = ollama.get();
        if (!report.running()) {
            if (executable == null) return install(out);
            if (!windows()) {
                out.println("Ollama is installed but not running. Start it, then run explainit setup again:");
                out.println("  ollama serve");
                return 0;
            }
            if (!confirm(out, "Start Ollama now (ollama serve, in its own minimized window)?", true, yes)) {
                out.println("Nothing was changed. Start it yourself with: ollama serve");
                return 0;
            }
            if (!serve(out, executable)) return 1;
            report = doctor.inspect(out, null);
            out.println();
        }
        boolean embedding = report.embedding() == State.MISSING;
        boolean chat = report.chat() == State.MISSING;
        if (!embedding && !chat) {
            out.println("Nothing to download.");
            return 0;
        }
        if (executable == null) {
            out.println("The ollama command is not on PATH, so nothing can be downloaded from here. Run:");
            if (embedding) out.println("  ollama pull " + report.embeddingModel());
            if (chat) out.println("  ollama pull " + report.chatModel());
            return 0;
        }

        boolean failed = false;
        boolean pulled = false;
        if (embedding) {
            String size = report.embeddingModel().equals(EmbeddingConfiguration.DEFAULT_MODEL)
                ? "about 270 MB" : "size not known";
            if (confirm(out, "Download " + report.embeddingModel() + " (" + size + ")?", true, yes)) {
                pulled = true;
                failed = !pull(out, executable, report.embeddingModel());
            } else {
                out.println("Skipped " + report.embeddingModel() + ".");
            }
        }
        if (chat) {
            String size = report.chatModel().equals(LocalInferenceConfiguration.DEFAULT_MODEL)
                ? "about 5 GB" : "size not known";
            // Too large to take from --yes: it needs its own flag or a typed yes.
            boolean wanted = withChatModel
                || !yes && confirm(out, "Download " + report.chatModel() + " (" + size + ")?", false, false);
            if (wanted) {
                pulled = true;
                failed |= !pull(out, executable, report.chatModel());
            } else {
                out.println("Skipped " + report.chatModel() + " (" + size + "). Add it any time with: "
                    + "explainit setup --with-chat-model");
            }
        }
        if (pulled) {
            out.println();
            out.println("Checking again:");
            doctor.inspect(out, null);
        }
        out.flush();
        return failed ? 1 : 0;
    }

    /** Ollama is absent: say how to get it, and on Windows offer to do it. */
    private int install(PrintWriter out) throws InterruptedException {
        out.println("Ollama is not installed. It is optional: scan and chat work without it.");
        if (os.startsWith("mac")) {
            out.println("To install it, run: brew install ollama");
        } else if (!windows()) {
            out.println("To install it, run the official command from https://ollama.com/download:");
            out.println("  " + LINUX);
        } else {
            out.println("To install it, run: " + WINGET);
            // Installing a program always takes a typed yes; --yes keeps the default, which is no.
            if (!yes && confirm(out, "Run that command now?", false, false)) {
                try {
                    out.flush();
                    int exit = processes.run(List.of("winget", "install", "-e", "--id", "Ollama.Ollama"));
                    if (exit != 0) {
                        out.println("winget did not finish (exit code " + exit + "). Install Ollama from "
                            + "https://ollama.com/download, then run: explainit setup");
                        return 1;
                    }
                    out.println("Ollama was installed. Open a new terminal, then run: explainit setup");
                } catch (IOException e) {
                    out.println("winget could not be started. Install Ollama from https://ollama.com/download, "
                        + "then run: explainit setup");
                    return 1;
                }
                return 0;
            }
        }
        out.println("Then run: explainit setup");
        return 0;
    }

    private boolean serve(PrintWriter out, Path executable) throws InterruptedException {
        try {
            // "start" gives it its own console, so it keeps running after this command ends.
            processes.start(List.of("cmd", "/c", "start", "Ollama server", "/min", executable.toString(), "serve"));
        } catch (IOException e) {
            out.println("Ollama could not be started. Run it yourself: ollama serve");
            return false;
        }
        for (int attempt = 0; attempt < 30; attempt++) {
            try {
                inference.get().listModels();
                return true;
            } catch (InferenceException e) {
                Thread.sleep(pauseMillis);
            }
        }
        out.println("Ollama did not answer in time. Run it yourself (ollama serve), then: explainit setup");
        return false;
    }

    private boolean pull(PrintWriter out, Path executable, String model) throws InterruptedException {
        out.println("Running: ollama pull " + model);
        out.flush();
        try {
            int exit = processes.run(List.of(executable.toString(), "pull", model));
            if (exit == 0) return true;
            out.println("Download of " + model + " did not finish (exit code " + exit + "). Check your network and "
                + "free disk space, then run: explainit setup");
        } catch (IOException e) {
            out.println("Download of " + model + " could not start: " + e.getMessage() + ". Run: ollama pull " + model);
        }
        return false;
    }

    /** Enter takes the default; no input at all is always a no. */
    private boolean confirm(PrintWriter out, String question, boolean byDefault, boolean accepted) {
        out.print(question + (byDefault ? " [Y/n] " : " [y/N] "));
        out.flush();
        if (accepted) {
            out.println("yes (--yes)");
            return byDefault;
        }
        try {
            String answer = input.readLine();
            if (answer == null) {
                out.println("no (no input)");
                return false;
            }
            answer = answer.replace("﻿", "").strip().toLowerCase(Locale.ROOT);
            return answer.isEmpty() ? byDefault : answer.equals("y") || answer.equals("yes");
        } catch (IOException e) {
            out.println("no (input could not be read)");
            return false;
        }
    }

    private boolean windows() {
        return os.startsWith("windows");
    }

    private static final class SystemProcesses implements Processes {
        @Override
        public int run(List<String> command) throws IOException, InterruptedException {
            return new ProcessBuilder(command).inheritIO().start().waitFor();
        }

        @Override
        public void start(List<String> command) throws IOException {
            new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        }
    }
}
