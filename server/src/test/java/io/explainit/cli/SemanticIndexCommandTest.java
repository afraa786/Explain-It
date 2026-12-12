package io.explainit.cli;

import io.explainit.discovery.ProjectDiscoveryService;
import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.SemanticIndexer;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import io.explainit.qa.GroundedAnswerService;
import io.explainit.qa.IndexEvidenceRetriever;
import io.explainit.qa.QuestionAnswerer;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SemanticIndexCommandTest {
    @TempDir Path temp;

    @Test
    void missingModelKeepsLexicalIndexAndExplicitRetryReportsFailure() throws Exception {
        Path root = project("single");
        AtomicBoolean unavailable = new AtomicBoolean(true);
        SemanticIndexer semantic = (directory, projectId, progress) -> {
            if (unavailable.get()) throw new InferenceException(InferenceException.Reason.MODEL_NOT_FOUND,
                "Install the local embedding model.");
            SemanticIndexer.Progress result = new SemanticIndexer.Progress(2, 1, 1);
            progress.accept(result);
            return result;
        };
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        assertEquals(0, command(out, err, semantic).execute(root.toString()));
        assertTrue(Files.isRegularFile(root.resolve(".explainit/code-index.sqlite")));
        assertTrue(out.toString().contains("failures=1"));
        assertTrue(err.toString().contains("lexical index remains available"));
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        when(inference.completeJson(eq("chat"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"class Main {}\",\"citations\":[\"src/Main.java:1-1\"]}]}");
        QuestionAnswerer.Answer answer = new GroundedAnswerService(
            new IndexEvidenceRetriever(new CodeIndexService()), inference, () -> "chat")
            .answer(root, "What is Main?");
        assertEquals(QuestionAnswerer.Status.ANSWERED, answer.status());
        assertTrue(answer.text().contains("src/Main.java:1-1"));
        assertEquals(1, command(new StringWriter(), new StringWriter(), semantic)
            .execute("--retry-embeddings", root.toString()));
        unavailable.set(false);
        out = new StringWriter();
        assertEquals(0, command(out, new StringWriter(), semantic)
            .execute("--retry-embeddings", root.toString()));
        assertTrue(out.toString().contains("chunks=2 reused=1 generated=1 failures=0"));
    }

    @Test
    void partialIndexDoesNotInvokeSemanticGeneration() throws Exception {
        Path root = project("partial");
        AtomicInteger calls = new AtomicInteger();
        SemanticIndexer semantic = (directory, projectId, progress) -> {
            calls.incrementAndGet();
            return new SemanticIndexer.Progress(1, 0, 1);
        };
        assertEquals(0, command(new StringWriter(), new StringWriter(), semantic).execute(root.toString()));
        Files.writeString(root.resolve("src/Main.java"), "class Broken {\n");
        StringWriter out = new StringWriter();
        assertEquals(0, command(out, new StringWriter(), semantic).execute(root.toString()));
        assertTrue(out.toString().contains("Semantic indexing skipped"));
        assertEquals(1, calls.get());
        assertEquals(1, command(new StringWriter(), new StringWriter(), semantic)
            .execute("--retry-embeddings", root.toString()));
        assertEquals(1, calls.get());
    }

    @Test
    void skippedAssetsDoNotPreventSemanticIndexing() throws Exception {
        Path root = project("assets");
        Files.write(root.resolve("src/image.png"), new byte[] {(byte) 0xff, 0});
        Files.writeString(root.resolve("src/Page.astro"), "<main>Hello</main>");
        AtomicInteger calls = new AtomicInteger();
        SemanticIndexer semantic = (directory, projectId, progress) -> {
            calls.incrementAndGet();
            return new SemanticIndexer.Progress(1, 0, 1);
        };
        StringWriter out = new StringWriter();
        assertEquals(0, command(out, new StringWriter(), semantic).execute(root.toString()));
        assertEquals(1, calls.get());
        assertTrue(out.toString().contains("unsupported=1 binary=1"));
        assertTrue(out.toString().contains("failures=0"));
    }

    @Test
    void replIndexesOnMissingSnapshotAndCanRetry() throws Exception {
        Path root = project("repl");
        AtomicInteger calls = new AtomicInteger();
        SemanticIndexer semantic = (directory, projectId, progress) -> {
            calls.incrementAndGet();
            return new SemanticIndexer.Progress(1, 0, 1);
        };
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of());
        StringWriter out = new StringWriter();
        InteractiveRepl repl = new InteractiveRepl(new StringReader("/retry-embeddings\n/exit\n"),
            new PrintWriter(out, true), new PrintWriter(new StringWriter(), true), root,
            new CodeIndexService(), new ProjectDiscoveryService(), mock(QuestionAnswerer.class),
            new DoctorCommand(inference, () -> true, () -> "small"), false, () -> semantic);
        assertEquals(0, repl.run());
        assertTrue(out.toString().contains("No saved index; indexing"));
        assertTrue(out.toString().contains("Semantic summary:"));
        assertEquals(2, calls.get());
        InteractiveRepl reopened = new InteractiveRepl(new StringReader("/exit\n"),
            new PrintWriter(new StringWriter(), true), new PrintWriter(new StringWriter(), true), root,
            new CodeIndexService(), new ProjectDiscoveryService(), mock(QuestionAnswerer.class),
            new DoctorCommand(inference, () -> true, () -> "small"), false, () -> semantic);
        assertEquals(0, reopened.run());
        assertEquals(2, calls.get());
    }

    private Path project(String name) throws Exception {
        Path root = temp.resolve(name);
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Main.java"), "class Main {}\n");
        return root;
    }

    private CommandLine command(StringWriter out, StringWriter err, SemanticIndexer semantic) {
        CommandLine cli = new CommandLine(new IndexCommand(new CodeIndexService(), () -> semantic));
        cli.setOut(new PrintWriter(out, true));
        cli.setErr(new PrintWriter(err, true));
        return cli;
    }
}
