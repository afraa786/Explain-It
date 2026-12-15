package io.explainit.cli;

import io.explainit.inference.EmbeddingConfiguration;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalEmbedding;
import io.explainit.inference.LocalInference;
import io.explainit.inference.LocalInferenceConfiguration;
import io.explainit.inference.OllamaClient;
import io.explainit.inference.OllamaEmbeddingClient;
import io.explainit.qa.ProjectMap;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.ObjectMapper;

/** The local models behind question understanding. Each gives up quietly, within its time. */
final class OllamaIntent {
    private static final URI OLLAMA = URI.create("http://127.0.0.1:11434");
    private static final Duration CONNECT = Duration.ofMillis(300);
    private static final Duration QUESTION = Duration.ofMillis(800);
    private static final Duration CHOICE = Duration.ofSeconds(10);

    private OllamaIntent() { }

    /** Vectors from the embedding model; the example vectors are kept on disk per model. */
    /** Vectors for whole functions and for the question asked about them. */
    static final class CodeVectors implements CodeExplainer.Vectors {
        @Override
        public List<float[]> embed(List<String> texts, boolean question) throws InterruptedException {
            try {
                LocalEmbedding model = new OllamaEmbeddingClient(EmbeddingConfiguration.fromEnvironment(), OLLAMA,
                    CONNECT, Duration.ofSeconds(90));
                List<float[]> vectors = new ArrayList<>();
                List<String> batch = new ArrayList<>();
                int bytes = 0;
                for (String text : texts) {
                    int size = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 32;
                    if (!batch.isEmpty() && (batch.size() == OllamaEmbeddingClient.MAX_BATCH
                        || bytes + size > OllamaEmbeddingClient.MAX_BATCH_BYTES)) {
                        embed(model, batch, question, vectors);
                        batch.clear();
                        bytes = 0;
                    }
                    batch.add(text);
                    bytes += size;
                }
                if (!batch.isEmpty()) embed(model, batch, question, vectors);
                return vectors;
            } catch (InferenceException | IllegalArgumentException e) {
                return null;
            }
        }

        private static void embed(LocalEmbedding model, List<String> batch, boolean question, List<float[]> into)
            throws InferenceException, InterruptedException {
            into.addAll(Vectors.convert(model.embed(question ? LocalEmbedding.Purpose.QUERY
                : LocalEmbedding.Purpose.DOCUMENT, batch).vectors()));
        }
    }

    static final class Vectors implements QuestionUnderstanding.Embedder {
        private final EmbeddingConfiguration configuration = EmbeddingConfiguration.fromEnvironment();

        record Stored(String key, List<float[]> vectors) { }

        @Override
        public List<float[]> embed(List<String> texts, boolean examples) throws InterruptedException {
            try {
                LocalEmbedding model = new OllamaEmbeddingClient(configuration, OLLAMA, CONNECT,
                    examples ? Duration.ofSeconds(90) : QUESTION);
                if (!examples) return convert(model.embed(LocalEmbedding.Purpose.QUERY, texts).vectors());
                String key = model.identity().digest() + "|" + texts.hashCode();
                Path cache = ProjectMap.cacheDirectory(Path.of("intent-examples")).resolve("intent-examples.json");
                ObjectMapper mapper = new ObjectMapper();
                if (Files.isRegularFile(cache, LinkOption.NOFOLLOW_LINKS)) {
                    Stored stored = mapper.readValue(Files.readString(cache), Stored.class);
                    if (stored.key().equals(key)) return stored.vectors();
                }
                List<float[]> vectors = new ArrayList<>();
                for (int i = 0; i < texts.size(); i += OllamaEmbeddingClient.MAX_BATCH) {
                    vectors.addAll(convert(model.embed(LocalEmbedding.Purpose.QUERY,
                        texts.subList(i, Math.min(texts.size(), i + OllamaEmbeddingClient.MAX_BATCH))).vectors()));
                }
                Files.createDirectories(cache.getParent());
                Files.writeString(cache, mapper.writeValueAsString(new Stored(key, vectors)));
                return vectors;
            } catch (InferenceException | IOException | IllegalArgumentException
                     | tools.jackson.core.JacksonException e) {
                return null;
            }
        }

        private static List<float[]> convert(List<List<Float>> vectors) {
            return vectors.stream().map(values -> {
                float[] result = new float[values.size()];
                for (int i = 0; i < result.length; i++) result[i] = values.get(i);
                return result;
            }).toList();
        }
    }

    /** Asks the chat model for {"intent", "target"} when nothing else could tell. */
    static final class Chooser implements QuestionUnderstanding.Chooser {
        private static final String SYSTEM = """
            A developer is asking about a folder of source code. The question may be vague, misspelt or in
            romanised Hindi. Pick what they want. Reply with JSON only: {"intent": "...", "target": "..."}
            PROJECT_OVERVIEW: what it is, what it is for, how it works, a summary, "what is going on here"
            ARCHITECTURE: how the parts are arranged and call each other, what depends on what
            ENTRY_POINTS: where execution or reading should start
            HOW_TO_RUN: how to install, start, build or test it
            TECH_STACK: which languages, frameworks, databases or tools
            EXPLAIN_FILE_OR_SYMBOL: one particular file, class, function or folder that they name
            FIND_SYMBOL: where a named thing is defined or used
            DEPENDENCIES: which outside libraries or packages it needs
            COMPARE_PROJECTS: across several projects, which use something or what the author knows best
            LIST_PROJECTS: which projects are in the folder
            SMALLTALK: only a greeting, thanks, or a question about this assistant
            UNKNOWN: not about the software, or nothing to go on
            "target" is the file, folder or name asked about, or "" when none is named.""";
        private final BooleanSupplier available;

        Chooser(BooleanSupplier available) {
            this.available = available;
        }

        @Override
        public QuestionUnderstanding.Result choose(String question) throws InterruptedException {
            if (!available.getAsBoolean()) return null;
            OllamaClient.deadline(Instant.now().plus(CHOICE));
            try {
                return parse(new OllamaClient(OLLAMA, Duration.ofSeconds(1), CHOICE).completeJson(
                    LocalInferenceConfiguration.fromEnvironment().model(), List.of(
                        new LocalInference.Message(LocalInference.Role.SYSTEM, SYSTEM),
                        new LocalInference.Message(LocalInference.Role.USER, question))));
            } catch (InferenceException | IllegalArgumentException e) {
                return null;
            } finally {
                OllamaClient.deadline(null);
            }
        }
    }

    static QuestionUnderstanding.Result parse(String json) {
        if (json == null) return null;
        Matcher intent = Pattern.compile("\"intent\"\\s*:\\s*\"([A-Z_]+)\"").matcher(json);
        if (!intent.find()) return null;
        Matcher target = Pattern.compile("\"target\"\\s*:\\s*\"([^\"]{1,80})\"").matcher(json);
        for (var value : QuestionUnderstanding.Intent.values()) {
            if (!value.name().equals(intent.group(1)) || value == QuestionUnderstanding.Intent.UNKNOWN
                || value == QuestionUnderstanding.Intent.FOLLOW_UP) continue;
            return new QuestionUnderstanding.Result(value, null, target.find() ? target.group(1) : null, 0.5, "model");
        }
        return null;
    }

    /** Writes the project brief once, when a chat model is there and none is stored for these facts. */
    static void brief(Path root, FileAnswers files, boolean available, Duration limit) {
        if (!available) return;
        try {
            String sheet = ProjectBrief.factSheet(root, files.map(root));
            if (ProjectBrief.cached(root, sheet) != null) return;
            OllamaClient.deadline(Instant.now().plus(limit));
            try {
                ProjectBrief.write(root, sheet, new OllamaClient(), LocalInferenceConfiguration.fromEnvironment().model());
            } finally {
                OllamaClient.deadline(null);
            }
        } catch (IOException e) {
            // Without the files there is nothing to brief.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
