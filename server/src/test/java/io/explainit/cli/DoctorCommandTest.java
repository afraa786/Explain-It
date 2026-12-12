package io.explainit.cli;

import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DoctorCommandTest {
    @Test
    void reportsReadyWithSelectedLocalModelAndAllowsOptionOverride() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of(new LocalInference.Model("small:latest", true),
            new LocalInference.Model("nomic-embed-text:latest", true)));
        StringWriter out = new StringWriter();
        int exit = command(inference, true, "different", out).execute("doctor", "--model", "small");
        assertEquals(0, exit);
        assertTrue(out.toString().contains("Java runtime:"));
        assertTrue(out.toString().contains("Ollama executable: found on PATH"));
        assertTrue(out.toString().contains("Ollama runtime: available"));
        assertTrue(out.toString().contains("[PASS] Chat model small"));
        assertTrue(out.toString().contains("Ready: scan and chat work. All optional extras are installed."));
    }

    @Test
    void missingOptionalModelsAreNotFailures() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of());
        StringWriter out = new StringWriter();
        assertEquals(0, command(inference, true, "llama3.1:8b", out).execute("doctor"));
        String text = out.toString();
        assertFalse(text.contains("[FAIL]"), text);
        assertTrue(text.contains("[OPTIONAL] Embedding model nomic-embed-text: not installed. "
            + "Adds better understanding of vague questions (about 270 MB)."), text);
        assertTrue(text.contains("[OPTIONAL] Chat model llama3.1:8b: not installed. "
            + "Adds AI-written wording (about 5 GB)."), text);
        assertTrue(text.contains("Ready: scan and chat work. Optional extras not installed: "
            + "embedding model nomic-embed-text, chat model llama3.1:8b."), text);
        verify(inference, never()).completeJson(anyString(), anyList());

        StringWriter unset = new StringWriter();
        assertEquals(0, command(inference, true, null, unset).execute("doctor"));
        assertTrue(unset.toString().contains("EXPLAINIT_MODEL"));
        assertFalse(unset.toString().contains("ollama pull null"));
    }

    @Test
    void anUnavailableOllamaIsOptionalAndDoesNotAssumeTheExecutableIsAbsent() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenThrow(new InferenceException(
            InferenceException.Reason.UNAVAILABLE, "Cannot connect to the local Ollama runtime."));
        StringWriter absent = new StringWriter();
        assertEquals(0, command(inference, false, "small", absent).execute("doctor"));
        assertTrue(absent.toString().contains("not found on PATH"));
        assertTrue(absent.toString().contains("[OPTIONAL] Ollama: not installed or not running"));
        assertTrue(absent.toString().contains("https://ollama.com/download"));
        assertTrue(absent.toString().contains("not checked"));
        assertFalse(absent.toString().contains("[FAIL]"));

        StringWriter stopped = new StringWriter();
        assertEquals(0, command(inference, true, "small", stopped).execute("doctor"));
        assertTrue(stopped.toString().contains("installed but not running"));
        assertTrue(stopped.toString().contains("ollama serve"));
    }

    @Test
    void oldJavaIsTheOneRequiredFailure() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of());
        StringWriter out = new StringWriter();
        CommandLine root = new CommandLine(new ExplainItCli());
        root.addSubcommand("doctor", new DoctorCommand(() -> inference, () -> true, () -> "small",
            () -> "nomic-embed-text", 11));
        root.setOut(new PrintWriter(out));
        assertEquals(1, root.execute("doctor"));
        assertTrue(out.toString().contains("[FAIL] Java runtime: 11"));
        assertTrue(out.toString().contains("https://adoptium.net/"));
        assertTrue(out.toString().contains("Not ready: Java 17 or newer is required."));
    }

    @Test
    void rejectsRemoteAndInvalidModelSelections() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of(new LocalInference.Model("remote:latest", false)));
        StringWriter remote = new StringWriter();
        assertEquals(0, command(inference, true, "remote", remote).execute("doctor"));
        assertTrue(remote.toString().contains("not verified as local"));
        StringWriter invalid = new StringWriter();
        assertEquals(2, command(inference, true, "model:cloud", invalid).execute("doctor"));
        assertTrue(invalid.toString().contains("cloud models are not supported"));
    }

    @Test
    void namesOnlyTheEmbeddingModelWhenItIsTheOneMissing() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of(new LocalInference.Model("small:latest", true)));
        StringWriter out = new StringWriter();
        assertEquals(0, command(inference, true, "small", out).execute("doctor"));
        assertTrue(out.toString().contains("[PASS] Chat model small"));
        assertTrue(out.toString().contains("[OPTIONAL] Embedding model nomic-embed-text"));
        assertTrue(out.toString().contains("ollama pull nomic-embed-text"));
        assertTrue(out.toString().contains("Optional extras not installed: embedding model nomic-embed-text."));
    }

    private CommandLine command(LocalInference inference, boolean installed, String model, StringWriter out) {
        CommandLine root = new CommandLine(new ExplainItCli());
        root.addSubcommand("doctor", new DoctorCommand(inference, () -> installed, () -> model));
        root.setOut(new PrintWriter(out));
        root.setErr(new PrintWriter(out));
        return root;
    }
}
