package io.explainit.cli;

import io.explainit.inference.InferenceException;
import io.explainit.qa.ProjectMap;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/** The model and the embeddings are stand-ins: what is tested is which code is sent and what is shown. */
class CodeExplainerTest {
    @TempDir
    Path temp;

    private final List<String> sent = new ArrayList<>();

    @BeforeEach
    void cacheInTheTemporaryFolder() throws Exception {
        System.setProperty("explainit.map.cache", temp.resolve("cache").toString());
        Path source = temp.resolve("project/src/Mailer.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, """
            class Mailer {
                /** Gives up after three failed deliveries. */
                boolean deliver(String message) {
                    for (int attempt = 0; attempt < 3; attempt++) {
                        if (send(message)) return true;
                    }
                    return false;
                }

                boolean send(String message) {
                    return !message.isEmpty();
                }

                String greeting(String name) {
                    return "Hello " + name;
                }
            }
            """);
    }

    @AfterEach
    void restoreCache() {
        System.clearProperty("explainit.map.cache");
    }

    @Test
    void sendsWholeFunctionsAndTheirCalleesAndSaysTheAnswerIsNotVerified() throws Exception {
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> {
            sent.add(user);
            return "It tries `send` three times.";
        });
        Path root = temp.resolve("project");
        String text = explainer.answer(root, ProjectMap.load(root), "how does delivery retry a failed message", null);
        assertTrue(sent.get(0).contains("for (int attempt = 0; attempt < 3; attempt++) {"), sent.get(0));
        assertTrue(sent.get(0).contains("Gives up after three failed deliveries."), sent.get(0));
        assertTrue(sent.get(0).contains("return !message.isEmpty();"), "callee missing: " + sent.get(0));
        assertTrue(text.startsWith("It tries send three times."), text);
        assertTrue(text.contains(CodeExplainer.HEADER), text);
        assertTrue(text.contains("[1] src/Mailer.java:2"), text);
    }

    @Test
    void constructorsConstantsAndOverloadsAreAllSearchable() throws Exception {
        Path source = temp.resolve("parts/src/Gate.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, """
            import java.util.List;

            public class Gate {
                private static final String OPEN_WORD = "a { brace in text";
                private final List<String> seen;

                Gate(List<String> seen) {
                    if (seen == null) throw new IllegalArgumentException("loopback only");
                    this.seen = seen;
                }

                boolean allows(String word) {
                    return OPEN_WORD.equals(word);
                }

                boolean allows(int number) {
                    return number > 0;
                }

                // Padding so that the class is large enough to be split into its members.
                void one() {
                }

                void two() {
                }

                void three() {
                }

                void four() {
                }
            }
            """);
        Path root = temp.resolve("parts");
        List<CodeExplainer.Unit> units = CodeExplainer.units(root, ProjectMap.load(root));
        assertEquals(2, units.stream().filter(unit -> unit.name().equals("allows")).count(), units.toString());
        assertTrue(units.stream().anyMatch(unit -> unit.name().equals("Gate")
            && unit.text().contains("loopback only")), units.toString());
        assertTrue(units.stream().anyMatch(unit -> unit.name().equals("fields")
            && unit.text().contains("OPEN_WORD =")), units.toString());
    }

    @Test
    void usesEmbeddingsWhenNoWordMatches() throws Exception {
        CodeExplainer explainer = new CodeExplainer((texts, question) -> texts.stream()
            .map(value -> value.contains("Hello") || question ? new float[] {1, 0} : new float[] {0, 1}).toList(),
            (system, user) -> {
                sent.add(user);
                return "It greets.";
            });
        Path root = temp.resolve("project");
        String text = explainer.answer(root, ProjectMap.load(root), "why welcome somebody", null);
        assertTrue(text.contains("[1] src/Mailer.java:14"), text);
    }

    @Test
    void aFolderWithoutCodeHasNoModelAnswer() throws Exception {
        Path root = temp.resolve("empty");
        Files.createDirectories(root);
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> fail("nothing to ask about"));
        assertNull(explainer.answer(root, ProjectMap.load(root), "how does it retry", null));
    }

    @Test
    void onlyQuestionsAboutBehaviourGoToTheModel() {
        for (String question : List.of("how does doctor decide the exit code", "Why is the cache cleared?",
            "what happens when a scan times out", "explain how citations are checked",
            "so how is the score computed", "what does the deliver function do", "why is the model warmed up when chat starts")) {
            assertTrue(CodeExplainer.explains(question), question);
        }
        for (String question : List.of("how do i run this", "what languages are used", "how does this work",
            "how is the code organized", "what does this project do", "where is UserService used",
            "what are my projects about", "what can you do", "what do you do")) {
            assertFalse(CodeExplainer.explains(question), question);
        }
    }

    @Test
    void chatFallsBackToTheFileAnswerWhenTheModelFails() throws Exception {
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> {
            throw new InferenceException(InferenceException.Reason.TIMEOUT, "slow");
        });
        FileAnswers files = new FileAnswers((directory, question) -> fail("no model service in chat"));
        Conversation conversation = new Conversation(files, new QuestionUnderstanding(null, null));
        conversation.explainWith(explainer, () -> true, () -> sent.add("reading"));
        Conversation.Reply reply = conversation.answer(temp.resolve("project"), "how does deliver retry");
        assertEquals(List.of("reading"), sent);
        assertFalse(reply.text().contains(CodeExplainer.HEADER), reply.text());
        assertFalse(reply.text().isBlank());
    }

    @Test
    void aFollowUpCarriesTheEarlierCodeQuestionAndOpenShowsItsSources() throws Exception {
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> {
            sent.add(user);
            return "Three attempts.";
        });
        FileAnswers files = new FileAnswers((directory, question) -> fail("no model service in chat"));
        Conversation conversation = new Conversation(files, new QuestionUnderstanding(null, null));
        conversation.explainWith(explainer, () -> true, () -> { });
        Path root = temp.resolve("project");
        assertTrue(conversation.answer(root, "how does deliver retry").text().contains(CodeExplainer.HEADER));
        assertTrue(conversation.answer(root, "why").text().contains(CodeExplainer.HEADER));
        assertTrue(sent.get(1).contains("how does deliver retry why"), sent.get(1));
        assertTrue(conversation.openMore(root, 1).contains("deliver"));
    }
}
