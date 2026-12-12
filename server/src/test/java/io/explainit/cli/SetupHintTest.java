package io.explainit.cli;

import io.explainit.inference.InferenceException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SetupHintTest {
    @Test
    void namesTheExactFixForMissingOllamaAndModels() {
        String runtime = SetupHint.of(new InferenceException(InferenceException.Reason.UNAVAILABLE, "down"), "m");
        assertTrue(runtime.contains("https://ollama.com/download"));
        assertTrue(runtime.contains("explainit doctor"));
        String model = SetupHint.of(new InferenceException(InferenceException.Reason.MODEL_NOT_FOUND, "no"), "m:1b");
        assertTrue(model.contains("ollama pull m:1b"));
        assertEquals("Run 'explainit doctor' to check your setup.",
            SetupHint.of(new InferenceException(InferenceException.Reason.TIMEOUT, "slow"), "m"));
    }
}
