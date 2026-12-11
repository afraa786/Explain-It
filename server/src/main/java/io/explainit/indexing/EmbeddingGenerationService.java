package io.explainit.indexing;

import io.explainit.inference.EmbeddingConfiguration;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalEmbedding;
import io.explainit.inference.OllamaEmbeddingClient;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

public final class EmbeddingGenerationService implements SemanticIndexer {
    private final EmbeddingStore store;
    private final SourceChunker chunker;
    private final LocalEmbedding client;

    public EmbeddingGenerationService(EmbeddingStore store, SourceChunker chunker, LocalEmbedding client) {
        this.store = Objects.requireNonNull(store, "store");
        this.chunker = Objects.requireNonNull(chunker, "chunker");
        this.client = Objects.requireNonNull(client, "client");
    }

    public static EmbeddingGenerationService create() {
        return new EmbeddingGenerationService(new EmbeddingStore(), new SourceChunker(),
            new OllamaEmbeddingClient(EmbeddingConfiguration.fromEnvironment()));
    }

    @Override
    public Progress index(Path projectDirectory, String projectId, Consumer<Progress> progress)
        throws IOException, InferenceException, InterruptedException {
        Objects.requireNonNull(progress, "progress");
        Path root = projectDirectory.toAbsolutePath().normalize().toRealPath();
        EmbeddingStore.Snapshot snapshot = store.snapshot(root, projectId);
        if (snapshot.project().getFiles().isEmpty()) return new Progress(0, 0, 0);
        List<SourceChunker.SourceChunk> chunks = chunker.chunk(root, snapshot.project());
        progress.accept(new Progress(chunks.size(), 0, 0));
        LocalEmbedding.Identity identity = client.identity();
        if (identity.digest() == null) {
            throw new IOException("Ollama did not provide a model digest; embedding reuse cannot be verified.");
        }
        EmbeddingStore.Model model = new EmbeddingStore.Model(
            identity.model(), identity.digest(), identity.dimensions());
        Map<EmbeddingStore.Chunk, EmbeddingStore.Embedding> reusable = new HashMap<>();
        for (EmbeddingStore.Embedding entry : store.loadReusable(root, snapshot, model, SourceChunker.VERSION)) {
            reusable.put(entry.chunk(), entry);
        }
        List<EmbeddingStore.Embedding> complete = new ArrayList<>();
        List<SourceChunker.SourceChunk> missing = new ArrayList<>();
        int reused = 0;
        for (SourceChunker.SourceChunk chunk : chunks) {
            EmbeddingStore.Embedding existing = reusable.get(chunk.chunk());
            if (existing != null) {
                complete.add(existing);
                reused++;
            } else {
                missing.add(chunk);
            }
        }
        int generated = 0;
        progress.accept(new Progress(chunks.size(), reused, generated));
        int offset = 0;
        while (offset < missing.size()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Embedding generation interrupted.");
            List<SourceChunker.SourceChunk> batch = new ArrayList<>();
            int batchBytes = 0;
            while (offset < missing.size() && batch.size() < OllamaEmbeddingClient.MAX_BATCH) {
                SourceChunker.SourceChunk next = missing.get(offset);
                int bytes = (LocalEmbedding.Purpose.DOCUMENT.prefix() + next.text())
                    .getBytes(StandardCharsets.UTF_8).length;
                if (bytes > OllamaEmbeddingClient.MAX_INPUT_BYTES || bytes > OllamaEmbeddingClient.MAX_BATCH_BYTES) {
                    throw new IOException("A source chunk exceeds the embedding request limit.");
                }
                if (!batch.isEmpty() && batchBytes + bytes > OllamaEmbeddingClient.MAX_BATCH_BYTES) break;
                batch.add(next);
                batchBytes += bytes;
                offset++;
            }
            LocalEmbedding.Result result = client.embed(LocalEmbedding.Purpose.DOCUMENT,
                batch.stream().map(SourceChunker.SourceChunk::text).toList());
            if (!identity.model().equals(result.model()) || !Objects.equals(identity.digest(), result.digest())
                || identity.dimensions() != result.dimensions() || result.vectors().size() != batch.size()) {
                throw new IOException("The embedding model or vector dimensions changed during generation; retry.");
            }
            for (int i = 0; i < batch.size(); i++) {
                List<Float> vector = result.vectors().get(i);
                if (vector.size() != model.dimensions() || vector.stream().anyMatch(value -> !Float.isFinite(value))) {
                    throw new IOException("The embedding model returned an invalid vector.");
                }
                complete.add(new EmbeddingStore.Embedding(batch.get(i).chunk(), vector));
            }
            generated += batch.size();
            progress.accept(new Progress(chunks.size(), reused, generated));
        }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Embedding generation interrupted.");
        if (!identity.equals(client.identity())) {
            throw new IOException("The embedding model changed during generation; retry.");
        }
        Set<EmbeddingStore.Chunk> expected = new LinkedHashSet<>();
        for (SourceChunker.SourceChunk chunk : chunks) expected.add(chunk.chunk());
        store.publishComplete(root, snapshot, model, SourceChunker.VERSION, expected, complete);
        return new Progress(chunks.size(), reused, generated);
    }
}
