package io.explainit.cli;

import io.explainit.inference.LocalInference;
import io.explainit.inference.LocalInferenceConfiguration;
import io.explainit.qa.MapAnswers;
import io.explainit.qa.ProjectMap;
import io.explainit.qa.QuestionAnswerer;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProjectMapAnswersTest {
    @TempDir
    Path root;

    private void write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @BeforeEach
    void project() throws IOException {
        write("README.md", "# Shop\n\nSells apples.\n");
        write("pom.xml", "<project/>\n");
        String body = "        int total = 0;\n".repeat(20);
        write("src/main/java/shop/OrderService.java", "package shop;\n\npublic class OrderService {\n"
            + "    public int placeOrder(Price price) {\n" + body + "        return price.total();\n    }\n"
            + "    boolean validateOrder() {\n        log(\"x\");\n        return true;\n    }\n}\n");
        write("src/main/java/shop/Price.java", "package shop;\n\npublic class Price {\n    public int total() {\n"
            + "        return 1;\n    }\n    public int tax() {\n        return 0;\n    }\n}\n");
        write("src/main/java/shop/ShopApplication.java", "package shop;\n\npublic class ShopApplication {\n"
            + "    public static void main(String[] args) {\n        new OrderService();\n    }\n}\n");
        write("src/test/java/shop/OrderServiceTest.java", "class OrderServiceTest {\n    void placesOrder() { }\n}\n");
        write("scripts/version.js", "export function placeOrder() {\n  return 1;\n}\n");
    }

    private FileAnswers answers() {
        return new FileAnswers((project, question) -> {
            throw new AssertionError("chat must not reach the model path: " + question);
        });
    }

    private String reply(String question) throws Exception {
        String text = answers().reply(root, question);
        assertFalse(text.toLowerCase().contains("insufficient evidence"), text);
        assertFalse(text.toLowerCase().contains("re-index"), text);
        assertFalse(text.contains("OrderServiceTest"), text);
        return text;
    }

    @Test
    void mapCountsDeclarationsNotCallsAndIsCached() throws Exception {
        ProjectMap map = ProjectMap.load(root);
        ProjectMap.Source service = map.source("src/main/java/shop/OrderService.java");
        assertEquals(List.of("placeOrder", "validateOrder"),
            service.methods().stream().map(ProjectMap.Method::name).toList());
        assertEquals("src/main/java/shop/Price.java", service.uses().get(0).target());
        assertEquals(List.of("OrderService", "Price"), map.core().stream().map(ProjectMap.Source::type)
            .filter(name -> !name.equals("version")).sorted().toList());
        assertTrue(Files.isRegularFile(ProjectMap.cacheDirectory(root).resolve("project-map.json")));
        assertFalse(Files.exists(root.resolve(".explainit")), "nothing is written into the folder");
        assertEquals(map.sources(), ProjectMap.load(root).sources(), "cache reads back the same map");
        assertTrue(MapAnswers.core(map).contains("OrderService uses Price [src/main/java/shop/OrderService.java:4-4]"),
            MapAnswers.core(map));
    }

    @Test
    void coreQuestionsNameCoreFilesWithLines() throws Exception {
        for (String question : List.of("what is the main logic written", "what is the architecture used",
            "what does this project do")) {
            String text = reply(question);
            assertTrue(text.matches("(?s).*Key parts\n  does the work: +OrderService, .*"), text);
            assertTrue(text.contains("src/main/java/shop/OrderService.java:3"), text);
            assertTrue(text.contains("Sells apples"), text);
        }
    }

    @Test
    void howWhereAndExplainAreAnsweredFromTheMap() throws Exception {
        assertTrue(reply("where is the order validation done").contains("validateOrder"));
        assertTrue(reply("how does ordering work").contains("placeOrder"));
        String explained = reply("explain OrderService");
        assertTrue(explained.contains("Key methods\n  placeOrder"), explained);
        assertTrue(explained.matches("(?s).*ShopApplication +-> OrderService.*"), explained);
        assertTrue(reply("what does OrderService do").contains("It declares 2 functions."));
        assertTrue(reply("explain PaymentGateway").contains("No source file or class named PaymentGateway"));
    }

    @Test
    void anythingElseStillGetsACitedAnswer() throws Exception {
        assertTrue(reply("apples").contains("README.md:3"));
        String unknown = reply("why is the zebra purple");
        assertTrue(unknown.startsWith("I am not sure what you mean. Do you mean:"), unknown);
    }

    @Test
    void projectQuestionsUseTheReadmeLine() throws Exception {
        assertTrue(reply("what are my projects about").contains("Sells apples. [1]"));
    }

    @Test
    void anEmptyFolderSaysWhatIsMissingAndHowToFixIt(@TempDir Path empty) throws Exception {
        String text = answers().reply(empty, "why is it slow");
        assertTrue(text.contains("No readable source or text files"), text);
        assertTrue(text.contains("Run: explainit chat"), text);
    }

    @Test
    void chatWithoutAModelAnswersSilently() throws Exception {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        CommandLine command = new CommandLine(new ChatCommand(this::answers,
            new StringReader("how does ordering work\nretry indexing\n"), () -> "Model x not found.",
            IndexCommand::new));
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(err, true));
        assertEquals(0, command.execute(root.toString()));
        assertTrue(out.toString().contains("placeOrder"), out.toString());
        assertFalse(out.toString().contains("Model x"), out.toString());
        assertEquals("", err.toString());
    }

    @Test
    void rewordingThatAddsNamesIsDropped() throws Exception {
        String facts = "OrderService: placeOrder";
        assertEquals("The OrderService places orders.", ModelRewrite.accept("The OrderService places orders.", facts));
        assertNull(ModelRewrite.accept("The OrderService is written in Java.", facts));
        assertNull(ModelRewrite.accept("It uses the PaymentClient.", facts));
        assertNull(ModelRewrite.accept("It runs on react.", facts));
        assertNull(ModelRewrite.accept("One. Two. Three. Four. Five. Six.", facts));
        LocalInference ollama = mock(LocalInference.class);
        when(ollama.complete(any(), any())).thenReturn("The OrderService places orders.");
        assertEquals("The OrderService places orders.",
            ModelRewrite.of(facts, ollama, "small", java.time.Duration.ofSeconds(5)).summary());
        when(ollama.complete(any(), any())).thenThrow(
            new io.explainit.inference.InferenceException(
                io.explainit.inference.InferenceException.Reason.TIMEOUT, "slow"));
        ModelRewrite.Outcome late = ModelRewrite.of(facts, ollama, "small", java.time.Duration.ofSeconds(5));
        assertNull(late.summary());
        assertEquals("skipped: timed out after 5s", late.status());
    }

    @Test
    void runCommandsComeFromTheManifestsAndAreCited() throws Exception {
        write("web/package.json", "{\n  \"scripts\": {\n    \"dev\": \"vite\"\n  }\n}\n");
        write("tool/requirements.txt", "flask\n");
        write("tool/app.py", "def main():\n    pass\n\nif __name__ == \"__main__\":\n    main()\n");
        write("pom.xml", "<project>\n  <artifactId>shop</artifactId>\n  <version>1.0</version>\n  <build>\n"
            + "    <plugins>\n      <artifactId>spring-boot-maven-plugin</artifactId>\n    </plugins>\n"
            + "  </build>\n</project>\n");
        String text = reply("how do I run this");
        assertFalse(text.contains("mvn package "), text);
        assertTrue(text.matches("(?s).*In web \\(cd web\\)\n  npm install +\\[\\d\\]\n  npm run dev .*"), text);
        text = answers().details(root, "how do I run this");
        for (String row : List.of("mvn package +\\[\\d\\]", "mvn spring-boot:run +\\[\\d\\]",
            "java -jar target/shop-1.0.jar +\\(after package\\) +\\[\\d\\]", "npm install +\\[\\d\\]",
            "npm run dev +-> vite +\\[\\d\\]", "pip install -r requirements.txt +\\[\\d\\]",
            "python app.py +\\[\\d\\]", "pom.xml:1,2,6", "web/package.json:1,3", "tool/app.py:4")) {
            assertTrue(java.util.regex.Pattern.compile(row).matcher(text).find(), row + "\n" + text);
        }
    }

    @Test
    void noCommandIsInventedWithoutAManifest(@TempDir Path bare) throws Exception {
        Files.writeString(bare.resolve("helpers.py"), "def add(a, b):\n    return a + b\n");
        String text = answers().reply(bare, "how do I run this");
        assertTrue(text.contains("unknown"), text);
        assertFalse(text.contains("pip install"), text);
        String about = answers().reply(bare, "what does this project do");
        assertTrue(about.contains("unclear"), about);
    }

    @Test
    void overviewIsAHeadlineKeyPartsFlowAndNumberedSources() throws Exception {
        String text = reply("what is the main logic written");
        assertTrue(text.startsWith("Sells apples. [1]\n\n"), text);
        assertTrue(text.contains("Services: OrderService exposes placeOrder"), text);
        assertTrue(text.contains("Flow: OrderService -> Price [2]."), text);
        assertTrue(text.contains("\nKey parts\n"), text);
        assertFalse(text.contains("How it fits together"), "one link is said once: " + text);
        assertTrue(text.contains(AnswerLayout.SOURCES + "\n  [1] README.md:3\n  [2] src/main/java/shop/OrderService.java:3,4"),
            text);
        assertFalse(text.substring(0, text.indexOf(AnswerLayout.SOURCES)).contains("src/main/"), text);
        assertFalse(text.contains("(line "), text);
        assertTrue(text.lines().allMatch(line -> line.length() <= AnswerLayout.WIDTH), text);
        assertEquals(1, text.split("Sells apples", -1).length - 1, "said once: " + text);
    }

    @Test
    void entryPointsUseTheSameLayout() throws Exception {
        String text = reply("what are the entry points");
        assertTrue(text.startsWith("Where execution starts, read from the project files."), text);
        assertTrue(text.matches("(?s).*ShopApplication.java +public static void main.*\\[1\\].*"), text);
        assertTrue(text.contains(AnswerLayout.SOURCES + "\n  [1] src/main/java/shop/ShopApplication.java:4"), text);
    }

    @Test
    void noRoleIsCalledOtherAndSingleFilesJoinTheirNeighbour() throws Exception {
        write("src/main/java/shop/Loner.java", "package shop;\n\nclass Loner {\n    void a() {\n    }\n"
            + "    void b() {\n    }\n}\n");
        List<List<String>> rows = CodeViews.keyParts(ProjectMap.load(root));
        assertEquals(1, rows.size(), rows.toString());
        assertEquals("does the work:", rows.get(0).get(0));
        assertTrue(rows.get(0).get(1).contains("Price"), rows.toString());
        assertFalse(rows.get(0).get(1).contains("Loner"), rows.toString());
        assertFalse(reply("what is the main logic written").contains("Other"));
    }

    @Test
    void lifecycleScriptsAreNeverListed() throws Exception {
        write("package.json", "{\n  \"scripts\": {\n    \"postinstall\": \"x\",\n    \"prepack\": \"y\",\n"
            + "    \"start\": \"node a.js\"\n  }\n}\n");
        String text = reply("how do I run this");
        assertTrue(text.contains("npm run start"), text);
        assertFalse(text.contains("postinstall") || text.contains("prepack"), text);
    }

    @Test
    void aModelSummaryThatOnlyRestatesIsNotShown() {
        String facts = "Sells apples.\nHow it fits together\n  OrderService   -> Price   [2]";
        assertFalse(ModelRewrite.adds("OrderService uses Price. Sells apples.", facts));
        assertTrue(ModelRewrite.adds("OrderService uses Price. Orders are priced before apples are sold.", facts));
    }

    @Test
    void codeLinesKeepTheCharactersMarkdownWouldEat() throws Exception {
        write("main.py", "def run(**kwargs):\n    pass\n\nif __name__ == \"__main__\":\n    run()\n");
        String text = reply("what are the entry points");
        assertTrue(text.contains("if __name__ == \"__main__\":"), text);
        assertEquals("__init__ stays", AnswerLayout.plain("__init__ stays"));
    }

    @Test
    void entryPointsNameTheStartFilesNotOnlyScripts(@TempDir Path app) throws Exception {
        Files.createDirectories(app.resolve("src"));
        Files.writeString(app.resolve("package.json"), "{\n  \"scripts\": {\n    \"dev\": \"vite\"\n  }\n}\n");
        Files.writeString(app.resolve("src/main.jsx"),
            "import { createRoot } from 'react-dom/client';\ncreateRoot(el).render(1);\n");
        String text = answers().reply(app, "what are the entry points");
        assertTrue(text.matches("(?s).*src/main.jsx +createRoot\\(el\\).*"), text);
        assertFalse(text.contains("vite"), text);
    }

    @Test
    void aFolderOfProjectsIsNotDescribedByOneOfThem(@TempDir Path folder) throws Exception {
        for (String name : List.of("one", "two")) {
            Files.createDirectories(folder.resolve(name));
            Files.writeString(folder.resolve(name + "/package.json"),
                "{\n  \"description\": \"Only about " + name + "\"\n}\n");
        }
        String text = answers().reply(folder, "what is the main logic written");
        assertTrue(text.startsWith("This folder holds 2 projects: one [1], two [2]."), text);
        assertTrue(answers().reply(folder, "what are my projects about").contains("Only about two"));
    }

    @Test
    void layoutStripsMarkdownAndKeepsConsolePunctuation() {
        assertEquals("Scan a folder - see docs...",
            AnswerLayout.plain("**Scan** a `folder` \u2014 see [docs](https://example.test)\u2026"));
    }

    @Test
    void supportClassesDoNotOutrankServices() throws Exception {
        String body = "    public int a() {\n        return 1;\n    }\n".repeat(1)
            + "    public int b() {\n        return 2;\n    }\n";
        write("src/main/java/shop/util/TextUtils.java", "package shop.util;\n\npublic class TextUtils {\n" + body + "}\n");
        for (int i = 0; i < 5; i++) {
            write("src/main/java/shop/User" + i + ".java", "package shop;\n\nclass User" + i
                + " {\n    TextUtils text;\n}\n");
        }
        List<String> order = ProjectMap.load(root).core().stream().map(ProjectMap.Source::type).toList();
        assertTrue(order.indexOf("OrderService") < order.indexOf("TextUtils"), order.toString());
    }

    @Test
    void missingDefaultModelFallsBackToTheBestInstalledOne() {
        var small = new LocalInference.Model("gemma:2b", true);
        var bigger = new LocalInference.Model("gemma:7b", true);
        assertEquals("gemma:7b", LocalInferenceConfiguration.fallback(List.of(small, bigger)).orElseThrow());
        assertTrue(LocalInferenceConfiguration.fallback(
            List.of(small, new LocalInference.Model("llama3.1:8b", true))).isEmpty());
        assertTrue(LocalInferenceConfiguration.fallback(List.of()).isEmpty());
    }
}
