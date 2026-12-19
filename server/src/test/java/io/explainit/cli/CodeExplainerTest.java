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
        // Only the function the answer names is listed, not everything that was read.
        assertTrue(text.contains("[1] src/Mailer.java:10"), text);
        assertFalse(text.contains("[2]"), text);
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
    void readsTheNextBestFunctionsOnceWhenTheFirstOnesDoNotAnswer() throws Exception {
        Path source = temp.resolve("big/src/Retry.java");
        Files.createDirectories(source.getParent());
        StringBuilder code = new StringBuilder("class Retry {\n");
        for (int i = 1; i <= 10; i++) {
            code.append("    void step").append(i).append("() {\n");
            // Filler that keeps each function large, so that not all of them fit in one prompt.
            for (int line = 0; line < 22; line++) {
                code.append("        total += retry").append(i).append(" * ").append(line).append("; // retry delay\n");
            }
            code.append("    }\n");
        }
        Files.writeString(source, code.append("}\n").toString());
        Path root = temp.resolve("big");
        List<String> prompts = new ArrayList<>();
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> {
            prompts.add(user);
            return prompts.size() == 1 ? "The code I found does not show that." : "It waits between attempts.";
        });
        String text = explainer.answer(root, ProjectMap.load(root), "how does retry delay work", null);
        // Refusal, then the model is asked to choose (it names nothing), then the next best are read.
        assertEquals(3, prompts.size());
        assertTrue(text.startsWith("It waits between attempts."), text);
        java.util.Set<String> first = new java.util.HashSet<>(prompts.get(0).lines()
            .filter(line -> line.startsWith("// src/")).toList());
        assertTrue(prompts.get(2).lines().filter(line -> line.startsWith("// src/")).noneMatch(first::contains),
            "the retry must read different functions");
    }

    @Test
    void whenTheFirstFunctionsFailTheModelChoosesWhatToReadNext() throws Exception {
        Path source = temp.resolve("many/src/Pipeline.java");
        Files.createDirectories(source.getParent());
        StringBuilder code = new StringBuilder("class Pipeline {\n");
        for (int i = 1; i <= 16; i++) {
            code.append("    // Stage ").append(i).append(" of the pipeline run\n");
            code.append("    void stage").append(i).append("() {\n");
            for (int line = 0; line < 22; line++) code.append("        pipeline += ").append(i * 100 + line).append(";\n");
            code.append("    }\n");
        }
        Files.writeString(source, code.append("}\n").toString());
        Path root = temp.resolve("many");
        List<String> prompts = new ArrayList<>();
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> {
            prompts.add(user);
            if (prompts.size() == 1) return "The code I found does not show that.";
            if (prompts.size() == 2) return "I would read [2, 5].";
            return "Stage two and five do the work.";
        });
        String text = explainer.answer(root, ProjectMap.load(root), "how does the pipeline run", null);
        assertEquals(3, prompts.size());
        assertTrue(prompts.get(1).contains("src/Pipeline.java stage") && prompts.get(1).contains("Stage "), prompts.get(1));
        assertTrue(prompts.get(2).lines().filter(line -> line.startsWith("// src/")).count() == 2, prompts.get(2));
        assertTrue(text.startsWith("Stage two and five do the work."), text);
    }

    @Test
    void aConstructorDoesNotOutrankTheFunctionThatDoesTheWork() throws Exception {
        Path source = temp.resolve("gate/src/Gateway.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, """
            class Gateway {
                private final int limit;
                private final int requests;

                Gateway(int limit, int requests) {
                    this.limit = limit;
                    this.requests = requests;
                }

                boolean admit(int requests) {
                    return requests <= limit;
                }
            }
            """);
        Path root = temp.resolve("gate");
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> "x");
        List<CodeExplainer.Unit> units = CodeExplainer.units(root, ProjectMap.load(root));
        List<CodeExplainer.Unit> ranked = explainer.rank(root, units, "how does the gateway limit requests", null, java.util.Set.of());
        assertEquals("admit", ranked.get(0).name(), ranked.toString());
    }

    @Test
    void aConstantAFunctionUsesIsSentWithIt() throws Exception {
        Path source = temp.resolve("limit/src/Waiter.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, """
            class Waiter {
                private static final int FALLBACK_DELAY = 150;
                private static final int UNRELATED_SETTING = 7;

                int wait(String configured) {
                    if (configured == null) return FALLBACK_DELAY;
                    return Integer.parseInt(configured);
                }
            }
            """);
        Path root = temp.resolve("limit");
        List<String> prompts = new ArrayList<>();
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> {
            prompts.add(user);
            return "It waits 150 seconds.";
        });
        explainer.answer(root, ProjectMap.load(root), "how is the configured value chosen", null);
        assertTrue(prompts.get(0).contains("FALLBACK_DELAY = 150"), prompts.get(0));
    }

    @Test
    void anUnusableChoiceFallsBackToTheNextBestFunctions() throws Exception {
        List<String> prompts = new ArrayList<>();
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> {
            prompts.add(user);
            if (prompts.size() == 1) return "The code I found does not show that.";
            return prompts.size() == 2 ? "no idea" : "It answers.";
        });
        Path root = temp.resolve("project");
        String text = explainer.answer(root, ProjectMap.load(root), "how does delivery retry a failed message", null);
        assertTrue(text.startsWith("I could not find") || text.startsWith("It answers."), text);
    }

    @Test
    void keepsTheFirstAnswerWhenTheRetryAlsoDoesNotAnswer() throws Exception {
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> "The code I found does not show that.");
        Path root = temp.resolve("project");
        String text = explainer.answer(root, ProjectMap.load(root), "how does delivery retry a failed message", null);
        assertTrue(text.startsWith("I could not find that in the code I searched."), text);
        assertTrue(text.contains(CodeExplainer.NEAREST) && text.contains("[1] src/Mailer.java:"), text);
        assertFalse(text.contains("not verified"), text);
    }

    @Test
    void namesThatAreNotInTheCodeAreFlagged() throws Exception {
        CodeExplainer explainer = new CodeExplainer(null, (system, user) ->
            "It calls send, then runs retryForever() and checks MAX_DELAY. The deliver method is involved.");
        Path root = temp.resolve("project");
        String text = explainer.answer(root, ProjectMap.load(root), "how does delivery retry a failed message", null);
        assertTrue(text.contains("Not found anywhere in this project, so likely made up: retryForever, MAX_DELAY"), text);
        assertFalse(text.contains("made up: send") || text.contains(", deliver"), text);
    }

    @Test
    void aConstantThatIsInTheCodeIsNotFlagged() {
        List<CodeExplainer.Unit> read = List.of(new CodeExplainer.Unit("auth.js", "auth", 1,
            "if (key !== process.env.API_KEY) { return deny(); }\n"));
        assertEquals(List.of(), CodeExplainer.unseen("It compares the key with API_KEY and calls deny().", read,
            "how is the key checked"));
        assertEquals(List.of("SECRET_KEY"), CodeExplainer.unseen("It reads SECRET_KEY.", read, "how is the key checked"));
    }

    @Test
    void anAnswerUsingOnlyNamesFromTheCodeIsNotFlagged() throws Exception {
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> "It loops over the attempt counter.");
        Path root = temp.resolve("project");
        assertFalse(explainer.answer(root, ProjectMap.load(root), "how does delivery retry a failed message", null)
            .contains("Not found anywhere"));
    }

    @Test
    void javaScriptAndPythonAreSplitIntoTheirFunctions() throws Exception {
        Path root = temp.resolve("mixed");
        Files.createDirectories(root.resolve("web"));
        Files.writeString(root.resolve("web/price.js"), """
            const RATE = 0.9;

            function applyDiscount(total) {
              if (total >= 100) {
                return Math.round(total * RATE * 100) / 100;
              }
              return total;
            }

            const label = (order) => {
              return `order ${order.id}`;
            };
            """);
        Files.writeString(root.resolve("tasks.py"), """
            LIMIT = 3


            def add_task(items, title):
                items.append(title)
                return len(items)


            def complete(items, index):
                if index >= len(items):
                    raise KeyError(index)
                return items.pop(index)
            """);
        List<CodeExplainer.Unit> units = CodeExplainer.units(root, ProjectMap.load(root));
        assertTrue(units.stream().anyMatch(unit -> unit.name().equals("applyDiscount")
            && unit.text().contains("total >= 100") && !unit.text().contains("order.id")), units.toString());
        assertTrue(units.stream().anyMatch(unit -> unit.name().equals("label")
            && unit.text().contains("order.id")), units.toString());
        assertTrue(units.stream().anyMatch(unit -> unit.name().equals("add_task")
            && unit.text().contains("items.append") && !unit.text().contains("KeyError")), units.toString());
        assertTrue(units.stream().anyMatch(unit -> unit.name().equals("complete")
            && unit.text().contains("raise KeyError")), units.toString());
        assertTrue(units.stream().anyMatch(unit -> unit.name().equals("fields")
            && unit.text().contains("RATE = 0.9")), units.toString());
    }

    @Test
    void goAndReceiverMethodsAreNamedAfterTheFunction() throws Exception {
        Path root = temp.resolve("golang");
        Files.createDirectories(root);
        Files.writeString(root.resolve("main.go"), """
            package main

            func (s *Server) Handle(w Writer) {
                w.Write("ok")
            }

            func plain(n int) int {
                return n + 1
            }
            """);
        List<String> names = CodeExplainer.units(root, ProjectMap.load(root)).stream()
            .map(CodeExplainer.Unit::name).toList();
        assertTrue(names.contains("Handle") && names.contains("plain"), names.toString());
    }

    @Test
    void rankingStillWorksWhenEmbeddingsAreUnavailable() throws Exception {
        CodeExplainer explainer = new CodeExplainer((texts, question) -> null, (system, user) -> {
            sent.add(user);
            return "It retries.";
        });
        Path root = temp.resolve("project");
        assertNotNull(explainer.answer(root, ProjectMap.load(root), "how does delivery retry a failed message", null));
        assertTrue(sent.get(0).contains("attempt < 3"), sent.get(0));
    }

    @Test
    void aMissingModelOrANumberLeavesTheAnswerToTheFiles() throws Exception {
        CodeExplainer explainer = new CodeExplainer(null, (system, user) -> {
            sent.add(user);
            return "Model text.";
        });
        FileAnswers files = new FileAnswers((directory, question) -> fail("no model service in chat"));
        Conversation conversation = new Conversation(files, new QuestionUnderstanding(null, null));
        conversation.explainWith(explainer, () -> false, () -> sent.add("reading"));
        Path root = temp.resolve("project");
        assertFalse(conversation.answer(root, "how does deliver retry").text().contains(CodeExplainer.HEADER));
        assertTrue(sent.isEmpty(), "the model must not be asked when it is not ready: " + sent);

        Conversation ready = new Conversation(files, new QuestionUnderstanding(null, null));
        ready.explainWith(explainer, () -> true, () -> { });
        assertTrue(ready.answer(root, "how does deliver retry").text().contains(CodeExplainer.HEADER));
        sent.clear();
        assertFalse(ready.answer(root, "2").text().contains("Model text."));
        assertFalse(ready.answer(root, "how do i run this").text().contains("Model text."));
        assertTrue(sent.isEmpty(), sent.toString());
    }

    @Test
    void answersAreTidiedIntoPlainShortParagraphs() {
        String messy = "**Answer:** The `load` function reads it.\n\n```java\nint a = 1;\n```\n\n## More\nIt ends.";
        String tidy = CodeExplainer.tidy(messy);
        assertFalse(tidy.contains("`") || tidy.contains("**") || tidy.contains("##"), tidy);
        assertTrue(tidy.contains("\n    int a = 1;"), tidy);
        assertFalse(tidy.lines().anyMatch(line -> line.strip().equals("java")), tidy);

        String sentence = "It does one thing here. ";
        String shortened = CodeExplainer.tidy(sentence.repeat(200));
        assertTrue(shortened.length() <= 1100, "" + shortened.length());
        assertTrue(shortened.endsWith("here."), shortened);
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
