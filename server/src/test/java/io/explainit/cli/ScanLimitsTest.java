package io.explainit.cli;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** End-to-end checks of "scan --json" for Django detection and the per-project caps. */
@Timeout(90)
class ScanLimitsTest {
    @TempDir
    Path temp;

    @AfterEach
    void restoreCap() {
        BoundedScan.fileCap = BoundedScan.MAX_FILES_PER_PROJECT;
    }

    @Test
    void nodeMigrationsFolderIsNotDjango() throws Exception {
        write("app/package.json", "{}");
        write("app/migrations/001.sql", "create table a(id int);");
        assertFalse(scan("app").toString().contains("Django"));
    }

    @Test
    void managePyWithMigrationsIsDjangoWithEvidence() throws Exception {
        write("site/manage.py", "import django\n");
        write("site/requirements.txt", "gunicorn\n");
        write("site/blog/migrations/0001_initial.py", "x = 1\n");
        assertTrue(djangoEvidence(scan("site")).contains("manage.py"));
    }

    @Test
    void requirementsDjangoWithMigrationsIsDjangoWithEvidence() throws Exception {
        write("site/requirements.txt", "Django==5.0\n");
        write("site/blog/migrations/0001_initial.py", "x = 1\n");
        assertTrue(djangoEvidence(scan("site")).contains("requirements.txt"));
    }

    @Test
    void pyprojectDjangoWithMigrationsIsDjangoWithEvidence() throws Exception {
        write("site/pyproject.toml", "[project]\nname = \"s\"\ndependencies = [\n  \"django>=5\",\n]\n");
        write("site/blog/migrations/0001_initial.py", "x = 1\n");
        assertTrue(djangoEvidence(scan("site")).contains("pyproject.toml"));
    }

    @Test
    void flaskWithMigrationsIsNotDjango() throws Exception {
        write("api/requirements.txt", "flask\ndjango-environ\n");
        write("api/pyproject.toml", "[project]\nname = \"a\"\ndependencies = [\"flask\"]\n");
        write("api/migrations/versions/a.py", "x = 1\n");
        assertFalse(scan("api").path("technologies").path("Tools").has("Django Migrations"));
    }

    @Test
    void onlyTheDjangoProjectGetsTheItem() throws Exception {
        write("many/site/manage.py", "import django\n");
        write("many/site/requirements.txt", "django\n");
        write("many/site/blog/migrations/0001.py", "x = 1\n");
        write("many/web/package.json", "{}");
        write("many/web/migrations/001.sql", "select 1;");
        write("many/api/requirements.txt", "flask\n");
        write("many/api/migrations/a.py", "x = 1\n");
        JsonNode uses = scan("many").path("technologies").path("Tools").path("Django Migrations");
        assertEquals(1, uses.size(), uses.toString());
        assertEquals("site", uses.get(0).path("project").stringValue());
    }

    @Test
    void largeAndBinaryFilesAreNotCounted() throws Exception {
        write("many/a/requirements.txt", "flask\n");
        write("many/a/ok.py", "x = 1\n");
        write("many/a/big.py", "#".repeat(1_100_000));
        Files.write(temp.resolve("many/a/blob.py"), new byte[] {1, 0, 2, 0});
        write("many/b/package.json", "{}");
        assertEquals(1, scan("many").path("languages").path("Python").intValue());
    }

    @Test
    void largeAndBinaryFilesAreNotReadOrCountedInASingleProject() throws Exception {
        write("one/package.json", "{\"dependencies\":{\"express\":\"4\"},\"pad\":\"" + "x".repeat(1_100_000) + "\"}");
        write("one/ok.js", "const a = 1;\n");
        write("one/big.js", "/".repeat(1_100_000));
        Files.write(temp.resolve("one/blob.js"), new byte[] {1, 0, 2, 0});
        JsonNode json = scan("one");
        assertEquals(1, json.path("languages").path("JavaScript").intValue());
        assertFalse(json.path("technologies").path("Frameworks").has("Express.js"), json.toString());
    }

    @Test
    void fileCapStopsEachProjectAndJsonSaysSo() throws Exception {
        write("many/a/package.json", "{}");
        write("many/b/package.json", "{}");
        for (int i = 0; i < 80; i++) write("many/a/f" + i + ".js", "1;\n");
        BoundedScan.fileCap = 50;
        JsonNode json = scan("many");
        assertTrue(json.path("languages").path("JavaScript").intValue() <= 50);
        assertTrue(json.path("skipped").toString().contains("a: only the first 50 files"), json.toString());
    }

    @Test
    void fileCapAppliesWhenTheSelectedFolderIsTheProject() throws Exception {
        write("one/package.json", "{}");
        for (int i = 0; i < 80; i++) write("one/f" + i + ".js", "1;\n");
        BoundedScan.fileCap = 50;
        JsonNode json = scan("one");
        assertTrue(json.path("languages").path("JavaScript").intValue() <= 50);
        assertTrue(json.path("skipped").toString().contains("only the first 50 files"), json.toString());
    }

    private static String djangoEvidence(JsonNode json) {
        JsonNode uses = json.path("technologies").path("Tools").path("Django Migrations");
        assertEquals(1, uses.size(), json.toString());
        return uses.get(0).path("evidence").stringValue();
    }

    @Test
    void theSetupTipFollowsAReadableScanButNeverJson() throws Exception {
        write("app/package.json", "{}");
        ScanCommand scan = new ScanCommand(BoundedScan.service(java.time.Duration.ofMinutes(10)),
            new ScanCacheService(temp.resolve("cache")));
        scan.afterScan(writer -> writer.println(FirstRunTip.TEXT));
        StringWriter json = new StringWriter();
        CommandLine command = new CommandLine(scan).setOut(new PrintWriter(json, true));
        assertEquals(0, command.execute("--json", temp.resolve("app").toString()));
        assertFalse(json.toString().contains(FirstRunTip.TEXT));
        new ObjectMapper().readTree(json.toString());

        ScanCommand readable = new ScanCommand(BoundedScan.service(java.time.Duration.ofMinutes(10)),
            new ScanCacheService(temp.resolve("cache")));
        readable.afterScan(writer -> writer.println(FirstRunTip.TEXT));
        StringWriter text = new StringWriter();
        assertEquals(0, new CommandLine(readable).setOut(new PrintWriter(text, true))
            .execute(temp.resolve("app").toString()));
        assertTrue(text.toString().contains(FirstRunTip.TEXT), text.toString());
    }

    private JsonNode scan(String folder) throws Exception {
        StringWriter out = new StringWriter();
        CommandLine command = new CommandLine(new ScanCommand(BoundedScan.service(java.time.Duration.ofMinutes(10)),
            new ScanCacheService(temp.resolve("cache"))));
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(new StringWriter()));
        command.execute("--json", temp.resolve(folder).toString());
        return new ObjectMapper().readTree(out.toString());
    }

    private void write(String relative, String content) throws IOException {
        Path file = temp.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
