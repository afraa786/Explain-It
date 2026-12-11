package io.explainit.indexing;

import io.explainit.inference.EmbeddingConfiguration;
import io.explainit.inference.LocalEmbedding;
import io.explainit.inference.OllamaClient;
import io.explainit.inference.OllamaEmbeddingClient;
import io.explainit.cli.IndexCommand;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledIfSystemProperty(named = "explainit.realEmbeddings", matches = "true")
class RealEmbeddingIndexSmokeIT {
    @TempDir Path root;

    @Test
    void generatesAndReusesLocalEmbeddings() throws Exception {
        EmbeddingConfiguration config = EmbeddingConfiguration.fromEnvironment();
        assumeTrue(new OllamaClient().listModels().stream().anyMatch(model ->
            model.local() && OllamaClient.matchesModel(config.model(), model.name())),
            "The configured embedding model is not installed locally.");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Login.java"),
            "class Login {\n  boolean login(String name) { return name != null; }\n}\n");
        Files.writeString(root.resolve("src/Store.java"),
            "class Store {\n  String get() { return \"example\"; }\n}\n");
        CodeIndexResult indexed = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.COMPLETE, indexed.getStatus());
        String id = indexed.getProjects().stream().filter(project -> !project.getFiles().isEmpty())
            .findFirst().orElseThrow().getId();
        StringWriter output = new StringWriter();
        StringWriter errors = new StringWriter();
        CommandLine cli = new CommandLine(new IndexCommand());
        cli.setOut(new PrintWriter(output, true));
        cli.setErr(new PrintWriter(errors, true));
        assertEquals(0, cli.execute(root.toString()), errors.toString());
        var summary = Pattern.compile("Semantic summary: chunks=(\\d+) reused=(\\d+) generated=(\\d+) failures=(\\d+)")
            .matcher(output.toString());
        assertTrue(summary.find(), output.toString());
        int chunks = Integer.parseInt(summary.group(1));
        int generated = Integer.parseInt(summary.group(3));
        assertEquals(0, Integer.parseInt(summary.group(4)), errors.toString());
        LocalEmbedding client = new OllamaEmbeddingClient(config);
        EmbeddingStore store = new EmbeddingStore();
        EmbeddingGenerationService service = new EmbeddingGenerationService(store, new SourceChunker(), client);
        SemanticIndexer.Progress second = service.index(root, id, ignored -> { });
        LocalEmbedding.Identity identity = client.identity();
        var stored = store.loadReusable(root, store.snapshot(root, id),
            new EmbeddingStore.Model(identity.model(), identity.digest(), identity.dimensions()), SourceChunker.VERSION);
        System.out.printf("Real local embedding indexing: chunks=%d generated=%d reused-on-rerun=%d stored=%d%n",
            chunks, generated, second.reused(), stored.size());
        assertTrue(generated >= 2);
        assertEquals(chunks, stored.size());
        assertEquals(0, second.generated());
        assertEquals(chunks, second.reused());
    }
}
