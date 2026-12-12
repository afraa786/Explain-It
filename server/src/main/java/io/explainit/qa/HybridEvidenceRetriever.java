package io.explainit.qa;

import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.EmbeddingStore;
import io.explainit.indexing.IndexedFile;
import io.explainit.indexing.SourceChunker;
import io.explainit.indexing.VerifiedSource;
import io.explainit.inference.EmbeddingConfiguration;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalEmbedding;
import io.explainit.inference.OllamaEmbeddingClient;
import java.io.IOException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

public final class HybridEvidenceRetriever implements EvidenceRetriever {
    private static final int MAX_RESULTS = 6;
    private static final int MAX_SEMANTIC_CANDIDATES = 24;
    private static final int RRF_OFFSET = 60;
    private static final double MIN_SIMILARITY = 0.2;
    private final EvidenceRetriever lexical;
    private final EmbeddingStore store;
    private final Supplier<LocalEmbedding> embedding;

    public HybridEvidenceRetriever(EvidenceRetriever lexical, EmbeddingStore store, Supplier<LocalEmbedding> embedding) {
        this.lexical = Objects.requireNonNull(lexical);
        this.store = Objects.requireNonNull(store);
        this.embedding = Objects.requireNonNull(embedding);
    }

    public static HybridEvidenceRetriever create(CodeIndexService index) {
        return new HybridEvidenceRetriever(new IndexEvidenceRetriever(index), new EmbeddingStore(),
            () -> new OllamaEmbeddingClient(EmbeddingConfiguration.fromEnvironment()));
    }

    public String status(Path projectDirectory) {
        EmbeddingStore.Model published = null;
        String indexStatus;
        try {
            EmbeddingStore.Snapshot snapshot = store.snapshot(projectDirectory);
            published = store.publishedModel(projectDirectory, snapshot, SourceChunker.VERSION);
            indexStatus = "available (" + published.name() + ")";
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            indexStatus = "unavailable (" + detail(e) + ")";
        }
        LocalEmbedding.Identity identity = null;
        String modelStatus;
        try {
            identity = embedding.get().identity();
            if (identity.digest() == null) {
                modelStatus = "unavailable (model digest is missing)";
            } else {
                modelStatus = "available (" + identity.model() + ")";
            }
        } catch (InferenceException | IllegalArgumentException | SecurityException e) {
            modelStatus = "unavailable (" + detail(e) + ")";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            modelStatus = "unavailable (check interrupted)";
        }
        boolean ready = published != null && identity != null
            && published.name().equals(identity.model())
            && Objects.equals(published.digest(), identity.digest())
            && published.dimensions() == identity.dimensions();
        String retrieval = ready ? "available (query not tested)" : "unavailable; using lexical fallback";
        if (published != null && identity != null && !ready) {
            retrieval += " (configured model does not match the published index)";
        }
        return "Semantic index: " + indexStatus + "\nEmbedding model: " + modelStatus
            + "\nSemantic retrieval: " + retrieval;
    }

    private static String detail(Exception error) {
        return error.getMessage() == null ? "check failed" : error.getMessage();
    }

    @Override
    public Result retrieve(Path projectDirectory, String question) throws IOException, InterruptedException {
        Result base = lexical.retrieve(projectDirectory, question);
        try {
            SemanticEvidence semantic = semantic(projectDirectory, question);
            base = lexical.retrieve(projectDirectory, question);
            store.loadPublished(semantic.root(), semantic.snapshot(), semantic.model(), SourceChunker.VERSION);
            boolean broad = EvidenceFilter.isBroad(question);
            List<Snippet> fused = fuse(base.snippets(), semantic.snippets().stream()
                .filter(snippet -> !broad || !EvidenceFilter.excluded(snippet.path(), question)).toList());
            if (broad || IndexEvidenceRetriever.isStructureQuestion(question)) {
                List<Snippet> prioritized = new ArrayList<>();
                base.snippets().stream().limit(3).forEach(prioritized::add);
                for (Snippet snippet : fused) {
                    if (prioritized.stream().noneMatch(value -> value.path().equals(snippet.path()))) {
                        prioritized.add(snippet);
                    }
                    if (prioritized.size() >= MAX_RESULTS) break;
                }
                fused = prioritized;
            }
            return new Result(fused, base.warnings());
        } catch (IOException | InferenceException | IllegalArgumentException | SecurityException e) {
            base = lexical.retrieve(projectDirectory, question);
            List<String> warnings = new ArrayList<>(base.warnings());
            warnings.add("Semantic retrieval unavailable; using lexical search. "
                + (e.getMessage() == null ? "Retry semantic indexing." : e.getMessage()));
            return new Result(base.snippets(), warnings);
        }
    }

    private SemanticEvidence semantic(Path directory, String question)
        throws IOException, InferenceException, InterruptedException {
        Path root = directory.toAbsolutePath().normalize().toRealPath(LinkOption.NOFOLLOW_LINKS);
        EmbeddingStore.Snapshot snapshot = store.snapshot(root);
        LocalEmbedding client = embedding.get();
        LocalEmbedding.Identity identity = client.identity();
        if (identity.digest() == null) throw new IOException("Model digest unavailable; retry indexing.");
        EmbeddingStore.Model model = new EmbeddingStore.Model(identity.model(), identity.digest(), identity.dimensions());
        List<EmbeddingStore.Embedding> entries = store.loadPublished(root, snapshot, model, SourceChunker.VERSION);
        LocalEmbedding.Result query = client.embed(LocalEmbedding.Purpose.QUERY, question);
        if (!identity.model().equals(query.model()) || !identity.digest().equals(query.digest())
            || identity.dimensions() != query.dimensions() || query.vectors().size() != 1
            || !identity.equals(client.identity())) {
            throw new IOException("Embedding model changed during retrieval; retry.");
        }
        entries = store.loadPublished(root, snapshot, model, SourceChunker.VERSION);
        List<Float> vector = query.vectors().get(0);
        Map<String, IndexedFile> files = new HashMap<>();
        snapshot.project().getFiles().forEach(file -> files.put(file.getId(), file));
        List<Scored> scored = new ArrayList<>();
        for (EmbeddingStore.Embedding entry : entries) {
            IndexedFile file = files.get(entry.chunk().fileId());
            if (file == null || !snapshot.project().getId().equals(file.getProjectId())
                || !file.getHash().equals(entry.chunk().sourceHash())) {
                throw new IOException("Embedding ownership or source hash is invalid.");
            }
            double score = cosine(vector, entry.vector(), model.dimensions());
            if (score >= MIN_SIMILARITY) scored.add(new Scored(file, entry.chunk(), score));
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed()
            .thenComparing(value -> value.file().getRelativePath())
            .thenComparingInt(value -> value.chunk().startLine())
            .thenComparing(value -> value.chunk().chunkId()));
        List<Snippet> result = new ArrayList<>();
        Map<String, Integer> perFile = new HashMap<>();
        Map<String, String[]> source = new HashMap<>();
        for (Scored candidate : scored) {
            String path = candidate.file().getRelativePath();
            if (perFile.getOrDefault(path, 0) >= 3) continue;
            String[] lines = source.get(path);
            if (lines == null) {
                lines = VerifiedSource.read(root, candidate.file()).split("\n", -1);
                source.put(path, lines);
            }
            int start = candidate.chunk().startLine();
            int end = Math.min(candidate.chunk().endLine(), start + 8);
            int lineCount = lines.length > 1 && lines[lines.length - 1].isEmpty() ? lines.length - 1 : lines.length;
            if (start < 1 || end > lineCount) {
                throw new IOException("Embedding source range is invalid; retry indexing.");
            }
            StringBuilder text = new StringBuilder();
            for (int line = start; line <= end; line++) {
                String value = lines[line - 1];
                if (value.endsWith("\r")) value = value.substring(0, value.length() - 1);
                if (value.length() > 240) value = value.substring(0, 240) + Snippet.TRUNCATION_MARKER;
                text.append(line).append(": ").append(value).append('\n');
            }
            result.add(new Snippet(path, start, end, text.toString()));
            perFile.merge(path, 1, Integer::sum);
            if (result.size() == MAX_SEMANTIC_CANDIDATES) break;
        }
        return new SemanticEvidence(root, snapshot, model, result);
    }

    static double cosine(List<Float> first, List<Float> second, int dimensions) throws IOException {
        if (first == null || second == null || first.size() != dimensions || second.size() != dimensions
            || dimensions < 1) throw new IOException("Embedding dimensions do not match.");
        double dot = 0, left = 0, right = 0;
        for (int i = 0; i < dimensions; i++) {
            Float a = first.get(i), b = second.get(i);
            if (a == null || b == null || !Float.isFinite(a) || !Float.isFinite(b)) {
                throw new IOException("Embedding vector contains invalid values.");
            }
            dot += (double) a * b;
            left += (double) a * a;
            right += (double) b * b;
        }
        if (left == 0 || right == 0) throw new IOException("Embedding vector has zero magnitude.");
        return dot / (Math.sqrt(left) * Math.sqrt(right));
    }

    static List<Snippet> fuse(List<Snippet> lexical, List<Snippet> semantic) {
        List<Ranked> ranked = new ArrayList<>();
        addRanks(ranked, lexical);
        addRanks(ranked, semantic);
        ranked.sort(Comparator.comparingDouble(Ranked::score).reversed()
            .thenComparing(value -> value.snippet.path())
            .thenComparingInt(value -> value.snippet.startLine())
            .thenComparingInt(value -> value.snippet.endLine()));
        List<Snippet> result = new ArrayList<>();
        Set<String> seenFiles = new HashSet<>();
        for (Ranked item : ranked) {
            if (seenFiles.add(item.snippet.path())) result.add(item.snippet);
            if (result.size() == MAX_RESULTS) return result;
        }
        for (Ranked item : ranked) {
            if (!result.contains(item.snippet)) result.add(item.snippet);
            if (result.size() == MAX_RESULTS) break;
        }
        return result;
    }

    private static void addRanks(List<Ranked> ranked, List<Snippet> snippets) {
        Set<Ranked> counted = new HashSet<>();
        for (int i = 0; i < snippets.size(); i++) {
            Snippet snippet = snippets.get(i);
            Ranked match = ranked.stream().filter(value -> overlaps(value.snippet, snippet)).findFirst().orElse(null);
            if (match == null) {
                match = new Ranked(snippet);
                ranked.add(match);
            }
            if (counted.add(match)) match.score += 1.0 / (RRF_OFFSET + i + 1);
        }
    }

    private static boolean overlaps(Snippet first, Snippet second) {
        return first.path().equals(second.path())
            && first.startLine() <= second.endLine() && second.startLine() <= first.endLine();
    }

    private record SemanticEvidence(Path root, EmbeddingStore.Snapshot snapshot, EmbeddingStore.Model model,
                                    List<Snippet> snippets) { }
    private record Scored(IndexedFile file, EmbeddingStore.Chunk chunk, double score) { }
    private static final class Ranked {
        private final Snippet snippet;
        private double score;
        private Ranked(Snippet snippet) { this.snippet = snippet; }
        private double score() { return score; }
    }
}
