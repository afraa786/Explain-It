package io.explainit.cli;

import io.explainit.discovery.ProjectDiscoveryService;
import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.CodeIndexStatus;
import io.explainit.indexing.EmbeddingStore;
import io.explainit.indexing.EmbeddingGenerationService;
import io.explainit.indexing.SemanticIndexer;
import io.explainit.indexing.SourceChunker;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalEmbedding;
import io.explainit.inference.LocalInference;
import io.explainit.qa.GroundedAnswerService;
import io.explainit.qa.HybridEvidenceRetriever;
import io.explainit.qa.IndexEvidenceRetriever;
import io.explainit.qa.QuestionAnswerer;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import picocli.CommandLine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InteractiveReplTest {
    @TempDir Path tempDir;

    @Test
    void handlesQuestionsFollowUpsClearHelpAndUnknownCommands() throws Exception {
        Path root = project();
        CodeIndexService index = new CodeIndexService();
        assertEquals(CodeIndexStatus.COMPLETE, index.index(root).getStatus());
        LocalInference inference = readyModel();
        QuestionAnswerer answerer = mock(QuestionAnswerer.class);
        when(answerer.answer(any(), anyString(), anyList())).thenReturn(
            new QuestionAnswerer.Answer(QuestionAnswerer.Status.ANSWERED,
                "Confirmed source: class Login {} [src/Login.java:1-1]"));
        String input = "/help\nHow does login work?\nWhat does it do?\n/unknown\n/clear\nAnd now?\n/quit\n";
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        InteractiveRepl repl = repl(root, input, index, inference, answerer, out, err);
        assertEquals(0, repl.run());
        assertTrue(out.toString().contains("Index: COMPLETE"));
        assertTrue(out.toString().contains("Ready: scan and chat work."));
        assertTrue(out.toString().contains("/status"));
        assertTrue(out.toString().contains("src/Login.java:1-1"));
        assertTrue(out.toString().contains("Conversation context cleared"));
        assertTrue(err.toString().contains("Unknown command"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<QuestionAnswerer.Turn>> history = ArgumentCaptor.forClass(List.class);
        verify(answerer, times(3)).answer(eq(root), anyString(), history.capture());
        assertTrue(history.getAllValues().get(0).isEmpty());
        assertEquals("How does login work?", history.getAllValues().get(1).get(0).question());
        assertTrue(history.getAllValues().get(2).isEmpty());
    }

    @Test
    void indexesOnRequestAndReportsModelUnavailableWithoutExiting() throws Exception {
        Path root = project();
        CodeIndexService index = new CodeIndexService();
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenThrow(new InferenceException(
            InferenceException.Reason.UNAVAILABLE, "runtime unavailable"));
        QuestionAnswerer answerer = mock(QuestionAnswerer.class);
        when(answerer.answer(any(), anyString(), anyList())).thenThrow(
            new InferenceException(InferenceException.Reason.UNAVAILABLE, "runtime unavailable"));
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        assertEquals(0, repl(root, "/status\n/index\nlogin\n/exit\n", index, inference, answerer, out, err).run());
        assertTrue(out.toString().contains("Index: missing"));
        assertTrue(out.toString().contains("Index status: COMPLETE"));
        assertTrue(out.toString().contains("runtime unavailable"));
        assertTrue(err.toString().contains("doctor"));
        assertTrue(out.toString().contains("Goodbye"));
        assertTrue(Files.isRegularFile(root.resolve(".explainit/code-index.sqlite")));
    }

    @Test
    void reportsSemanticFallbackAndContinuesAnsweringInTheRepl() throws Exception {
        Path root = project();
        CodeIndexService index = new CodeIndexService();
        index.index(root);
        LocalEmbedding embedding = mock(LocalEmbedding.class);
        when(embedding.identity()).thenThrow(new InferenceException(
            InferenceException.Reason.UNAVAILABLE, "local Ollama unavailable"));
        HybridEvidenceRetriever retriever = new HybridEvidenceRetriever(
            new IndexEvidenceRetriever(index), new EmbeddingStore(), () -> embedding);
        LocalInference inference = readyModel();
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"class Login {}\",\"citations\":[\"src/Login.java:1-1\"]}]}");
        QuestionAnswerer answerer = new GroundedAnswerService(retriever, inference, () -> "small");
        StringWriter out = new StringWriter();
        InteractiveRepl repl = new InteractiveRepl(new StringReader("Login\n/status\n/exit\n"),
            new PrintWriter(out, true), new PrintWriter(new StringWriter(), true), root, index,
            new ProjectDiscoveryService(), answerer, new DoctorCommand(inference, () -> true, () -> "small"),
            false, () -> (directory, projectId, progress) -> new SemanticIndexer.Progress(0, 0, 0),
            () -> retriever.status(root));
        assertEquals(0, repl.run());
        assertTrue(out.toString().contains("src/Login.java:1-1"));
        assertTrue(out.toString().contains("Semantic retrieval unavailable; using lexical search"));
        assertTrue(out.toString().contains("Embedding model: unavailable (local Ollama unavailable)"));
        assertTrue(out.toString().contains("Semantic retrieval: unavailable; using lexical fallback"));
        assertTrue(out.toString().contains("Goodbye"));
    }

    @Test
    void reportsActualSemanticReadinessBeforeFirstQuestion() throws Exception {
        Path root = project();
        CodeIndexService index = new CodeIndexService();
        var indexed = index.index(root);
        String id = indexed.getProjects().stream().filter(value -> !value.getFiles().isEmpty())
            .findFirst().orElseThrow().getId();
        LocalEmbedding embedding = mock(LocalEmbedding.class);
        when(embedding.identity()).thenReturn(new LocalEmbedding.Identity("local-embed", "a".repeat(64), 2));
        when(embedding.embed(eq(LocalEmbedding.Purpose.DOCUMENT), anyList())).thenAnswer(invocation -> {
            List<String> texts = invocation.getArgument(1);
            return new LocalEmbedding.Result("local-embed", "a".repeat(64), 2,
                texts.stream().map(text -> List.of(1f, 2f)).toList());
        });
        EmbeddingStore store = new EmbeddingStore();
        new EmbeddingGenerationService(store, new SourceChunker(), embedding).index(root, id, ignored -> { });
        HybridEvidenceRetriever retriever = new HybridEvidenceRetriever(new IndexEvidenceRetriever(index),
            store, () -> embedding);
        StringWriter out = new StringWriter();
        LocalInference inference = readyModel();
        InteractiveRepl repl = new InteractiveRepl(new StringReader("/exit\n"),
            new PrintWriter(out, true), new PrintWriter(new StringWriter(), true), root, index,
            new ProjectDiscoveryService(), mock(QuestionAnswerer.class),
            new DoctorCommand(inference, () -> true, () -> "small"), false,
            () -> (directory, projectId, progress) -> new SemanticIndexer.Progress(0, 0, 0),
            () -> retriever.status(root));
        assertEquals(0, repl.run());
        assertTrue(out.toString().contains("Semantic index: available (local-embed)"), out.toString());
        assertTrue(out.toString().contains("Embedding model: available (local-embed)"), out.toString());
        assertTrue(out.toString().contains("Semantic retrieval: available (query not tested)"), out.toString());
        verify(embedding, never()).embed(eq(LocalEmbedding.Purpose.QUERY), anyString());
    }

    @Test
    void boundsHistoryIgnoresRejectedAnswersAndSupportsMultiline() throws Exception {
        Path root = project();
        CodeIndexService index = new CodeIndexService();
        index.index(root);
        QuestionAnswerer answerer = mock(QuestionAnswerer.class);
        when(answerer.answer(any(), anyString(), anyList())).thenReturn(
            new QuestionAnswerer.Answer(QuestionAnswerer.Status.ANSWERED, "first"),
            new QuestionAnswerer.Answer(QuestionAnswerer.Status.REJECTED, "rejected"),
            new QuestionAnswerer.Answer(QuestionAnswerer.Status.ANSWERED, "third"),
            new QuestionAnswerer.Answer(QuestionAnswerer.Status.ANSWERED, "fourth"),
            new QuestionAnswerer.Answer(QuestionAnswerer.Status.ANSWERED, "fifth"),
            new QuestionAnswerer.Answer(QuestionAnswerer.Status.ANSWERED, "sixth"));
        StringWriter out = new StringWriter();
        String input = "first question \\\ncontinued\nbad\nthird\nfourth\nfifth\nsixth\n";
        assertEquals(0, repl(root, input, index, readyModel(), answerer, out, new StringWriter()).run());
        ArgumentCaptor<String> questions = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<QuestionAnswerer.Turn>> histories = ArgumentCaptor.forClass(List.class);
        verify(answerer, times(6)).answer(eq(root), questions.capture(), histories.capture());
        assertEquals("first question\ncontinued", questions.getAllValues().get(0));
        assertEquals(1, histories.getAllValues().get(2).size());
        assertEquals(3, histories.getAllValues().get(5).size());
        assertTrue(histories.getAllValues().get(5).stream().noneMatch(turn -> turn.question().equals("bad")));
        assertTrue(out.toString().contains("Goodbye"));
    }

    @Test
    void eofAndMissingDirectoryAreHandledAndNoArgumentsEnterRepl() {
        Path missing = tempDir.resolve("missing");
        CodeIndexService index = new CodeIndexService();
        QuestionAnswerer answerer = mock(QuestionAnswerer.class);
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        StringReader input = new StringReader("");
        ExplainItCli root = new ExplainItCli(input, (reader, stdout, stderr) ->
            repl(missing, reader, index, readyModel(), answerer, stdout, stderr));
        CommandLine cli = new CommandLine(root);
        cli.setOut(new PrintWriter(out));
        cli.setErr(new PrintWriter(err));
        assertEquals(0, cli.execute());
        assertTrue(out.toString().contains("Project"));
        assertTrue(out.toString().contains("Goodbye"));
        verifyNoInteractions(answerer);
    }

    @Test
    void interruptionDuringInferenceExitsCleanly() throws Exception {
        Path root = project();
        CodeIndexService index = new CodeIndexService();
        index.index(root);
        QuestionAnswerer answerer = mock(QuestionAnswerer.class);
        when(answerer.answer(any(), anyString(), anyList())).thenThrow(new InterruptedException());
        StringWriter out = new StringWriter();
        try {
            assertEquals(0, repl(root, "question\n", index, readyModel(), answerer, out, new StringWriter()).run());
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(out.toString().contains("Interrupted"));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void indexRefreshClearsHistoryAndMissingModelHasDownloadGuidance() throws Exception {
        Path root = project();
        CodeIndexService index = new CodeIndexService();
        index.index(root);
        LocalInference inference = mock(LocalInference.class);
        when(inference.listModels()).thenReturn(List.of());
        QuestionAnswerer answerer = mock(QuestionAnswerer.class);
        when(answerer.answer(any(), anyString(), anyList())).thenReturn(
            new QuestionAnswerer.Answer(QuestionAnswerer.Status.ANSWERED, "first"),
            new QuestionAnswerer.Answer(QuestionAnswerer.Status.ANSWERED, "second"));
        StringWriter out = new StringWriter();
        assertEquals(0, repl(root, "first\n/index\nsecond\n/exit\n", index, inference, answerer,
            out, new StringWriter()).run());
        assertTrue(out.toString().contains("ollama pull small"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<QuestionAnswerer.Turn>> histories = ArgumentCaptor.forClass(List.class);
        verify(answerer, times(2)).answer(eq(root), anyString(), histories.capture());
        assertTrue(histories.getAllValues().get(1).isEmpty());
    }

    @Test
    void rejectsLongInputAndDiscardsUnfinishedMultilineAtEof() throws Exception {
        Path root = project();
        CodeIndexService index = new CodeIndexService();
        index.index(root);
        QuestionAnswerer answerer = mock(QuestionAnswerer.class);
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        String input = "x".repeat(2001) + "\nunfinished \\\n";
        assertEquals(0, repl(root, input, index, readyModel(), answerer, out, err).run());
        assertTrue(err.toString().contains("at most 2000"));
        assertTrue(out.toString().contains("unfinished question discarded"));
        verifyNoInteractions(answerer);
    }

    @Test
    void reportsContextOverflowWithoutEndingTheRepl() throws Exception {
        Path root = project();
        CodeIndexService index = new CodeIndexService();
        index.index(root);
        QuestionAnswerer answerer = mock(QuestionAnswerer.class);
        when(answerer.answer(any(), anyString(), anyList())).thenThrow(
            new InferenceException(InferenceException.Reason.CONTEXT_LIMIT,
                "Ask a shorter question or clear conversation history."));
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        assertEquals(0, repl(root, "question\n/quit\n", index, readyModel(), answerer, out, err).run());
        assertTrue(err.toString().contains("shorter question"));
        assertTrue(out.toString().contains("Goodbye"));
    }

    @Test
    void retainsInsufficientEvidenceQuestionForFollowUp() throws Exception {
        Path root = project();
        CodeIndexService index = new CodeIndexService();
        index.index(root);
        QuestionAnswerer answerer = mock(QuestionAnswerer.class);
        when(answerer.answer(any(), anyString(), anyList())).thenReturn(
            new QuestionAnswerer.Answer(QuestionAnswerer.Status.INSUFFICIENT_EVIDENCE, "Not enough evidence"),
            new QuestionAnswerer.Answer(QuestionAnswerer.Status.ANSWERED, "second"));
        assertEquals(0, repl(root, "first\nwhat about it?\n/exit\n", index, readyModel(), answerer,
            new StringWriter(), new StringWriter()).run());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<QuestionAnswerer.Turn>> histories = ArgumentCaptor.forClass(List.class);
        verify(answerer, times(2)).answer(eq(root), anyString(), histories.capture());
        assertEquals("first", histories.getAllValues().get(1).get(0).question());
    }

    private Path project() throws Exception {
        Path root = tempDir.resolve("project");
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/Login.java"), "class Login {}\n");
        return root;
    }

    private LocalInference readyModel() {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        try {
            when(inference.listModels()).thenReturn(List.of(new LocalInference.Model("small:latest", true)));
        } catch (InferenceException | InterruptedException e) {
            throw new AssertionError(e);
        }
        return inference;
    }

    private InteractiveRepl repl(Path root, String input, CodeIndexService index, LocalInference inference,
                                 QuestionAnswerer answerer, StringWriter out, StringWriter err) {
        return repl(root, new StringReader(input), index, inference, answerer, new PrintWriter(out), new PrintWriter(err));
    }

    private InteractiveRepl repl(Path root, java.io.Reader input, CodeIndexService index, LocalInference inference,
                                 QuestionAnswerer answerer, PrintWriter out, PrintWriter err) {
        return new InteractiveRepl(input, out, err, root, index, new ProjectDiscoveryService(),
            answerer, new DoctorCommand(inference, () -> true, () -> "small"), false,
            () -> (directory, projectId, progress) -> new SemanticIndexer.Progress(0, 0, 0));
    }
}
