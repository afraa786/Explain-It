package io.explainit.cli;

import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Nothing here starts a program or opens a connection: processes and Ollama are both stand-ins. */
class SetupCommandTest {
    private static final String EMBED = "nomic-embed-text";
    private static final String CHAT = "llama3.1:8b";
    private static final Path OLLAMA = Path.of("tools", "ollama");

    private final Set<String> installed = new LinkedHashSet<>();
    private final List<List<String>> ran = new ArrayList<>();
    private final List<List<String>> started = new ArrayList<>();
    private final StringWriter out = new StringWriter();
    private boolean serving = true;
    private int exitCode;

    @Test
    void enterDownloadsTheEmbeddingModelAndSkipsTheChatModel() throws Exception {
        assertEquals(0, setup("\n\n", OLLAMA, "Linux"));
        assertEquals(List.of(List.of(OLLAMA.toString(), "pull", EMBED)), ran);
        assertTrue(out.toString().contains("Download nomic-embed-text (about 270 MB)? [Y/n]"), out.toString());
        assertTrue(out.toString().contains("Download llama3.1:8b (about 5 GB)? [y/N]"), out.toString());
        assertTrue(out.toString().contains("Checking again:"));
        assertTrue(out.toString().contains("[PASS] Embedding model nomic-embed-text"));
    }

    @Test
    void sayingNoDownloadsNothing() throws Exception {
        assertEquals(0, setup("n\nn\n", OLLAMA, "Linux"));
        assertTrue(ran.isEmpty());
        assertFalse(out.toString().contains("Checking again:"));
    }

    @Test
    void noInputIsNotConsent() throws Exception {
        assertEquals(0, setup("", OLLAMA, "Linux"));
        assertTrue(ran.isEmpty(), ran.toString());
    }

    @Test
    void aTypedYesDownloadsTheChatModel() throws Exception {
        assertEquals(0, setup("n\ny\n", OLLAMA, "Linux"));
        assertEquals(List.of(List.of(OLLAMA.toString(), "pull", CHAT)), ran);
    }

    @Test
    void yesTakesTheDefaultsButNeverTheChatModel() throws Exception {
        assertEquals(0, setup("", OLLAMA, "Linux", "--yes"));
        assertEquals(List.of(List.of(OLLAMA.toString(), "pull", EMBED)), ran);
        assertTrue(out.toString().contains("--with-chat-model"));
    }

    @Test
    void theChatModelFlagAddsTheChatModel() throws Exception {
        assertEquals(0, setup("", OLLAMA, "Linux", "--yes", "--with-chat-model"));
        assertEquals(List.of(List.of(OLLAMA.toString(), "pull", EMBED),
            List.of(OLLAMA.toString(), "pull", CHAT)), ran);
        assertTrue(out.toString().contains("All optional extras are installed."));
    }

    @Test
    void installedModelsAreLeftAlone() throws Exception {
        installed.add(EMBED);
        installed.add(CHAT);
        assertEquals(0, setup("", OLLAMA, "Linux", "--yes", "--with-chat-model"));
        assertTrue(ran.isEmpty());
        assertTrue(out.toString().contains("Nothing to download."));
    }

    @Test
    void aFailedDownloadIsReportedReadably() throws Exception {
        exitCode = 1;
        assertEquals(1, setup("y\n\n", OLLAMA, "Linux"));
        assertTrue(out.toString().contains("Download of nomic-embed-text did not finish (exit code 1)."),
            out.toString());
        assertFalse(out.toString().contains("Exception"));
    }

    @Test
    void ollamaMissingOnLinuxOnlyPrintsTheCommand() throws Exception {
        serving = false;
        assertEquals(0, setup("y\ny\n", null, "Linux", "--yes"));
        assertTrue(ran.isEmpty());
        assertTrue(started.isEmpty());
        assertTrue(out.toString().contains("curl -fsSL https://ollama.com/install.sh | sh"));
    }

    @Test
    void ollamaMissingOnMacPrintsBrew() throws Exception {
        serving = false;
        assertEquals(0, setup("y\n", null, "Mac OS X"));
        assertTrue(ran.isEmpty());
        assertTrue(out.toString().contains("brew install ollama"));
    }

    @Test
    void ollamaMissingOnWindowsRunsWingetOnlyAfterATypedYes() throws Exception {
        serving = false;
        assertEquals(0, setup("\n", null, "Windows 11"));
        assertEquals(0, setup("", null, "Windows 11", "--yes"));
        assertTrue(ran.isEmpty(), ran.toString());
        assertTrue(out.toString().contains("winget install -e --id Ollama.Ollama"));

        assertEquals(0, setup("y\n", null, "Windows 11"));
        assertEquals(List.of(List.of("winget", "install", "-e", "--id", "Ollama.Ollama")), ran);
    }

    @Test
    void aStoppedOllamaIsStartedOnWindowsWhenAgreed() throws Exception {
        serving = false;
        assertEquals(0, setup("y\ny\nn\n", OLLAMA, "Windows 11"));
        assertEquals(1, started.size());
        assertTrue(started.get(0).contains(OLLAMA.toString()) && started.get(0).contains("serve"));
        assertEquals(List.of(List.of(OLLAMA.toString(), "pull", EMBED)), ran);
    }

    @Test
    void aStoppedOllamaStaysStoppedWhenRefused() throws Exception {
        serving = false;
        assertEquals(0, setup("n\n", OLLAMA, "Windows 11"));
        assertTrue(started.isEmpty());
        assertTrue(ran.isEmpty());
    }

    @Test
    void aStoppedOllamaElsewhereIsLeftToTheUser() throws Exception {
        serving = false;
        assertEquals(0, setup("y\n", OLLAMA, "Linux", "--yes"));
        assertTrue(started.isEmpty());
        assertTrue(ran.isEmpty());
        assertTrue(out.toString().contains("ollama serve"));
    }

    private int setup(String typed, Path executable, String os, String... args) throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenAnswer(call -> {
            if (!serving) {
                throw new InferenceException(InferenceException.Reason.UNAVAILABLE, "Cannot connect.");
            }
            return installed.stream().map(name -> new LocalInference.Model(name, true)).toList();
        });
        SetupCommand.Processes processes = new SetupCommand.Processes() {
            @Override
            public int run(List<String> command) {
                ran.add(command);
                if (exitCode == 0 && command.contains("pull")) installed.add(command.get(command.size() - 1));
                return exitCode;
            }

            @Override
            public void start(List<String> command) throws IOException {
                started.add(command);
                serving = true;
            }
        };
        DoctorCommand doctor = new DoctorCommand(() -> inference, () -> executable != null, () -> CHAT,
            () -> EMBED, 17);
        CommandLine command = new CommandLine(new SetupCommand(doctor, () -> inference, () -> executable,
            processes, new BufferedReader(new StringReader(typed)), os, 0));
        command.setOut(new PrintWriter(out));
        command.setErr(new PrintWriter(out));
        return command.execute(args);
    }
}
