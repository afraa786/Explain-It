package io.explainit.cli;

import io.explainit.service.ProjectScanService;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

class ProjectInventoryTest {
    @TempDir
    Path root;

    @Test
    void inventoriesThreeLanguagesWithEvidenceAndSurvivesABrokenProject() throws Exception {
        write("web/package.json", "{\"dependencies\":{\"react\":\"18\"},\"devDependencies\":{\"jest\":\"29\"}}");
        write("web/src/app.ts", "export const app = 1;\n");
        write("web/node_modules/dep/index.js", "module.exports = 1;\n");
        write("pytool/requirements.txt", "flask==3.0.0\npytest==8.0.0\n");
        write("pytool/app.py", "from flask import Flask\n");
        write("gosvc/go.mod", "module demo\nrequire github.com/gin-gonic/gin v1.9.1\n");
        write("gosvc/main.go", "package main\n");
        write("gosvc/Dockerfile", "FROM golang\n");
        write("gosvc/.github/workflows/ci.yml", "on: push\n");
        write("broken/package.json", "{ not json");
        Files.write(root.resolve("broken/blob.js"), new byte[] {0, 1, 2, (byte) 0xff});

        StringWriter out = new StringWriter();
        CommandLine command = new CommandLine(new ScanCommand(new ProjectScanService(),
            new ScanCacheService(root.resolve("cache"))));
        command.setOut(new PrintWriter(out, true));
        assertEquals(0, command.execute("--json", root.toString()), out.toString());

        JsonNode json = new ObjectMapper().readTree(out.toString());
        JsonNode technologies = json.path("technologies");
        assertTrue(technologies.path("Languages").has("TypeScript"));
        assertTrue(technologies.path("Languages").has("Python"));
        assertTrue(technologies.path("Languages").has("Go"));
        assertEquals(1, json.path("languages").path("TypeScript").intValue());
        assertTrue(json.path("languages").path("JavaScript").asInt(0) <= 1);
        assertEquals("package.json (react)",
            technologies.path("Frameworks").path("React").get(0).path("evidence").stringValue());
        assertTrue(technologies.path("Frameworks").has("Flask"));
        assertTrue(technologies.path("Frameworks").has("Gin"));
        assertTrue(technologies.path("Testing").has("Jest"));
        assertTrue(technologies.path("Testing").has("pytest"));
        assertTrue(technologies.path("Tools").has("Docker"));
        assertTrue(technologies.path("CI").has("GitHub Actions"));
        assertTrue(out.toString().contains("Invalid JSON in package.json"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
