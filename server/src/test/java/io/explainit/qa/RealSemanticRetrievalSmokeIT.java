package io.explainit.qa;

import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.CodeIndexStatus;
import io.explainit.indexing.EmbeddingGenerationService;
import io.explainit.indexing.EmbeddingStore;
import io.explainit.indexing.SourceChunker;
import io.explainit.inference.EmbeddingConfiguration;
import io.explainit.inference.OllamaClient;
import io.explainit.inference.OllamaEmbeddingClient;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledIfSystemProperty(named = "explainit.realEmbeddings", matches = "true")
class RealSemanticRetrievalSmokeIT {
    @TempDir Path root;

    @Test
    void retrievesRelatedSourceWithoutSharedQueryWords() throws Exception {
        EmbeddingConfiguration config = EmbeddingConfiguration.fromEnvironment();
        assumeTrue(new OllamaClient().listModels().stream().anyMatch(model ->
            model.local() && OllamaClient.matchesModel(config.model(), model.name())),
            "The configured local embedding model is not installed.");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Vault.java"),
            "class Vault {\n"
                + " byte[] seal(byte[] secret) throws Exception {\n"
                + "  return java.security.MessageDigest.getInstance(\"SHA-256\").digest(secret);\n"
                + " }\n}\n");
        Files.writeString(root.resolve("src/Sorter.java"),
            "class Sorter {\n"
                + " void arrange(java.util.List<String> values) { java.util.Collections.sort(values); }\n"
                + "}\n");
        CodeIndexService index = new CodeIndexService();
        var indexed = index.index(root);
        assertEquals(CodeIndexStatus.COMPLETE, indexed.getStatus());
        String id = indexed.getProjects().stream().filter(p -> !p.getFiles().isEmpty()).findFirst().orElseThrow().getId();
        OllamaEmbeddingClient client = new OllamaEmbeddingClient(config);
        var generation = new EmbeddingGenerationService(new EmbeddingStore(), new SourceChunker(), client)
            .index(root, id, ignored -> { });
        String question = "How are credentials converted into irreversible hashes?";
        IndexEvidenceRetriever lexical = new IndexEvidenceRetriever(index);
        assertTrue(lexical.retrieve(root, question).snippets().isEmpty());
        HybridEvidenceRetriever hybrid = new HybridEvidenceRetriever(lexical, new EmbeddingStore(), () -> client);
        String status = hybrid.status(root);
        assertTrue(status.contains("Semantic index: available"), status);
        assertTrue(status.contains("Embedding model: available"), status);
        assertTrue(status.contains("Semantic retrieval: available"), status);
        var result = hybrid.retrieve(root, question);
        assertTrue(result.warnings().stream().noneMatch(warning -> warning.contains("Semantic retrieval unavailable")),
            result.warnings().toString());
        assertFalse(result.snippets().isEmpty());
        assertEquals("src/Vault.java", result.snippets().get(0).path());
        assertTrue(result.snippets().stream().anyMatch(s -> s.content().contains("SHA-256")));
        System.out.printf("Real semantic retrieval: generated=%d lexical=0 first=%s snippets=%d%n",
            generation.generated(), result.snippets().get(0).citation(), result.snippets().size());
    }
}
