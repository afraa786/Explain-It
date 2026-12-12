package io.explainit.inference;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LocalInferenceConfigurationDefaultTest {
    @Test
    void defaultsTheModelAndKeepsTheOverride() {
        assertEquals("llama3.1:8b", LocalInferenceConfiguration.fromEnvironment((String) null).model());
        assertEquals("llama3.1:8b", LocalInferenceConfiguration.fromEnvironment(" ").model());
        assertEquals("gemma:7b", LocalInferenceConfiguration.fromEnvironment("gemma:7b").model());
    }
}
