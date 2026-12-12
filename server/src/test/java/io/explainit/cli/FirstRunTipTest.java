package io.explainit.cli;

import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FirstRunTipTest {
    @TempDir
    Path home;

    @Test
    void isShownOncePerMachine() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of());
        assertEquals(FirstRunTip.TEXT + System.lineSeparator(), show(inference, true));
        assertEquals("", show(inference, true));
        assertTrue(Files.exists(marker()));
    }

    @Test
    void staysQuietWhenTheModelIsInstalled() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of(new LocalInference.Model("nomic-embed-text:latest", true)));
        assertEquals("", show(inference, true));
        assertFalse(Files.exists(marker()));
    }

    @Test
    void aStoppedOllamaIsNotTakenAsAMissingModel() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenThrow(new InferenceException(
            InferenceException.Reason.UNAVAILABLE, "Cannot connect."));
        assertEquals("", show(inference, true));
        assertFalse(Files.exists(marker()));
        assertTrue(show(inference, false).contains("explainit setup"));
    }

    @Test
    void isRememberedInTheUserFolderOfEachSystem() {
        assertEquals(Path.of("local", "explainit", "setup-tip-shown"),
            FirstRunTip.marker(Map.of("LOCALAPPDATA", "local"), "home"));
        assertEquals(Path.of("home", ".config", "explainit", "setup-tip-shown"),
            FirstRunTip.marker(Map.of(), "home"));
    }

    private Path marker() {
        return FirstRunTip.marker(Map.of(), home.toString());
    }

    private String show(LocalInference inference, boolean onPath) {
        StringWriter out = new StringWriter();
        FirstRunTip.show(new PrintWriter(out), marker(), inference, onPath, "nomic-embed-text", false);
        return out.toString();
    }
}
