package io.explainit.inference;

import java.util.List;

public interface EmbeddingInference {
    LocalEmbedding.Identity identity() throws InferenceException, InterruptedException;

    LocalEmbedding.Result embed(LocalEmbedding.Purpose purpose, List<String> texts)
        throws InferenceException, InterruptedException;
}
