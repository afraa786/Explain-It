package io.explainit.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.explainit.cli.QuestionUnderstanding.Intent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The same ten questions on small projects of different languages and shapes. */
class AnyProjectTest {
    @TempDir
    Path base;

    /**
     * @param main     the file asked about with "explain"
     * @param function the name asked about with "where is ... used"
     * @param absent   technologies the project does not have, which no answer may name
     */
    private record Fixture(String name, String main, String function, Map<String, String> files) { }

    private static Fixture fixture(String name, String main, String function, String... pathsAndContents) {
        Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < pathsAndContents.length; i += 2) files.put(pathsAndContents[i], pathsAndContents[i + 1]);
        return new Fixture(name, main, function, files);
    }

    private static final List<Fixture> FIXTURES = List.of(
        fixture("node-express", "server.js", "listOrders",
            "package.json", "{\n  \"description\": \"Order tracking service\",\n  \"scripts\": {\n    \"start\": "
                + "\"node server.js\"\n  },\n  \"dependencies\": {\n    \"express\": \"^4.0.0\"\n  }\n}\n",
            "server.js", "const express = require('express');\nconst { listOrders } = require('./orders');\nconst app = "
                + "express();\napp.get('/orders', (req, res) => res.json(listOrders()));\napp.listen(3000);\n",
            "orders.js", "function listOrders() {\n  return [];\n}\nmodule.exports = { listOrders };\n"),
        fixture("react-vite", "App.jsx", "formatPrice",
            "package.json", "{\n  \"scripts\": {\n    \"dev\": \"vite\"\n  },\n  \"dependencies\": {\n    \"react\": "
                + "\"^18.0.0\"\n  },\n  \"devDependencies\": {\n    \"vite\": \"^5.0.0\"\n  }\n}\n",
            "README.md", "# React + Vite\n\nThis template provides a minimal setup to get React working in Vite.\n",
            "src/main.jsx", "import { createRoot } from 'react-dom/client';\nimport App from './App.jsx';\n"
                + "createRoot(document.body).render(<App />);\n",
            "src/App.jsx", "import { formatPrice } from './price.js';\n\nexport default function App() {\n  return "
                + "<b>{formatPrice(2)}</b>;\n}\n",
            "src/price.js", "export function formatPrice(value) {\n  return '$' + value;\n}\n"),
        fixture("next-default-readme", "page.tsx", "greeting",
            "README.md", "This is a [Next.js](https://nextjs.org) project bootstrapped with [`create-next-app`](x).\n\n"
                + "## Getting Started\n\nFirst, run the development server.\n",
            "package.json", "{\n  \"scripts\": {\n    \"dev\": \"next dev\"\n  },\n  \"dependencies\": {\n    \"next\": "
                + "\"15.0.0\",\n    \"react\": \"19.0.0\"\n  }\n}\n",
            "src/app/page.tsx", "import { greeting } from '../lib/text';\n\nexport default function Home() {\n  return "
                + "<main>{greeting()}</main>;\n}\n",
            "src/lib/text.ts", "export function greeting() {\n  return 'hello';\n}\n"),
        fixture("spring-boot", "ShopApplication.java", "placeOrder",
            "pom.xml", "<project>\n  <artifactId>shop</artifactId>\n  <version>1.0</version>\n  <description>Demo project "
                + "for Spring Boot</description>\n  <dependencies>\n    <dependency>\n      <artifactId>"
                + "spring-boot-starter-web</artifactId>\n    </dependency>\n  </dependencies>\n  <build><plugins>\n"
                + "    <artifactId>spring-boot-maven-plugin</artifactId>\n  </plugins></build>\n</project>\n",
            "HELP.md", "# Getting Started\n\n### Reference Documentation\n",
            "src/main/java/shop/ShopApplication.java", "package shop;\n\n@SpringBootApplication\npublic class "
                + "ShopApplication {\n    public static void main(String[] args) {\n        new OrderService()"
                + ".placeOrder();\n    }\n}\n",
            "src/main/java/shop/OrderService.java", "package shop;\n\npublic class OrderService {\n    public int "
                + "placeOrder() {\n        return 1;\n    }\n    public int cancelOrder() {\n        return 0;\n    }\n}\n"),
        fixture("plain-java", "Main.java", "countWords",
            "src/Main.java", "public class Main {\n    public static void main(String[] args) {\n        new Counter()"
                + ".countWords(\"a b\");\n    }\n}\n",
            "src/Counter.java", "public class Counter {\n    public int countWords(String text) {\n        return "
                + "text.split(\" \").length;\n    }\n    public int countLines(String text) {\n        return 1;\n    }\n}\n"),
        fixture("flask", "app.py", "load_notes",
            "requirements.txt", "flask\n",
            "app.py", "\"\"\"Keeps short notes over HTTP.\"\"\"\nfrom flask import Flask\nfrom store import load_notes\n\n"
                + "app = Flask(__name__)\n\n\n@app.route(\"/notes\")\ndef notes():\n    return load_notes()\n\n\n"
                + "if __name__ == \"__main__\":\n    app.run()\n",
            "store.py", "def load_notes():\n    return []\n"),
        fixture("django", "views.py", "latest_posts",
            "requirements.txt", "django\n",
            "manage.py", "import django\n\nif __name__ == \"__main__\":\n    django.setup()\n",
            "blog/views.py", "from blog.models import latest_posts\n\n\ndef index(request):\n    return latest_posts()\n",
            "blog/models.py", "def latest_posts():\n    return []\n"),
        fixture("fastapi", "main.py", "find_item",
            "requirements.txt", "fastapi\nuvicorn\n",
            "main.py", "from fastapi import FastAPI\nfrom items import find_item\n\napp = FastAPI()\n\n\n"
                + "@app.get(\"/items\")\ndef items():\n    return find_item(1)\n",
            "items.py", "def find_item(number):\n    return {\"id\": number}\n"),
        fixture("go", "main.go", "Greet",
            "go.mod", "module example.com/hello\n\ngo 1.22\n",
            "main.go", "package main\n\nimport \"fmt\"\n\n// Prints a greeting for the given name.\nfunc main() {\n"
                + "\tfmt.Println(Greet(\"you\"))\n}\n",
            "greet.go", "package main\n\nfunc Greet(name string) string {\n\treturn \"hi \" + name\n}\n"),
        fixture("rust", "main.rs", "parse_line",
            "Cargo.toml", "[package]\nname = \"reader\"\nversion = \"0.1.0\"\ndescription = \"Reads lines and counts "
                + "them\"\n",
            "src/main.rs", "mod parse;\n\nfn main() {\n    parse::parse_line(\"a\");\n}\n",
            "src/parse.rs", "pub fn parse_line(line: &str) -> usize {\n    line.len()\n}\n"),
        fixture("notebooks", "explore.ipynb", "clean_rows",
            "explore.ipynb", "{\n \"cells\": [\n  {\n   \"cell_type\": \"markdown\",\n   \"source\": [\n    \"# Sales "
                + "forecast study\"\n   ]\n  },\n  {\n   \"cell_type\": \"code\",\n   \"source\": [\n    \"import pandas "
                + "as pd\\n\",\n    \"def clean_rows(frame):\\n\",\n    \"    return frame.dropna()\\n\",\n    "
                + "\"clean_rows(pd.DataFrame())\"\n   ]\n  }\n ]\n}\n"),
        fixture("scripts-only", "backup.py", "copy_folder",
            "backup.py", "# Copies a folder to a second disk.\nimport shutil\n\n\ndef copy_folder(source, target):\n    "
                + "shutil.copytree(source, target)\n\n\nif __name__ == \"__main__\":\n    copy_folder(\"a\", \"b\")\n",
            "rename.py", "def rename_all(names):\n    return [name.lower() for name in names]\n"),
        fixture("monorepo", "index.ts", "sharedTotal",
            "package.json", "{\n  \"private\": true,\n  \"workspaces\": [\"packages/*\"]\n}\n",
            "packages/core/package.json", "{\n  \"description\": \"Shared money arithmetic\"\n}\n",
            "packages/core/src/index.ts", "export function sharedTotal(values: number[]) {\n  return values.length;\n}\n",
            "packages/web/package.json", "{\n  \"scripts\": {\n    \"dev\": \"vite\"\n  }\n}\n",
            "packages/web/src/main.ts", "import { sharedTotal } from '../../core/src/index';\n\nsharedTotal([1]);\n"),
        fixture("three-unrelated", "app.py", "roll_dice",
            "dice/requirements.txt", "flask\n",
            "dice/app.py", "def roll_dice():\n    return 4\n\n\nif __name__ == \"__main__\":\n    roll_dice()\n",
            "clock/go.mod", "module clock\n", "clock/main.go", "package main\n\nfunc main() {\n}\n",
            "tally/composer.json", "{\n  \"description\": \"Counts votes for a club\"\n}\n",
            "tally/index.php", "<?php\nrequire 'count.php';\necho countVotes([]);\n",
            "tally/count.php", "<?php\nfunction countVotes($votes) {\n  return count($votes);\n}\n"),
        fixture("no-readme-no-manifest", "one.js", "addUp",
            "one.js", "const { addUp } = require('./two');\naddUp(1, 2);\n",
            "two.js", "function addUp(a, b) {\n  return a + b;\n}\nmodule.exports = { addUp };\n"),
        fixture("csharp", "Program.cs", "Total",
            "Till.csproj", "<Project Sdk=\"Microsoft.NET.Sdk\">\n  <PropertyGroup>\n    <OutputType>Exe</OutputType>\n"
                + "  </PropertyGroup>\n</Project>\n",
            "Program.cs", "class Program\n{\n    static void Main(string[] args)\n    {\n        new Basket().Total();\n"
                + "    }\n}\n",
            "Basket.cs", "public class Basket\n{\n    public int Total()\n    {\n        return 0;\n    }\n}\n"),
        fixture("php", "index.php", "renderPage",
            "composer.json", "{\n  \"description\": \"A tiny guest book\",\n  \"require\": {\n    \"php\": \">=8.1\"\n"
                + "  }\n}\n",
            "index.php", "<?php\nrequire 'page.php';\necho renderPage();\n",
            "page.php", "<?php\nfunction renderPage() {\n  return 'guests';\n}\n"),
        fixture("ruby", "main.rb", "shuffle_cards",
            "Gemfile", "source 'https://rubygems.org'\ngem 'sinatra'\n",
            "main.rb", "require_relative 'deck'\nputs shuffle_cards\n",
            "deck.rb", "def shuffle_cards\n  [1, 2].shuffle\nend\n"),
        fixture("flutter", "main.dart", "countTaps",
            "pubspec.yaml", "name: taps\ndescription: A new Flutter project.\ndependencies:\n  flutter:\n    sdk: flutter\n",
            "README.md", "# taps\n\nA new Flutter project.\n",
            "lib/main.dart", "import 'counter.dart';\n\nvoid main() {\n  countTaps(1);\n}\n",
            "lib/counter.dart", "int countTaps(int taps) {\n  return taps + 1;\n}\n"),
        fixture("cpp", "main.cpp", "add_numbers",
            "CMakeLists.txt", "cmake_minimum_required(VERSION 3.20)\nproject(adder)\n",
            "main.cpp", "#include \"sum.h\"\n\nint main() {\n  return add_numbers(1, 2);\n}\n",
            "sum.h", "int add_numbers(int a, int b);\n",
            "sum.cpp", "int add_numbers(int a, int b) {\n  return a + b;\n}\n"),
        fixture("static-pages", "index.html", "openMenu",
            "index.html", "<!doctype html>\n<title>Bakery</title>\n<script src=\"menu.js\"></script>\n<button "
                + "onclick=\"openMenu()\">Menu</button>\n",
            "menu.js", "function openMenu() {\n  document.title = 'open';\n}\n",
            "style.css", "body { margin: 0; }\n"),
        fixture("foreign-readme-data", "tool.py", "read_rows",
            "README.md", "# Outil\n\nAnalyse les ventes du magasin et produit un rapport hebdomadaire.\n",
            "tool.py", "def read_rows(path):\n    return open(path).readlines()\n\n\nif __name__ == \"__main__\":\n    "
                + "read_rows(\"sales.csv\")\n",
            "sales.csv", "read_rows,1\n", "links.txt", "https://example.test/read_rows\n",
            "huge.js", "// read_rows\n".repeat(120_000)),
        fixture("empty", "app.py", "start_up"),
        fixture("undescribed-part", "main.jsx", "listOrders",
            "shopfront/package.json", "{\n  \"name\": \"corner-shop\",\n  \"dependencies\": {\n    \"react\": "
                + "\"19.0.0\"\n  }\n}\n",
            "shopfront/src/main.jsx", "import Home from './pages/Home.jsx';\ncreateRoot(el).render(<Home />);\n",
            "shopfront/src/pages/Home.jsx", "export default function Home() {\n  return <div />;\n}\n",
            "shopfront/src/services/orders.js", "export function listOrders() {\n  return [];\n}\n",
            "worker/requirements.txt", "flask\n",
            "worker/serve.py", "def send():\n    return 1\n"),
        fixture("shadowed-module", "run.py", "load_cache",
            "requirements.txt", "cachetools\n",
            "tools/cache.py", "def load_cache():\n    return {}\n",
            "tools/run.py", "import cache\n\ncache.load_cache()\n",
            "web/views.py", "from cachetools import cache\n\n\n@cache\ndef page():\n    return 1\n"),
        fixture("saved-page", "recipe.html", "openMenu",
            "recipe.html", "<html><head><title>Lentil soup</title></head><body><h1>Soup for four</h1></body></html>\n",
            "recipe_files/tracker.js", "function openMenu() {}\n",
            "recipe_files/style.css", "body {}\n"));

    private static final Map<String, Set<String>> TECHNOLOGIES = Map.ofEntries(
        Map.entry("Java", Set.of("spring-boot", "plain-java")), Map.entry("Kotlin", Set.of()),
        Map.entry("JavaScript", Set.of("node-express", "react-vite", "next-default-readme", "no-readme-no-manifest",
            "static-pages", "foreign-readme-data", "monorepo", "undescribed-part")),
        Map.entry("TypeScript", Set.of("next-default-readme", "monorepo")),
        Map.entry("Python", Set.of("flask", "django", "fastapi", "scripts-only", "three-unrelated",
            "foreign-readme-data", "notebooks",
            "undescribed-part", "shadowed-module")),
        Map.entry("Rust", Set.of("rust")), Map.entry("C#", Set.of("csharp")),
        Map.entry("PHP", Set.of("php", "three-unrelated")), Map.entry("Ruby", Set.of("ruby")),
        Map.entry("Dart", Set.of("flutter")), Map.entry("C++", Set.of("cpp")),
        Map.entry("React", Set.of("react-vite", "next-default-readme", "undescribed-part")), Map.entry("Next.js", Set.of("next-default-readme")),
        Map.entry("Vue", Set.of()), Map.entry("Angular", Set.of()), Map.entry("Express", Set.of("node-express")),
        Map.entry("Flask", Set.of("flask", "three-unrelated", "undescribed-part")), Map.entry("Django", Set.of("django")),
        Map.entry("FastAPI", Set.of("fastapi")), Map.entry("Spring Boot", Set.of("spring-boot")),
        Map.entry("Laravel", Set.of()), Map.entry("Flutter", Set.of("flutter")), Map.entry("Docker", Set.of()));

    private static final Pattern SOURCE = Pattern.compile("^  \\[\\d+\\] (.+?):([\\d,]+)(?:,\\.\\.\\.)?$");

    private static List<String> problems(Path root, Fixture fixture, String answer, Intent wanted, Intent found,
                                         String previous) throws IOException {
        List<String> problems = new ArrayList<>();
        if (answer.isBlank()) problems.add("empty answer");
        if (answer.equals(previous) && !answer.contains(AnswerLayout.SOURCES)) problems.add("same fallback twice");
        if (found != wanted && !(wanted == Intent.ARCHITECTURE && found == Intent.PROJECT_OVERVIEW)) {
            problems.add("intent " + found + ", not " + wanted);
        }
        int at = answer.indexOf(AnswerLayout.SOURCES);
        for (String line : at < 0 ? List.<String>of() : answer.substring(at).lines().toList()) {
            Matcher source = SOURCE.matcher(line);
            if (!source.matches()) continue;
            String path = source.group(1);
            if (path.matches("(?i).*\\.(csv|log|lock|txt)") && !path.endsWith("requirements.txt")
                && !path.endsWith("CMakeLists.txt") || path.startsWith("http")) {
                problems.add("data file as evidence: " + path);
            }
            Path file = root.resolve(path);
            if (!Files.isRegularFile(file)) {
                problems.add("cited file missing: " + path);
                continue;
            }
            int count = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).lines().toList().size();
            for (String number : source.group(2).split(",")) {
                if (!number.isEmpty() && (Integer.parseInt(number) < 1 || Integer.parseInt(number) > count)) {
                    problems.add("cited line missing: " + path + ":" + number);
                }
            }
        }
        // Text quoted from the project may say anything; only the answer's own words are checked.
        String own = at < 0 ? answer : answer.substring(0, at);
        for (var technology : TECHNOLOGIES.entrySet()) {
            if (technology.getValue().contains(fixture.name())) continue;
            if (Pattern.compile("(?<![\\w.+#/-])" + Pattern.quote(technology.getKey()) + "(?![\\w+#/-])")
                .matcher(own).find()) problems.add("names absent technology " + technology.getKey());
        }
        return problems;
    }

    @Test
    void theSameTenQuestionsOnEveryFixture() throws Exception {
        assertTrue(FIXTURES.size() >= 12);
        StringBuilder table = new StringBuilder(String.format("%-24s%s%n", "project", "  1  2  3  4  5  6  7  8  9 10"));
        StringBuilder failures = new StringBuilder();
        StringBuilder answers = new StringBuilder();
        for (Fixture fixture : FIXTURES) {
            Path root = Files.createDirectories(base.resolve(fixture.name()));
            for (var file : fixture.files().entrySet()) ShieldProject.file(root, file.getKey(), file.getValue());
            Conversation conversation = new Conversation(new FileAnswers((project, question) -> null),
                new QuestionUnderstanding(null, null));
            List<Map.Entry<String, Intent>> questions = List.of(
                Map.entry("what is this about", Intent.PROJECT_OVERVIEW),
                Map.entry("how does it work", Intent.PROJECT_OVERVIEW),
                Map.entry("how do I run it", Intent.HOW_TO_RUN),
                Map.entry("what tech is used", Intent.TECH_STACK),
                Map.entry("where do I start", Intent.ENTRY_POINTS),
                Map.entry("what are the main parts", Intent.ARCHITECTURE),
                Map.entry("explain " + fixture.main(), Intent.EXPLAIN_FILE_OR_SYMBOL),
                Map.entry("where is " + fixture.function() + " used", Intent.FIND_SYMBOL),
                Map.entry("tell me more", Intent.FOLLOW_UP),
                Map.entry("2", Intent.FOLLOW_UP));
            table.append(String.format("%-24s", fixture.name()));
            String previous = null;
            for (int i = 0; i < questions.size(); i++) {
                String question = questions.get(i).getKey();
                List<String> problems;
                try {
                    String answer = conversation.answer(root, question).text();
                    answers.append("\n=== ").append(fixture.name()).append(" > ").append(question).append('\n')
                        .append(answer).append('\n');
                    problems = problems(root, fixture, answer, questions.get(i).getValue(),
                        Intent.valueOf(conversation.explainIntent().replaceAll("intent=(\\w+).*", "$1")), previous);
                    previous = answer;
                } catch (Exception e) {
                    problems = List.of("crash: " + e);
                }
                table.append(problems.isEmpty() ? "  ." : "  X");
                if (!problems.isEmpty()) {
                    failures.append(String.format("%s q%d \"%s\": %s%n", fixture.name(), i + 1, question,
                        String.join("; ", problems)));
                }
            }
            table.append('\n');
        }
        System.out.println(table + "(. pass, X fail)\n" + failures);
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target", "any-project-answers.txt"), answers);
        assertTrue(failures.isEmpty(), failures.toString());
    }
}
