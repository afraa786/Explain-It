package io.explainit.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.SemanticIndexer;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import io.explainit.inference.LocalInferenceConfiguration;
import io.explainit.qa.QuestionAnswerer;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class ChatCommandsTest {
    @TempDir Path folder;

    private final List<String> asked = new ArrayList<>();
    private final StringWriter out = new StringWriter();

    private String chat(String input, String problem) throws Exception {
        Files.writeString(folder.resolve("package.json"), "{\n \"dependencies\": {\n  \"react\": \"18\"\n }\n}\n");
        Files.writeString(folder.resolve("app.js"), "function run() {}\n");
        QuestionAnswerer model = (project, question) -> {
            asked.add(question);
            return new QuestionAnswerer.Answer(QuestionAnswerer.Status.ANSWERED, "model reply");
        };
        CommandLine command = new CommandLine(new ChatCommand(() -> new FileAnswers(model),
            new StringReader(input), () -> problem,
            () -> new IndexCommand(new CodeIndexService(),
                () -> (root, project, progress) -> new SemanticIndexer.Progress(0, 0, 0))));
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(new StringWriter()));
        assertEquals(0, command.execute(folder.toString()));
        return out.toString();
    }

    @Test
    void slashCommandsNeverReachTheModel() throws Exception {
        String text = chat("/help\n/projects\n/index\n/projects\n/scan\n/model\n/verbose\n/nonsense\n/exit\n", null);
        assertTrue(asked.isEmpty(), asked.toString());
        assertTrue(text.contains("/projects  List projects"), text);
        assertTrue(text.contains("not indexed"), text);
        assertTrue(text.contains("Index COMPLETE:"), text);
        assertTrue(text.contains("indexed, COMPLETE"), text);
        assertTrue(text.matches("(?s).*React +\\[\\d\\].*package.json:[\\d,]*3.*"), text);
        assertTrue(text.contains("Chat model: "), text);
        assertTrue(text.contains("Verbose on."), text);
        assertTrue(text.contains("Unknown command. Commands: /help"), text);
    }

    @Test
    void plainReindexRequestsGetAHint() throws Exception {
        String text = chat("retry indexing\nreindex\nRe-index please\n", null);
        assertEquals(3, text.split("Use /index to re-index.", -1).length - 1, text);
        assertTrue(asked.isEmpty());
    }

    @Test
    void withoutAModelEveryQuestionIsStillAnsweredFromTheFiles() throws Exception {
        String text = chat("what languages are used\nwhat is the architecture\nwhy is login slow\n",
            "Model x not found. Run: ollama pull x");
        assertTrue(text.matches("(?s).*JavaScript +1 file\\(s\\).*"), text);
        assertTrue(text.contains("app declares") || text.contains("app exposes") || text.contains("app, purpose unclear"), text);
        assertFalse(text.contains("ollama pull x"), text);
        assertEquals(3, text.split("Sources \\(read from project files", -1).length - 1, text);
        assertTrue(asked.isEmpty());
    }

    @Test
    void preflightNamesTheExactFixAndTimeoutIsConfigurable() throws Exception {
        String model = LocalInferenceConfiguration.fromEnvironment().model();
        LocalInference ollama = mock(LocalInference.class);
        when(ollama.listModels()).thenReturn(List.of());
        assertEquals("Model " + model + " not found. Run: ollama pull " + model,
            ChatCommand.preflight(Map.of(), ollama));
        when(ollama.listModels()).thenThrow(new InferenceException(InferenceException.Reason.UNAVAILABLE, "down"));
        assertTrue(ChatCommand.preflight(Map.of(), ollama).contains("ollama serve"));
        assertNull(ChatCommand.preflight(Map.of("EXPLAINIT_AI_PROVIDER", "cloud"), ollama));
        assertEquals(150, ChatCommand.timeout(null).toSeconds());
        assertEquals(40, ChatCommand.timeout("40").toSeconds());
        assertEquals(150, ChatCommand.timeout("soon").toSeconds());
        assertFalse(ChatCommand.timeout("-1").isNegative());
    }
}
