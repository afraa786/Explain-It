package io.explainit.qa;

import io.explainit.inference.LocalInference;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectFactsAnswererTest {
    @TempDir
    Path root;
    private final LocalInference inference = mock(LocalInference.class);
    private final ProjectFactsAnswerer answerer = new ProjectFactsAnswerer(new GroundedAnswerService(
        (project, question) -> new EvidenceRetriever.Result(List.of(), List.of()), inference, () -> "small"));

    @Test
    void answersNodeEntryPointsWithExactLinesAndNoModel() throws Exception {
        write("package.json", "{\n  \"main\": \"src/index.js\",\n  \"scripts\": {\n"
            + "    \"start\": \"node src/index.js\"\n  }\n}\n");
        write("src/index.js", "const http = require('http');\nhttp.createServer().listen(3000);\n");
        var result = answerer.answer(root, "What are the entry points of this project?");
        assertEquals(QuestionAnswerer.Status.ANSWERED, result.status());
        assertTrue(result.text().contains("from project files"), result.text());
        assertTrue(result.text().contains("package.json:2-2  \"main\": \"src/index.js\","));
        assertTrue(result.text().contains("package.json:4-4  \"start\": \"node src/index.js\""));
        assertTrue(result.text().contains("src/index.js:2-2  http.createServer().listen(3000);"));
        verifyNoInteractions(inference);
    }

    @Test
    void answersJavaMavenRunQuestion() throws Exception {
        write("pom.xml", "<project>\n  <artifactId>demo</artifactId>\n  <artifactId>spring-boot-maven-plugin</artifactId>\n</project>\n");
        write("src/main/java/demo/App.java", "package demo;\npublic class App {\n  public static void main(String[] a) {}\n}\n");
        String text = answerer.answer(root, "How do I run this?").text();
        assertTrue(text.contains("pom.xml:3-3"), text);
        assertTrue(text.contains("src/main/java/demo/App.java:3-3  public static void main(String[] a) {}"), text);
    }

    @Test
    void leavesBroaderQuestionsToTheModel() throws Exception {
        write("package.json", "{\n  \"main\": \"a.js\"\n}\n");
        var result = answerer.answer(root, "What is the architecture of this project?");
        assertEquals(QuestionAnswerer.Status.INSUFFICIENT_EVIDENCE, result.status());
        assertEquals(QuestionAnswerer.Status.INSUFFICIENT_EVIDENCE,
            answerer.answer(root, "How do I run the login check inside the session filter and why does it fail?").status());
    }

    private void write(String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
