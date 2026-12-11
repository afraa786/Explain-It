package io.explainit.qa;

import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.CodeIndexStatus;
import io.explainit.inference.LocalInferenceConfiguration;
import io.explainit.inference.LocalInference;
import io.explainit.inference.InferenceException;
import io.explainit.inference.OllamaClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "explainit.realOllama", matches = "true")
class RealModelSmokeIT {
    @TempDir Path root;

    @Test
    void answersFromTwoIndexedFilesUsingConfiguredLocalModel() throws Exception {
        assertEquals("llama3.1:8b", LocalInferenceConfiguration.fromEnvironment().requireModel());
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(root.resolve("src/LoginController.java"),
            "class LoginController {\n"
                + "    private final AuthService authService = new AuthService();\n"
                + "    boolean login(String username, String password) {\n"
                + "        return authService.authenticate(username, password);\n"
                + "    }\n}\n");
        Files.writeString(root.resolve("src/AuthService.java"),
            "class AuthService {\n"
                + "    boolean authenticate(String username, String password) {\n"
                + "        return username != null && password != null;\n"
                + "    }\n}\n");
        assertEquals(CodeIndexStatus.COMPLETE, new CodeIndexService().index(root).getStatus());
        OllamaClient client = new OllamaClient();
        AtomicReference<String> raw = new AtomicReference<>();
        LocalInference inference = new LocalInference() {
            @Override
            public List<Model> listModels() throws InferenceException, InterruptedException {
                return client.listModels();
            }

            @Override
            public String complete(String model, List<Message> messages)
                throws InferenceException, InterruptedException {
                String response = client.complete(model, messages);
                raw.set(response);
                return response;
            }

            @Override
            public String completeJson(String model, List<Message> messages)
                throws InferenceException, InterruptedException {
                String response = client.completeJson(model, messages);
                raw.set(response);
                return response;
            }
        };
        QuestionAnswerer service = new GroundedAnswerService(
            new IndexEvidenceRetriever(new CodeIndexService()), inference,
            () -> LocalInferenceConfiguration.fromEnvironment().model());
        QuestionAnswerer.Answer result = service.answer(root,
            "How do LoginController and AuthService handle login?");
        System.out.println("Real local model result:\n" + result.text());
        if (result.status() == QuestionAnswerer.Status.REJECTED) {
            System.out.println("Rejected response for synthetic fixture:\n" + raw.get());
        }
        assertEquals(QuestionAnswerer.Status.ANSWERED, result.status(), result.text());
        assertTrue(result.text().contains("src/LoginController.java:"), result.text());
        assertTrue(result.text().contains("src/AuthService.java:"), result.text());
    }
}
