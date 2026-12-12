package io.explainit.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Folder shapes that once gave thin or wrong answers, built from scratch with made-up names. */
class ProjectShapeTest {
    @TempDir
    Path root;

    private void write(String path, String content) throws Exception {
        ShieldProject.file(root, path, content);
    }

    private final Conversation conversation = new Conversation(new FileAnswers((project, question) -> null),
        new QuestionUnderstanding(null, null));

    private String ask(String question) throws Exception {
        return conversation.answer(root, question).text();
    }

    private void twoPartsOneUndescribed() throws Exception {
        write("shopfront/package.json", "{\n  \"name\": \"corner-shop\",\n  \"scripts\": {\n    \"dev\": \"vite\"\n  },\n"
            + "  \"dependencies\": {\n    \"react\": \"19.0.0\",\n    \"axios\": \"1.0.0\"\n  }\n}\n");
        write("shopfront/src/main.jsx", "import Home from './pages/Home.jsx';\ncreateRoot(el).render(<Home />);\n");
        write("shopfront/src/pages/Home.jsx", "export default function Home() {\n  return <div />;\n}\n");
        write("shopfront/src/components/Basket.jsx", "export default function Basket() {\n  return <ul />;\n}\n");
        write("shopfront/src/services/orders.js", "export function listOrders() {\n  return [];\n}\n");
        write("worker/requirements.txt", "flask\n");
        write("worker/serve.py", "\"\"\"Sends the orders out.\"\"\"\ndef send():\n    return 1\n");
    }

    @Test
    void aPartWithoutADescriptionIsDescribedFromItsFiles() throws Exception {
        twoPartsOneUndescribed();
        String text = ask("what is this project").replaceAll("\\s+", " ");
        assertTrue(text.contains("corner-shop"), text);
        assertTrue(text.contains("Main dependencies: react, axios"), text);
        assertTrue(text.contains("pages (screens)") && text.contains("components (UI pieces)"), text);
        assertTrue(text.contains("main.jsx (starts it)"), text);
        for (String file : List.of("Home.jsx", "Basket.jsx", "orders.js")) assertTrue(text.contains(file), text);
        assertFalse(text.contains("says what it is for"), text);
    }

    @Test
    void keyPartsSayWhatEachGroupDoes() throws Exception {
        write("pom.xml", "<project><artifactId>desk</artifactId></project>\n");
        for (String name : List.of("User", "Order", "Invoice", "Ticket", "Stock")) {
            write("src/main/java/desk/" + name + "Controller.java", "package desk;\nclass " + name
                + "Controller {\n    void show() {\n    }\n    void save() {\n        new " + name
                + "Service().keep();\n    }\n}\n");
            write("src/main/java/desk/" + name + "Service.java", "package desk;\nclass " + name
                + "Service {\n    void keep() {\n    }\n    void drop() {\n    }\n}\n");
        }
        List<List<String>> rows = CodeViews.keyParts(io.explainit.qa.ProjectMap.load(root));
        assertTrue(rows.size() <= 6, rows.toString());
        assertTrue(rows.stream().anyMatch(row -> row.get(0).equals("handles requests:")), rows.toString());
        for (List<String> row : rows) {
            assertTrue(row.get(1).replaceAll(" \\(\\+\\d+ more\\)", "").split(", ").length <= 3, row.toString());
        }
        assertTrue(rows.stream().anyMatch(row -> row.get(1).endsWith("(+2 more)")), rows.toString());
    }

    private void localFileNamedLikeAPackage() throws Exception {
        write("requirements.txt", "cachetools\n");
        write("tools/cache.py", "def load_cache():\n    return {}\n");
        write("tools/run.py", "import cache\n\ncache.load_cache()\n");
        write("web/views.py", "from cachetools import cache\n\n\n@cache\ndef page():\n    return 1\n");
    }

    @Test
    void anOutsidePackageThatSharesAFileNameIsNotAUse() throws Exception {
        localFileNamedLikeAPackage();
        String text = ask("where is cache.py used");
        assertTrue(text.contains("tools/run.py"), text);
        assertFalse(text.contains("web/views.py"), text);
        var map = io.explainit.qa.ProjectMap.load(root);
        assertEquals(List.of("tools/run.py"),
            map.usedBy("tools/cache.py").stream().map(io.explainit.qa.ProjectMap.Link::target).toList());
    }

    @Test
    void technologiesAreNeverEvidencedByTestFixtures() throws Exception {
        write("package.json", "{\n  \"name\": \"site\",\n  \"dependencies\": {\n    \"express\": \"5.0.0\"\n  }\n}\n");
        write("server.js", "const express = require('express');\n");
        write("fixtures/page.html", "<html></html>\n");
        write("examples/demo.py", "import flask\n");
        String text = ask("what tech is used");
        String sources = text.substring(text.indexOf(AnswerLayout.SOURCES));
        assertFalse(sources.contains("fixtures/") || sources.contains("examples/"), text);
        assertTrue(text.contains("found only in test files"), text);
    }

    @Test
    void moreAboutAFunctionShowsItsDeclarationOnly() throws Exception {
        StringBuilder body = new StringBuilder("def total_price(items):\n    check(items)\n");
        for (int i = 0; i < 40; i++) body.append("    step_").append(i).append(" = ").append(i).append('\n');
        write("prices.py", body + "    return 0\n\n\ndef check(items):\n    return items\n\n\ndef unrelated():\n"
            + "    return 'elsewhere'\n");
        write("till.py", "from prices import total_price\n\ntotal_price([])\n");
        ask("explain total_price");
        String more = ask("tell me more");
        assertTrue(more.contains("step_18") && !more.contains("step_19 ") && !more.contains("elsewhere"), more);
        assertTrue(more.contains("Who calls it") && more.contains("till.py"), more);
        assertTrue(more.contains("What it calls") && more.contains("check"), more);
        assertTrue(more.contains("/open 1 shows more."), more);
        assertTrue(conversation.openMore(root, 1).contains("step_38"));
    }

    private void savedPage() throws Exception {
        write("recipe.html", "<html><head><title>Lentil soup</title></head><body><h1>Soup for four</h1></body></html>\n");
        write("about.html", "<html><head><title>About us</title></head></html>\n");
        write("recipe_files/tracker.js", "function openMenu() {}\n");
        write("recipe_files/style.css", "body {}\n");
    }

    @Test
    void aSavedPageIsDescribedByItsTitles() throws Exception {
        savedPage();
        String text = ask("what is this about");
        assertTrue(text.startsWith("This looks like a web page saved from a browser: 2 pages"), text);
        assertTrue(text.contains("Lentil soup") && text.contains("\"Soup for four\""), text);
        String body = text.substring(0, text.indexOf(AnswerLayout.SOURCES));
        assertFalse(body.contains(".html") || text.contains("recipe_files") || body.contains("Key parts"), text);
        assertTrue(ask("how do I run it").contains("in a browser"));
        assertTrue(PlainFiles.list(root).stream().noneMatch(path -> path.contains("_files/")));
    }

    @Test
    void aFolderWithAProgramIsNotAStaticSite() throws Exception {
        write("index.html", "<title>Shop</title>\n");
        write("serve.js", "const http = require('http');\n");
        assertNull(StaticSite.of(root));
    }

    @Test
    void theSummaryOutcomeIsAlwaysNamed() throws Exception {
        LocalInference model = mock(LocalInference.class);
        Duration limit = Duration.ofSeconds(7);
        String facts = "The OrderService places orders.";
        when(model.complete(any(), any())).thenReturn("The OrderService stores them in MongoDB.");
        assertEquals("skipped: rejected (mentions technology not in the facts: MongoDB)",
            ModelRewrite.of(facts, model, "m", limit).status());
        assertEquals("skipped: too large", ModelRewrite.of("word ".repeat(5000), model, "m", limit).status());
        when(model.complete(any(), any())).thenThrow(
            new InferenceException(InferenceException.Reason.UNAVAILABLE, "off"));
        assertEquals("skipped: model unavailable", ModelRewrite.of(facts, model, "m", limit).status());
    }

    @Test
    void aRouteDeclaredByBothPartsIsNotACall() throws Exception {
        write("one/serve.py", "@app.get(\"/health\")\ndef health():\n    return 1\n");
        write("two/serve.py", "@app.get(\"/health\")\ndef health():\n    return 1\n");
        var map = io.explainit.qa.ProjectMap.load(root);
        assertEquals(List.of(), ProjectParts.calls(root, map, List.of("one", "two")));
    }

    @Test
    void aBracketedRouteFolderIsStillCited() throws Exception {
        write("package.json", "{\n  \"name\": \"site\"\n}\n");
        write("src/app/item/[id]/page.tsx", "export default function ItemPage() {\n  return null;\n}\n");
        String text = ask("explain page.tsx");
        assertTrue(text.contains("] src/app/item/[id]/page.tsx:1"), text);
        assertFalse(text.contains("[src/app"), text);
    }

    @Test
    void aTestScriptIsNoWayToRunTheProject() throws Exception {
        write("requirements.txt", "fastapi\nuvicorn\n");
        write("test_flow.py", "if __name__ == \"__main__\":\n    pass\n");
        write("app/main.py", "from fastapi import FastAPI\napp = FastAPI()\n");
        String text = ask("how do i run it");
        assertFalse(text.contains("test_flow"), text);
        assertTrue(text.contains("uvicorn app.main:app"), text);
    }

    @Test
    void romanisedHindiIsUnderstoodWithoutAModel() throws Exception {
        twoPartsOneUndescribed();
        for (var one : List.of(java.util.Map.entry("ye project kya karta hai", "PROJECT_OVERVIEW"),
            java.util.Map.entry("kaise chalau", "HOW_TO_RUN"),
            java.util.Map.entry("kahan se shuru karu", "ENTRY_POINTS"))) {
            String found = conversation.explainIntent(root, one.getKey());
            assertTrue(found.startsWith("intent=" + one.getValue()), one.getKey() + ": " + found);
        }
        assertEquals("how do i help me", QuestionUnderstanding.gloss("how do i help me"));
    }
}
