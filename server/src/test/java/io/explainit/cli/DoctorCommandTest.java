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
        assertTrue(out.toString().contains("Configured model: small"));
        assertTrue(out.toString().contains("Local inference: ready"));
    }

    @Test
    void explainsMissingAndUnconfiguredModels() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of());
        StringWriter missing = new StringWriter();
        assertEquals(1, command(inference, true, "small", missing).execute("doctor"));
        assertTrue(missing.toString().contains("ollama pull small"));
        assertTrue(missing.toString().contains("Local inference: not ready"));
        StringWriter unset = new StringWriter();
        assertEquals(1, command(inference, true, null, unset).execute("doctor"));
        assertTrue(unset.toString().contains("EXPLAINIT_MODEL"));
        assertFalse(unset.toString().contains("ollama pull null"));
    }

    @Test
    void reportsUnavailableRuntimeAndDoesNotAssumeExecutableIsAbsent() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenThrow(new InferenceException(
            InferenceException.Reason.UNAVAILABLE, "Cannot connect to the local Ollama runtime."));
        StringWriter out = new StringWriter();
        assertEquals(1, command(inference, false, "small", out).execute("doctor"));
        assertTrue(out.toString().contains("not found on PATH"));
        assertTrue(out.toString().contains("ollama serve"));
        assertTrue(out.toString().contains("https://ollama.com/download"));
        assertTrue(out.toString().contains("Model availability: unknown"));
    }

    @Test
    void rejectsRemoteAndInvalidModelSelections() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of(new LocalInference.Model("remote:latest", false)));
        StringWriter remote = new StringWriter();
        assertEquals(1, command(inference, true, "remote", remote).execute("doctor"));
        assertTrue(remote.toString().contains("not verified as local"));
        StringWriter invalid = new StringWriter();
        assertEquals(2, command(inference, true, "model:cloud", invalid).execute("doctor"));
        assertTrue(invalid.toString().contains("cloud models are not supported"));
    }

    @Test
    void failsWithExactFixWhenOnlyTheEmbeddingModelIsMissing() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of(new LocalInference.Model("small:latest", true)));
        StringWriter out = new StringWriter();
        assertEquals(1, command(inference, true, "small", out).execute("doctor"));
        assertTrue(out.toString().contains("[PASS] Chat model small"));
        assertTrue(out.toString().contains("[FAIL] Embedding model nomic-embed-text"));
        assertTrue(out.toString().contains("Fix: ollama pull nomic-embed-text"));
        verify(inference, never()).completeJson(anyString(), anyList());
    }

    private CommandLine command(LocalInference inference, boolean installed, String model, StringWriter out) {
        CommandLine root = new CommandLine(new ExplainItCli());
        root.addSubcommand("doctor", new DoctorCommand(inference, () -> installed, () -> model));
        root.setOut(new PrintWriter(out));
        root.setErr(new PrintWriter(out));
        return root;
    }
}
