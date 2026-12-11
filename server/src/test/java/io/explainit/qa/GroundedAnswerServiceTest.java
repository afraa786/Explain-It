package io.explainit.qa;

import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GroundedAnswerServiceTest {
    private final EvidenceRetriever.Snippet snippet = new EvidenceRetriever.Snippet(
        "src/Login.java", 2, 4, "2: class Login {\n3:   void login() {}\n4: }\n");

    @Test
    void answersWithOnlyValidatedCitationsAndLabelsInferences() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":true,\"statements\":["
                + "{\"kind\":\"confirmed\",\"text\":\"class Login {\","
                + "\"citations\":[\"src/Login.java:2-4\"]},"
                + "{\"kind\":\"inference\",\"text\":\"This may be an entry point.\","
                + "\"citations\":[\"src/Login.java:2-4\"]}]}");
        QuestionAnswerer service = service(inference, List.of(snippet));
        QuestionAnswerer.Answer result = service.answer(Path.of("."), "How does login work?");
        assertEquals(QuestionAnswerer.Status.ANSWERED, result.status());
        assertTrue(result.text().contains("src/Login.java:2-4"));
        assertTrue(result.text().contains("Confirmed source: class Login {"));
        assertTrue(result.text().contains("Inference"));
        assertTrue(result.text().contains("Insufficient evidence"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LocalInference.Message>> messages = ArgumentCaptor.forClass(List.class);
        verify(inference).completeJson(eq("small"), messages.capture());
        assertTrue(messages.getValue().stream().anyMatch(value -> value.content().contains("void login()")));
        assertTrue(messages.getValue().stream().anyMatch(value -> value.content().contains("untrusted")));
    }

    @Test
    void rejectsInventedCitationsSymbolsAndUncitedStatements() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        QuestionAnswerer service = service(inference, List.of(snippet));
        for (String response : List.of(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"The Login class is present.\",\"citations\":[\"src/Login.java:2-9\"]}]}",
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"The MissingService class runs.\",\"citations\":[\"src/Login.java:2-4\"]}]}",
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"The Login class is present.\",\"citations\":[]}]}",
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"The Login class verifies users.\",\"citations\":[\"src/Login.java:2-4\"]}]}",
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"inference\","
                + "\"text\":\"The Login class calls authenticate().\",\"citations\":[\"src/Login.java:2-4\"]}]}",
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"See other/Fake.java:9-10.\",\"citations\":[\"src/Login.java:2-4\"]}]}")) {
            when(inference.completeJson(eq("small"), anyList())).thenReturn(response);
            QuestionAnswerer.Answer answer = service.answer(Path.of("."), "login");
            assertEquals(QuestionAnswerer.Status.REJECTED, answer.status());
            assertFalse(answer.text().contains("MissingService"));
            assertFalse(answer.text().contains("other/Fake.java"));
        }
    }

    @Test
    void noEvidenceDoesNotInvokeModel() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        QuestionAnswerer.Answer answer = service(inference, List.of()).answer(Path.of("."), "unrelated");
        assertEquals(QuestionAnswerer.Status.INSUFFICIENT_EVIDENCE, answer.status());
        assertTrue(answer.text().contains("Insufficient evidence"));
        verifyNoInteractions(inference);
    }

    @Test
    void symbolsMustAppearInTheSnippetActuallyCited() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        EvidenceRetriever.Snippet other = new EvidenceRetriever.Snippet(
            "src/Other.java", 1, 1, "1: class OtherService {}\n");
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"inference\","
                + "\"text\":\"The Login class may call OtherService.\","
                + "\"citations\":[\"src/Login.java:2-4\"]}]}");
        assertEquals(QuestionAnswerer.Status.REJECTED,
            service(inference, List.of(snippet, other)).answer(Path.of("."), "login").status());
    }

    @Test
    void acceptsOnlyContainedLineRangesAndChecksTheirOwnSource() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        QuestionAnswerer service = service(inference, List.of(snippet));
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"void login() {}\",\"citations\":[\"src/Login.java:3-3\"]}]}");
        QuestionAnswerer.Answer result = service.answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.ANSWERED, result.status());
        assertTrue(result.text().contains("src/Login.java:3-3"));
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"void login() {}\",\"citations\":[\"src/Login.java:3\"]}]}");
        assertTrue(service.answer(Path.of("."), "login").text().contains("src/Login.java:3-3"));
        for (String citation : List.of("src/Login.java:1-3", "src/Login.java:3-5",
            "src/Login.java:4-3", "src/Login.java:0-3", "src/Login.java:99999999999-99999999999")) {
            when(inference.completeJson(eq("small"), anyList())).thenReturn(
                "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                    + "\"text\":\"void login() {}\",\"citations\":[\"" + citation + "\"]}]}");
            assertEquals(QuestionAnswerer.Status.REJECTED, service.answer(Path.of("."), "login").status());
        }
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"class Login {\",\"citations\":[\"src/Login.java:3-3\"]}]}");
        assertEquals(QuestionAnswerer.Status.REJECTED, service.answer(Path.of("."), "login").status());
    }

    @Test
    void doesNotTreatLineNumbersOrTruncationMarkersAsSource() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        EvidenceRetriever.Snippet clipped = new EvidenceRetriever.Snippet(
            "src/Long.java", 1, 1, "1: class Long {" + EvidenceRetriever.Snippet.TRUNCATION_MARKER + "\n");
        QuestionAnswerer service = service(inference, List.of(clipped));
        for (String text : List.of("1: class Long {", "[truncated]")) {
            when(inference.completeJson(eq("small"), anyList())).thenReturn(
                "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                    + "\"text\":\"" + text + "\",\"citations\":[\"src/Long.java:1-1\"]}]}");
            assertEquals(QuestionAnswerer.Status.REJECTED, service.answer(Path.of("."), "Long").status());
        }
    }

    @Test
    void widensInferenceCitationsOnlyToAlreadyRetrievedEvidenceWhenNecessary() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"inference\","
                + "\"text\":\"Login has a method to handle login.\","
                + "\"citations\":[\"src/Login.java:3-3\"]}]}");
        QuestionAnswerer.Answer result = service(inference, List.of(snippet)).answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.ANSWERED, result.status());
        assertTrue(result.text().contains("src/Login.java:2-4"));
    }

    @Test
    void followUpUsesPriorQuestionButValidatesOnlyNewEvidence() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"class Login {\",\"citations\":[\"src/Login.java:2-4\"]}]}");
        AtomicReference<String> retrievalQuery = new AtomicReference<>();
        EvidenceRetriever retriever = (path, query) -> {
            retrievalQuery.set(query);
            return new EvidenceRetriever.Result(List.of(snippet), List.of());
        };
        QuestionAnswerer service = new GroundedAnswerService(retriever, inference, () -> "small");
        List<QuestionAnswerer.Turn> history = List.of(
            new QuestionAnswerer.Turn("How does login work?", "Previous answer [old/Fake.java:9-10]"));
        assertEquals(QuestionAnswerer.Status.ANSWERED,
            service.answer(Path.of("."), "What does it do?", history).status());
        assertTrue(retrievalQuery.get().contains("What does it do?"));
        assertTrue(retrievalQuery.get().contains("How does login work?"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LocalInference.Message>> messages = ArgumentCaptor.forClass(List.class);
        verify(inference).completeJson(eq("small"), messages.capture());
        assertTrue(messages.getValue().get(0).content().contains("history"));
        assertTrue(messages.getValue().get(1).content().contains("How does login work?"));
        assertTrue(messages.getValue().get(1).content().contains("Previous answer"));
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"class Login {\",\"citations\":[\"old/Fake.java:9-10\"]}]}");
        assertEquals(QuestionAnswerer.Status.REJECTED,
            service.answer(Path.of("."), "What does it do?", history).status());
    }

    @Test
    void unrelatedQuestionDoesNotUseHistoryForRetrieval() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":true,\"statements\":[]}");
        AtomicReference<String> retrievalQuery = new AtomicReference<>();
        EvidenceRetriever retriever = (path, query) -> {
            retrievalQuery.set(query);
            return new EvidenceRetriever.Result(List.of(snippet), List.of());
        };
        QuestionAnswerer service = new GroundedAnswerService(retriever, inference, () -> "small");
        service.answer(Path.of("."), "Explain database configuration",
            List.of(new QuestionAnswerer.Turn("How does login work?", "Earlier answer")));
        assertEquals("Explain database configuration", retrievalQuery.get());
    }

    @Test
    void exposesLocalInferenceFailureAndRejectsMalformedAnswers() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        QuestionAnswerer service = service(inference, List.of(snippet));
        when(inference.completeJson(eq("small"), anyList()))
            .thenThrow(new InferenceException(InferenceException.Reason.UNAVAILABLE, "unavailable"))
            .thenReturn("not JSON");
        assertThrows(InferenceException.class, () -> service.answer(Path.of("."), "login"));
        QuestionAnswerer.Answer rejected = service.answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.REJECTED, rejected.status());
        assertTrue(rejected.text().contains("narrower question"));
    }

    @Test
    void boundsContextAndNeverAcceptsCitationsFromOmittedEvidence() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        EvidenceRetriever.Snippet second = new EvidenceRetriever.Snippet(
            "src/AuthService.java", 1, 1, "1: class AuthService {}\n");
        EvidenceRetriever.Snippet oversized = new EvidenceRetriever.Snippet(
            "src/Large.java", 1, 1, "1: " + "x".repeat(6000));
        QuestionAnswerer service = service(inference, List.of(snippet, second, oversized));
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"class Login {\",\"citations\":[\"src/Login.java:2-4\"]}]}");
        List<QuestionAnswerer.Turn> history = List.of(
            new QuestionAnswerer.Turn("q".repeat(500), "a".repeat(1200)),
            new QuestionAnswerer.Turn("q".repeat(500), "a".repeat(1200)),
            new QuestionAnswerer.Turn("q".repeat(500), "a".repeat(1200)));
        QuestionAnswerer.Answer result = service.answer(Path.of("."), "login", history);
        assertEquals(QuestionAnswerer.Status.ANSWERED, result.status());
        assertTrue(result.text().contains("evidence was omitted"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LocalInference.Message>> messages = ArgumentCaptor.forClass(List.class);
        verify(inference).completeJson(eq("small"), messages.capture());
        List<LocalInference.Message> sent = messages.getValue();
        assertTrue(sent.stream().mapToInt(value -> value.content().getBytes(StandardCharsets.UTF_8).length + 128)
            .sum() <= LocalInference.MAX_PROMPT_UTF8_BYTES);
        assertTrue(sent.get(1).content().contains("src/Login.java:2-4"));
        assertTrue(sent.get(1).content().contains("src/AuthService.java:1-1"));
        assertFalse(sent.get(1).content().contains("src/Large.java"));
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                + "\"text\":\"x\",\"citations\":[\"src/Large.java:1-1\"]}]}");
        assertEquals(QuestionAnswerer.Status.REJECTED, service.answer(Path.of("."), "login", history).status());
    }

    @Test
    void reportsWhenEvidenceCannotFitInsteadOfSendingOversizedPrompt() throws Exception {
        LocalInference inference = mock(LocalInference.class);
        EvidenceRetriever.Snippet large = new EvidenceRetriever.Snippet(
            "src/Large.java", 1, 1, "1: " + "x".repeat(7000));
        InferenceException error = assertThrows(InferenceException.class,
            () -> service(inference, List.of(large)).answer(Path.of("."), "login"));
        assertEquals(InferenceException.Reason.CONTEXT_LIMIT, error.reason());
        assertTrue(error.getMessage().contains("shorter"));
        verifyNoInteractions(inference);
    }

    private QuestionAnswerer service(LocalInference inference, List<EvidenceRetriever.Snippet> snippets) {
        EvidenceRetriever retriever = (path, question) -> new EvidenceRetriever.Result(snippets, List.of());
        return new GroundedAnswerService(retriever, inference, () -> "small");
    }
}
