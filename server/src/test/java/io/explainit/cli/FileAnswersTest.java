package io.explainit.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.explainit.inference.InferenceException;
import io.explainit.qa.QuestionAnswerer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileAnswersTest {
    @TempDir Path temp;

    private final List<String> asked = new ArrayList<>();
    private final FileAnswers answers = new FileAnswers((project, question) -> {
        asked.add(question);
        return new QuestionAnswerer.Answer(QuestionAnswerer.Status.ANSWERED, "model statement");
    });

    private void write(String relative, String content) throws IOException {
        Path file = temp.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private String ask(String question) throws Exception {
        return answers.answer(temp, question).text();
    }

    /** Every cited line must exist in the file it names. */
    private void assertCitationsAreReal(String text) throws IOException {
        var matcher = Pattern.compile("\\[\\d+\\] ([\\w./-]+\\.\\w+):(?:\\d+,)*(\\d+)").matcher(text);
        int found = 0;
        while (matcher.find()) {
            found++;
            Path file = temp.resolve(matcher.group(1));
            assertTrue(Files.isRegularFile(file), "missing " + matcher.group() + "\n" + text);
            assertTrue(Integer.parseInt(matcher.group(2)) <= Files.readAllLines(file).size(), matcher.group());
        }
        assertTrue(found > 0, text);
    }

    private void fullStack() throws IOException {
        write("README.md", "# Shop\n\nShop sells things from a small web store.\n\n## More\n");
        write("web/package.json", "{\n  \"dependencies\": {\n    \"react\": \"18\",\n    \"vite\": \"5\"\n  }\n}\n");
        write("web/src/main.jsx", "import React from 'react';\n");
        write("api/pom.xml", "<project>\n <dependencies>\n  <dependency>\n   <artifactId>spring-boot-starter-web"
            + "</artifactId>\n  </dependency>\n </dependencies>\n</project>\n");
        write("api/src/main/java/a/App.java", "package a;\nclass App {\n static void main(String[] a) {}\n}\n");
    }

    @Test
    void languagesAndFrameworksComeFromFilesWithRealCitations() throws Exception {
        fullStack();
        String text = ask("what languages are used");
        assertTrue(text.contains(FileAnswers.LABEL), text);
        assertTrue(text.matches("(?s).*\\n  Java +1 file\\(s\\) +\\[\\d\\].*"), text);
        assertTrue(text.matches("(?s).*\\n  JavaScript +1 file\\(s\\) +\\[\\d\\].*"), text);
        assertCitationsAreReal(text);
        String stack = ask("What is this built with?");
        assertTrue(stack.matches("(?s).*React +\\[\\d\\].*web/package.json:[\\d,]*3.*"), stack);
        assertTrue(stack.matches("(?s).*Spring Boot +\\[\\d\\].*api/pom.xml:[\\d,]*4.*"), stack);
        assertCitationsAreReal(stack);
        assertTrue(asked.isEmpty(), "no model for file facts");
    }

    @Test
    void overviewIsShownFirstAndModelStatementsAreSeparate() throws Exception {
        fullStack();
        String text = ask("what is the architecture used");
        assertTrue(text.startsWith("Shop sells things from a small web store. [1]"), text);
        assertTrue(text.indexOf(FileAnswers.MODEL_HEADING) > text.indexOf(FileAnswers.LABEL), text);
        String full = answers.details(temp, "what is the architecture used");
        assertTrue(full.contains("react [web/package.json:3-3]"), full);
        assertTrue(full.contains("entry api/src/main/java/a/App.java:3-3"), full);
        assertTrue(full.contains("web/ ["), full);
        assertTrue(text.contains("model statement"), text);
        assertCitationsAreReal(text);
    }

    @Test
    void aMissingModelCostsOneLineAndNotTheAnswer() throws Exception {
        fullStack();
        FileAnswers without = new FileAnswers((project, question) -> {
            throw new InferenceException(InferenceException.Reason.UNAVAILABLE, "Cannot connect.");
        });
        String text = without.answer(temp, "describe the architecture").text();
        assertTrue(text.contains("Shop sells things"), text);
        assertTrue(text.contains("Additional (model): unavailable."), text);
    }

    @Test
    void folderQuestionsListProjectsAndEvidence() throws Exception {
        write("shop/package.json", "{\n  \"dependencies\": {\n    \"react\": \"18\"\n  }\n}\n");
        write("shop/a.js", "1\n");
        write("blog/package.json", "{\n  \"dependencies\": {\n    \"react\": \"18\"\n  }\n}\n");
        write("tool/requirements.txt", "flask\n");
        write("tool/app.py", "x = 1\n");
        String react = ask("which of my projects use React?");
        assertTrue(react.contains("Projects using React (2 of 3):"), react);
        assertTrue(react.matches("(?s).*\\n  blog \\[\\d\\].*"), react);
        assertTrue(react.matches("(?s).*\\n  shop \\[\\d\\].*"), react);
        assertFalse(react.contains("tool"), react);
        String python = ask("which projects use Python");
        assertTrue(python.matches("(?s).*\\n  tool \\[1\\].*tool/app.py:1.*"), python);
        assertTrue(ask("which projects use Java?").contains("No evidence of Java was found in 3"));
        String best = ask("what do I know best?");
        assertTrue(best.contains("React - 2 project(s)"), best);
        assertTrue(best.contains("not a measure of skill"), best);
        assertCitationsAreReal(best);
    }

    @Test
    void specificQuestionsAreLeftForTheModel() throws Exception {
        fullStack();
        for (String question : List.of("what database does the login code use in the session filter",
            "how does authentication work", "why is the architecture of the parser so slow",
            "which framework handles errors in App")) {
            assertNull(answers.facts(temp, question), question);
        }
        assertEquals("model statement", ask("how does authentication work"));
    }
}
