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
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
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
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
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
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        QuestionAnswerer.Answer answer = service(inference, List.of()).answer(Path.of("."), "unrelated");
        assertEquals(QuestionAnswerer.Status.INSUFFICIENT_EVIDENCE, answer.status());
        assertTrue(answer.text().contains("Insufficient evidence"));
        verifyNoInteractions(inference);
    }

    @Test
    void symbolsMustAppearInTheSnippetActuallyCited() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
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
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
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
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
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
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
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
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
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
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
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
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        QuestionAnswerer service = service(inference, List.of(snippet));
        when(inference.completeJson(eq("small"), anyList()))
            .thenThrow(new InferenceException(InferenceException.Reason.UNAVAILABLE, "unavailable"))
            .thenReturn("not JSON");
        assertThrows(InferenceException.class, () -> service.answer(Path.of("."), "login"));
        QuestionAnswerer.Answer rejected = service.answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.REJECTED, rejected.status());
        assertTrue(rejected.text().contains("Could not produce a verified answer. Evidence found:"));
    }

    @Test
    void boundsContextAndNeverAcceptsCitationsFromOmittedEvidence() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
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
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        EvidenceRetriever.Snippet large = new EvidenceRetriever.Snippet(
            "src/Large.java", 1, 1, "1: " + "x".repeat(7000));
        InferenceException error = assertThrows(InferenceException.class,
            () -> service(inference, List.of(large)).answer(Path.of("."), "login"));
        assertEquals(InferenceException.Reason.CONTEXT_LIMIT, error.reason());
        assertTrue(error.getMessage().contains("shorter"));
        verifyNoInteractions(inference);
    }

    @Test
    void retriesRepeatedAnswerOnceWithInstructionAndTemperature() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        String repeated = "{\"insufficient_evidence\":false,\"statements\":["
            + "{\"kind\":\"inference\",\"text\":\"It may handle login.\",\"citations\":[\"src/Login.java:2-4\"]},"
            + "{\"kind\":\"inference\",\"text\":\"It may handle login.\",\"citations\":[\"src/Login.java:2-4\"]}]}";
        String valid = "{\"insufficient_evidence\":false,\"statements\":["
            + "{\"kind\":\"confirmed\",\"text\":\"class Login {\",\"citations\":[\"src/Login.java:2-4\"]}]}";
        when(inference.completeJson(eq("small"), anyList())).thenReturn(repeated);
        doReturn(valid).when(inference).completeJson(eq("small"), anyList(), eq(0.3));
        QuestionAnswerer.Answer result = service(inference, List.of(snippet)).answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.ANSWERED, result.status());
        assertTrue(result.text().contains("class Login"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LocalInference.Message>> retry = ArgumentCaptor.forClass(List.class);
        verify(inference).completeJson(eq("small"), retry.capture(), eq(0.3));
        assertTrue(retry.getValue().get(0).content().contains("do not repeat the question"));
        doReturn(repeated).when(inference).completeJson(eq("small"), anyList(), eq(0.3));
        assertEquals(QuestionAnswerer.Status.REJECTED,
            service(inference, List.of(snippet)).answer(Path.of("."), "login").status());
    }

    @Test
    void retriesEmptyAnswerAndReportsFailedRetry() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":true,\"statements\":[]}");
        doThrow(new InferenceException(InferenceException.Reason.UNAVAILABLE, "offline"))
            .when(inference).completeJson(eq("small"), anyList(), eq(0.3));
        var result = service(inference, List.of(snippet)).answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.REJECTED, result.status());
        assertTrue(result.text().contains("offline"));
    }

    @Test
    void repairsValidationFailureWithExactReasonAndPreviousOutput() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        String invalid = "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"inference\","
            + "\"text\":\"The src/Login.java file exists.\",\"citations\":[\"src/Login.java:2-4\"]}]}";
        String valid = "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"inference\","
            + "\"text\":\"Login handles login.\",\"citations\":[\"src/Login.java:2-4\"]}]}";
        when(inference.completeJson(eq("small"), anyList())).thenReturn(invalid);
        doReturn(valid).when(inference).completeJson(eq("small"), anyList(), eq(0.3));
        var result = service(inference, List.of(snippet)).answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.ANSWERED, result.status());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LocalInference.Message>> retry = ArgumentCaptor.forClass(List.class);
        verify(inference).completeJson(eq("small"), retry.capture(), eq(0.3));
        assertTrue(retry.getValue().get(2).content().contains("Statement 1: text contains a path or line reference."));
        assertTrue(retry.getValue().get(2).content().contains("src/Login.java"));
    }

    @Test
    void repairDropsEvidenceToFitAndDoesNotAcceptOmittedCitations() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        List<EvidenceRetriever.Snippet> snippets = new java.util.ArrayList<>();
        snippets.add(snippet);
        for (int i = 0; i < 5; i++) {
            snippets.add(new EvidenceRetriever.Snippet("src/File" + i + ".java", 1, 1, "1: " + "x".repeat(600)));
        }
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"inference\",\"text\":\""
                + "x".repeat(2200) + "\",\"citations\":[\"src/Login.java:2-4\"]}]}");
        doReturn("{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"inference\","
            + "\"text\":\"This is present.\",\"citations\":[\"src/File4.java:1-1\"]}]}")
            .when(inference).completeJson(eq("small"), anyList(), eq(0.3));
        var result = service(inference, snippets).answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.REJECTED, result.status());
        assertTrue(result.text().contains("omitted from the repair prompt"));
        assertTrue(result.text().contains("outside the supplied evidence"));
    }

    @Test
    void resolvesEvidenceIdsAndStillRejectsUnknownIds() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        String template = "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"inference\","
            + "\"text\":\"The login code is present.\",\"citations\":[\"%s\"]}]}";
        when(inference.completeJson(eq("small"), anyList())).thenReturn(template.formatted("E1"));
        var result = service(inference, List.of(snippet)).answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.ANSWERED, result.status());
        assertTrue(result.text().contains("[src/Login.java:2-4]"));
        when(inference.completeJson(eq("small"), anyList())).thenReturn(template.formatted("E9"));
        doReturn(template.formatted("E9")).when(inference).completeJson(eq("small"), anyList(), eq(0.3));
        assertEquals(QuestionAnswerer.Status.REJECTED,
            service(inference, List.of(snippet)).answer(Path.of("."), "login").status());
    }

    @Test
    void sendsAtMostSixTrimmedSpans() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        List<EvidenceRetriever.Snippet> snippets = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) {
            StringBuilder content = new StringBuilder();
            for (int line = 1; line <= 9; line++) content.append(line).append(": ").append("y".repeat(150)).append('\n');
            snippets.add(new EvidenceRetriever.Snippet("src/F" + i + ".java", 1, 9, content.toString()));
        }
        when(inference.completeJson(eq("small"), anyList())).thenReturn("{}");
        doReturn("{}").when(inference).completeJson(eq("small"), anyList(), eq(0.3));
        service(inference, snippets).answer(Path.of("."), "login");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LocalInference.Message>> sent = ArgumentCaptor.forClass(List.class);
        verify(inference).completeJson(eq("small"), sent.capture());
        String context = sent.getValue().get(1).content();
        assertTrue(context.contains("src/F0.java:1-4"));
        assertFalse(context.contains("src/F6.java"));
    }

    @Test
    void showsLabelledEvidenceWhenResponseBudgetIsExceededTwice() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        InferenceException budget = new InferenceException(InferenceException.Reason.CONTEXT_LIMIT,
            "The local model exceeded the response budget.");
        when(inference.completeJson(eq("small"), anyList())).thenThrow(budget);
        doThrow(budget).when(inference).completeJson(eq("small"), anyList(), eq(0.3));
        var result = service(inference, List.of(snippet)).answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.REJECTED, result.status());
        assertTrue(result.text().contains("Unverified evidence (not an answer)"));
        assertTrue(result.text().contains("src/Login.java:2-4"));
        assertTrue(result.text().contains("response budget"));
    }

    @Test
    void keepsOnlyStatementsThatPassAndSaysHowManyWereLeftOut() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        when(inference.completeJson(eq("small"), anyList())).thenReturn(
            "{\"insufficient_evidence\":false,\"statements\":["
                + "{\"kind\":\"inference\",\"text\":\"The login code is present.\",\"citations\":[\"E1\"]},"
                + "{\"kind\":\"inference\",\"text\":\"The REST layer is present.\",\"citations\":[\"E1\"]}]}");
        var result = service(inference, List.of(snippet)).answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.ANSWERED, result.status());
        assertTrue(result.text().contains("The login code is present."));
        assertFalse(result.text().contains("REST"));
        assertTrue(result.text().contains("1 statement could not be verified and was left out."));
        verify(inference, never()).completeJson(eq("small"), anyList(), eq(0.3));
    }

    @Test
    void retriesOnceThenFallsBackWhenEveryStatementFails() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        String bad = "{\"insufficient_evidence\":false,\"statements\":["
            + "{\"kind\":\"inference\",\"text\":\"The REST layer is present.\",\"citations\":[\"E1\"]},"
            + "{\"kind\":\"inference\",\"text\":\"The Kafka queue is present.\",\"citations\":[\"E1\"]}]}";
        when(inference.completeJson(eq("small"), anyList())).thenReturn(bad);
        doReturn(bad).when(inference).completeJson(eq("small"), anyList(), eq(0.3));
        var result = service(inference, List.of(snippet)).answer(Path.of("."), "login");
        assertEquals(QuestionAnswerer.Status.REJECTED, result.status());
        assertTrue(result.text().contains("Unverified evidence"));
        verify(inference, times(1)).completeJson(eq("small"), anyList(), eq(0.3));
    }

    @Test
    void promptHasNoCopyableExampleSentence() throws Exception {
        LocalInference inference = mock(LocalInference.class, CALLS_REAL_METHODS);
        when(inference.completeJson(eq("small"), anyList())).thenReturn("{}");
        doReturn("{}").when(inference).completeJson(eq("small"), anyList(), eq(0.3));
        service(inference, List.of(snippet)).answer(Path.of("."), "login");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LocalInference.Message>> sent = ArgumentCaptor.forClass(List.class);
        verify(inference).completeJson(eq("small"), sent.capture());
        String system = sent.getValue().get(0).content();
        assertTrue(system.contains("\"text\":string"));
        assertFalse(system.matches("(?s).*\"text\":\"[^\"]+\".*"));
        assertFalse(system.contains("OrderService"));
    }

    private QuestionAnswerer service(LocalInference inference, List<EvidenceRetriever.Snippet> snippets) {
        EvidenceRetriever retriever = (path, question) -> new EvidenceRetriever.Result(snippets, List.of());
        return new GroundedAnswerService(retriever, inference, () -> "small");
    }
}
