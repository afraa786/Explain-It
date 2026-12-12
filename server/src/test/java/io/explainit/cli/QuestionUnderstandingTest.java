package io.explainit.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.explainit.cli.QuestionUnderstanding.Intent;
import io.explainit.cli.QuestionUnderstanding.Result;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QuestionUnderstandingTest {
    @TempDir
    Path root;

    private FileAnswers files;

    @BeforeEach
    void project() throws IOException {
        ShieldProject.write(root);
        files = new FileAnswers((project, question) -> {
            throw new AssertionError("chat must not reach the model path: " + question);
        });
    }

    /** Stands in for the embedding model: shared words and letter groups make two texts similar. */
    static final class LetterGroups implements QuestionUnderstanding.Embedder {
        @Override
        public List<float[]> embed(List<String> texts, boolean examples) {
            return texts.stream().map(text -> {
                float[] vector = new float[1024];
                for (String word : text.toLowerCase().split("[^a-z0-9_.]+")) {
                    if (word.isEmpty()) continue;
                    vector[Math.floorMod(word.hashCode(), vector.length)] += 2;
                    String padded = " " + word + " ";
                    for (int i = 0; i + 3 <= padded.length(); i++) {
                        vector[Math.floorMod(padded.substring(i, i + 3).hashCode(), vector.length)] += 1;
                    }
                }
                return vector;
            }).toList();
        }
    }

    private double accuracy(QuestionUnderstanding understanding, List<IntentQuestions.Case> cases, double needed)
        throws Exception {
        Conversation conversation = new Conversation(files, understanding);
        List<String> wrong = new ArrayList<>();
        for (IntentQuestions.Case one : cases) {
            Result result = conversation.understand(root, one.question());
            if (result.intent() != one.intent()) {
                wrong.add(one.question() + " -> " + result.intent() + " (" + result.method() + "), not " + one.intent());
            }
        }
        double accuracy = 1 - (double) wrong.size() / cases.size();
        String report = String.format("%d questions, %.1f%% right%n%s", cases.size(), accuracy * 100,
            String.join("\n", wrong));
        System.out.println(report);
        assertTrue(accuracy >= needed, report);
        return accuracy;
    }

    @Test
    void thereAreAtLeastEightyQuestionsCoveringEveryIntent() {
        assertTrue(IntentQuestions.main().size() >= 80, "" + IntentQuestions.main().size());
        for (Intent intent : Intent.values()) {
            assertTrue(IntentQuestions.main().stream().anyMatch(one -> one.intent() == intent), intent.name());
        }
    }

    @Test
    void intentsWithEmbeddingsMocked() throws Exception {
        QuestionUnderstanding understanding = new QuestionUnderstanding(new LetterGroups(), null);
        assertTrue(understanding.prepare());
        accuracy(understanding, IntentQuestions.main(), 0.90);
    }

    @Test
    void intentsWithRulesAndKeywordsOnly() throws Exception {
        accuracy(new QuestionUnderstanding(null, null), IntentQuestions.main(), 0.80);
    }

    @Test
    void anUnavailableEmbeddingModelFallsBackQuietly() throws Exception {
        QuestionUnderstanding understanding = new QuestionUnderstanding((texts, examples) -> null, null);
        assertTrue(!understanding.prepare());
        assertEquals(Intent.HOW_TO_RUN, new Conversation(files, understanding).understand(root, "how to run").intent());
    }

    @Test
    void theChatModelIsOnlyAskedWhenNothingElseCanTell() throws Exception {
        List<String> asked = new ArrayList<>();
        Conversation conversation = new Conversation(files, new QuestionUnderstanding(null, question -> {
            asked.add(question);
            return OllamaIntent.parse("{\"intent\": \"EXPLAIN_FILE_OR_SYMBOL\", \"target\": \"feature\"}");
        }));
        conversation.understand(root, "how to run");
        assertTrue(asked.isEmpty(), asked.toString());
        Result result = conversation.understand(root, "that numbers thing please");
        assertEquals("model", result.method());
        assertEquals("models/feature.py", result.target().path());
    }

    @Test
    void namesAreMatchedLoosely() throws Exception {
        Conversation conversation = new Conversation(files, new QuestionUnderstanding(null, null));
        for (String[] one : new String[][] {
            {"explain analyzer", "brower-extension/analyzer.js"}, {"explain analyser", "brower-extension/analyzer.js"},
            {"explain the extension", "brower-extension"}, {"explain the frontend", "frontend"},
            {"explain the fronted", "frontend"}, {"what about the models folder", "models"},
            {"what does feature.py do", "models/feature.py"}, {"where is threat_intel used", "models/threat_intel.py"},
            {"explain FeatureExtraction", "models/feature.py"}, {"who calls scoreMessage", "brower-extension/analyzer.js"}}) {
            Result result = conversation.understand(root, one[0]);
            assertTrue(result.target() != null, one[0]);
            assertEquals(one[1], result.target().path(), one[0]);
        }
    }

    private String ask(Conversation conversation, String question) throws Exception {
        return conversation.answer(root, question).text();
    }

    private Conversation conversation() {
        return new Conversation(files, new QuestionUnderstanding(null, null));
    }

    @Test
    void theOverviewDescribesEveryProjectAndHowTheyCallEachOther() throws Exception {
        String text = ask(conversation(), "whats this project about");
        assertTrue(text.startsWith("Warns about phishing links before they are opened. [1]"), text);
        assertTrue(text.contains("This folder holds 3 projects: brower-extension"), text);
        assertTrue(text.contains("Key parts"), text);
        assertTrue(text.contains("Flags likely phishing mail."), text);
        assertTrue(text.contains("Serves the phishing model over HTTP."), text);
        assertTrue(text.contains("browser extension"), text);
        assertTrue(text.contains("Next.js"), text);
        assertTrue(text.contains("frontend calls /predict of models"), text);
        assertTrue(text.contains(AnswerLayout.SOURCES), text);
        assertTrue(!text.contains("create-next-app") && !text.contains("**") && !text.contains("<img"), text);
        assertTrue(!text.contains("development server"), "generator README is not a description: " + text);
        assertTrue(text.lines().allMatch(line -> line.length() <= AnswerLayout.WIDTH), text);
    }

    @Test
    void aFileIsExplainedWithItsCommentImportsAndUsers() throws Exception {
        String text = ask(conversation(), "explain analyzer");
        assertTrue(text.contains("Its own comment: Scores a message by its sender and links."), text);
        assertTrue(text.contains("scoreMessage"), text);
        assertTrue(text.matches("(?s).*background +-> analyzer.*"), text);
        String app = ask(conversation(), "explain app.py");
        assertTrue(app.contains("Imports") && app.contains("from flask import Flask"), app);
    }

    @Test
    void aFileLoadedByNameIsNotCalledUnused() throws Exception {
        java.nio.file.Files.writeString(root.resolve("rules.js"), "function weigh(link) { return 1; }\n");
        java.nio.file.Files.writeString(root.resolve("worker.js"), "importScripts(\"rules.js\");\n");
        assertEquals(List.of(CodeViews.cite("worker.js", 1)), PlainFiles.naming(root, "rules.js"));
    }

    @Test
    void usagesAreListedWithTheirLines() throws Exception {
        String text = ask(conversation(), "where is threat_intel used");
        assertTrue(text.contains("threat_intel is defined in models/threat_intel.py"), text);
        assertTrue(text.contains("intel = threat_intel.evaluate(\"u\")"), text);
        assertTrue(text.contains("models/app.py:"), text);
    }

    @Test
    void followUpsUseThePreviousTurn() throws Exception {
        Conversation conversation = conversation();
        ask(conversation, "explain analyzer");
        String opened = ask(conversation, "1");
        assertTrue(opened.startsWith("[1] brower-extension/analyzer.js"), opened);
        assertTrue(opened.contains("export function scoreMessage"), opened);
        assertTrue(opened.lines().count() <= 16, opened);
        assertTrue(ask(conversation, "why").contains("The last answer rests on these lines"));
        assertTrue(ask(conversation, "tell me more").contains("Declares:"));
        assertTrue(ask(conversation, "explain it").contains("analyzer"));
        assertTrue(ask(conversation, "99").startsWith("The last answer has sources 1 to "));
        String models = ask(conversation, "what about the models folder");
        assertTrue(models.startsWith("Serves the phishing model over HTTP."), models);
        assertTrue(ask(conversation, "more").contains("Serves the phishing model"));
        assertTrue(ask(conversation(), "2").startsWith("There is no earlier source to open."));
    }

    @Test
    void theSameFallbackIsNeverPrintedTwiceInARow() throws Exception {
        Conversation conversation = conversation();
        String before = "";
        for (int i = 0; i < 7; i++) {
            String text = ask(conversation, "asdfgh");
            assertTrue(text.endsWith(".") || text.endsWith("?"), text);
            assertTrue(!text.equals(before), text);
            before = text;
        }
        assertTrue(ask(conversation(), "asdfgh").contains("Do you mean: what this project does, how to run it"));
    }

    @Test
    void keywordSearchSkipsDataFiles() throws Exception {
        LiveSearch.Result search = LiveSearch.run(root, "zebra");
        assertEquals(null, search.text());
        assertTrue(ask(conversation(), "purple zebra").startsWith("I am not sure what you mean."));
    }

    @Test
    void onlyHandWrittenReadmesDescribeAProject() {
        assertTrue(ProjectParts.boilerplate(List.of("# React + Vite", "", "This template provides a minimal setup")));
        assertTrue(ProjectParts.boilerplate(List.of("bootstrapped with [`create-next-app`](x).")));
        assertTrue(!ProjectParts.boilerplate(List.of("# Shield", "Warns about links.")));
        assertEquals("Scan a folder. Read it.", ProjectParts.clean("<b>Scan</b> a `folder`. **Read** it.", 100));
        assertEquals("One sentence that is long enough to keep here.",
            ProjectParts.clean("One sentence that is long enough to keep here. And a second one that is cut.", 60));
    }

    @Test
    void theBriefKeepsOnlySentencesTheFactsSupport() throws Exception {
        String sheet = ProjectBrief.factSheet(root, files.map(root));
        assertTrue(sheet.contains("made of:") && sheet.contains("Flask"), sheet);
        assertEquals("It warns about phishing links. It serves a model with Flask.", ProjectBrief.accept(
            "It warns about phishing links. It stores data in MongoDB. It serves a model with Flask.", sheet));
        assertEquals(null, ProjectBrief.accept("It is written in Rust. It uses Kafka.", sheet));
        String announced = ProjectBrief.accept("Here is a 3-5 sentence brief for a new developer: "
            + "It warns about phishing links. It serves a model with Flask.", sheet);
        assertEquals("It warns about phishing links. It serves a model with Flask.", announced);
    }

    @Test
    void explainIntentShowsWhatDecided() throws Exception {
        Conversation conversation = conversation();
        ask(conversation, "explain analyzer");
        assertEquals("intent=EXPLAIN_FILE_OR_SYMBOL target=FILE brower-extension/analyzer.js confidence=1.00 method=rule",
            conversation.explainIntent());
    }

    @Test
    void understandingWithoutAModelTakesUnderASecond() throws Exception {
        Conversation conversation = conversation();
        conversation.understand(root, "hello");
        long started = System.nanoTime();
        conversation.understand(root, "what is the logic about this project");
        assertTrue(System.nanoTime() - started < 1_000_000_000L);
    }
}
