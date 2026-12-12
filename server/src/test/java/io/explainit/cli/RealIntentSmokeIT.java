package io.explainit.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Intent accuracy with the installed models. Not part of the normal run:
 * mvnw test -Dtest=RealIntentSmokeIT [-Dintent.sets=a,b,ambiguous]
 */
class RealIntentSmokeIT {
    @TempDir
    Path root;

    @Test
    void intentsWithTheInstalledModels() throws Exception {
        ShieldProject.write(root);
        String sets = System.getProperty("intent.sets", "a");
        FileAnswers files = new FileAnswers((project, question) -> null);
        QuestionUnderstanding embeddingOnly = new QuestionUnderstanding(new OllamaIntent.Vectors(), null);
        QuestionUnderstanding withModel = new QuestionUnderstanding(new OllamaIntent.Vectors(),
            new OllamaIntent.Chooser(() -> true));
        assertTrue(embeddingOnly.prepare() && withModel.prepare(), "nomic-embed-text and Ollama are needed");
        for (String set : sets.split(",")) {
            if (set.equals("ambiguous")) {
                ambiguous(new Conversation(files, withModel));
                continue;
            }
            List<IntentQuestions.Case> cases = set.equals("a") ? FreshQuestions.a() : FreshQuestions.b();
            measure(set + " embeddings only", new Conversation(files, embeddingOnly), cases);
            measure(set + " with chat model", new Conversation(files, withModel), cases);
        }
    }

    private void measure(String label, Conversation conversation, List<IntentQuestions.Case> cases) throws Exception {
        int right = 0;
        long slowest = 0;
        StringBuilder wrong = new StringBuilder();
        for (var one : cases) {
            long asked = System.nanoTime();
            var result = conversation.understand(root, one.question());
            slowest = Math.max(slowest, System.nanoTime() - asked);
            if (result.intent() == one.intent()) right++;
            else wrong.append(String.format("%n  %s -> %s (%s %.3f), not %s", one.question(), result.intent(),
                result.method(), result.confidence(), one.intent()));
        }
        System.out.printf("REAL %s: %d/%d = %.1f%%, slowest %d ms%s%n", label, right, cases.size(),
            100.0 * right / cases.size(), slowest / 1_000_000, wrong);
    }

    private void ambiguous(Conversation conversation) throws Exception {
        for (List<String> one : FreshQuestions.ambiguous()) {
            long asked = System.nanoTime();
            var result = conversation.understand(root, one.get(0));
            System.out.printf("AMBIGUOUS %-40s %-22s %-10s %5.1f s %s%n", one.get(0), result.intent(), result.method(),
                (System.nanoTime() - asked) / 1e9, one.get(1).contains(result.intent().name()) ? "sensible" : "NOT sensible");
        }
    }
}
