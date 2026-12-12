package io.explainit.indexing;

import io.explainit.inference.LocalEmbedding;
import io.explainit.inference.OllamaEmbeddingClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class SourceChunkerTest {
    @TempDir Path root;

    @Test
    void coversSourceExactlyAndSplitsLargeLinesWithoutDuplicatingSymbols() throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.createDirectories(root.resolve("target"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        String source = "package demo;\n// file-level prelude\nclass Example {\n"
            + "  void first() {\n    // " + "é".repeat(3000) + "\n  }\n"
            + "  void second() {}\n}\n";
        Files.writeString(root.resolve("src/Example.java"), source);
        Files.writeString(root.resolve(".env"), "SECRET=not-for-indexing");
        Files.writeString(root.resolve("target/Generated.java"), "class Generated {}");
        CodeIndexResult result = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.COMPLETE, result.getStatus());
        IndexedProject project = result.getProjects().stream()
            .filter(value -> !value.getFiles().isEmpty()).findFirst().orElseThrow();
        SourceChunker chunker = new SourceChunker();
        List<SourceChunker.SourceChunk> chunks = chunker.chunk(root.toRealPath(), project);
        assertEquals(chunks, chunker.chunk(root.toRealPath(), project));
        assertTrue(chunks.size() > 3);
        assertTrue(chunks.stream().allMatch(chunk -> chunk.relativePath().equals("src/Example.java")));
        assertTrue(chunks.stream().allMatch(chunk -> chunk.projectId().equals(project.getId())));
        assertTrue(chunks.stream().allMatch(chunk -> chunk.chunk().fileId().equals(project.getFiles().get(0).getId())));
        assertTrue(chunks.stream().allMatch(chunk ->
            (LocalEmbedding.Purpose.DOCUMENT.prefix() + chunk.text()).getBytes(StandardCharsets.UTF_8).length
                <= OllamaEmbeddingClient.MAX_INPUT_BYTES));
        assertEquals(chunks.size(), chunks.stream().map(value -> value.chunk().chunkId()).distinct().count());
        String header = "File: src/Example.java\n";
        assertEquals(source, chunks.stream().map(chunk -> chunk.text().substring(header.length()))
            .collect(java.util.stream.Collectors.joining()));
        for (IndexedSymbol symbol : project.getSymbols()) {
            assertTrue(chunks.stream().anyMatch(chunk -> chunk.chunk().startLine() == symbol.getStartLine()));
        }
        assertTrue(chunks.stream().filter(chunk ->
            chunk.chunk().startLine() == 5 && chunk.chunk().endLine() == 5).count() > 1);
    }

    @Test
    void createsAChunkForAnEmptyIndexedSource() throws Exception {
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("Empty.java"), "");
        IndexedProject project = new CodeIndexService().index(root).getProjects().stream()
            .filter(value -> !value.getFiles().isEmpty()).findFirst().orElseThrow();
        List<SourceChunker.SourceChunk> chunks = new SourceChunker().chunk(root.toRealPath(), project);
        assertEquals(1, chunks.size());
        assertEquals(1, chunks.get(0).chunk().startLine());
        assertEquals("File: Empty.java\n", chunks.get(0).text());
    }

    @Test
    void chunksOnlyTheReadableFilesOfAPartialIndex() throws Exception {
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("Valid.java"), "class Valid {}\n");
        Files.write(root.resolve("Binary.java"), new byte[] {0, 1, 2, 3});
        CodeIndexResult result = new CodeIndexService().index(root);
        assertEquals(CodeIndexStatus.PARTIAL, result.getStatus());
        IndexedProject project = result.getProjects().stream()
            .filter(value -> !value.getFiles().isEmpty()).findFirst().orElseThrow();
        var chunks = new SourceChunker().chunk(root.toRealPath(), project);
        assertEquals(1, chunks.size());
        assertEquals("File: Valid.java\n", chunks.get(0).text().substring(0, "File: Valid.java\n".length()));
    }
}
