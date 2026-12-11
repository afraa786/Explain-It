package io.explainit.inference;

import java.util.List;

public interface LocalEmbedding extends EmbeddingInference {
    enum Purpose {
        DOCUMENT("search_document: "), QUERY("search_query: ");

        private final String prefix;

        Purpose(String prefix) {
            this.prefix = prefix;
        }

        public String prefix() {
            return prefix;
        }
    }

    record Result(String model, String digest, int dimensions, List<List<Float>> vectors) {
        public Result {
            vectors = vectors.stream().map(List::copyOf).toList();
        }
    }

    record Identity(String model, String digest, int dimensions) { }

    Identity identity() throws InferenceException, InterruptedException;

    Result embed(Purpose purpose, List<String> texts) throws InferenceException, InterruptedException;

    default Result embed(Purpose purpose, String text) throws InferenceException, InterruptedException {
        return embed(purpose, List.of(text));
    }
}
