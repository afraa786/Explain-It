package io.explainit.controller;

import static org.junit.jupiter.api.Assertions.*;

import io.explainit.indexing.CodeIndexService;
import io.explainit.qa.EvidenceRetriever;
import io.explainit.qa.GroundedAnswerService;
import io.explainit.qa.IndexEvidenceRetriever;
import io.explainit.qa.QuestionAnswerer;
import io.explainit.inference.ChatInference;
import io.ExplainItApplication;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DashboardControllerTest {
    private static final String TOKEN = "test-token-with-at-least-thirty-two-characters";
    @TempDir Path project;

    private MockHttpServletRequest request(String token) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.setServerName("localhost");
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }

    @Test
    void requiresEnabledConfigurationLoopbackHostAndToken() {
        var disabled = new DashboardController("", "");
        assertEquals(403, disabled.snapshot(request(TOKEN)).getStatusCode().value());
        var controller = new DashboardController(project.toString(), TOKEN);
        assertEquals(403, controller.snapshot(request("wrong")).getStatusCode().value());
        var remote = request(TOKEN);
        remote.setRemoteAddr("192.0.2.1");
        assertEquals(403, controller.snapshot(remote).getStatusCode().value());
        var rebinding = request(TOKEN);
        rebinding.setServerName("attacker.example");
        assertEquals(403, controller.snapshot(rebinding).getStatusCode().value());
        assertEquals(404, controller.snapshot(request(TOKEN)).getStatusCode().value());
    }

    @Test
    void snapshotAndSearchUseExistingIndexAndRejectStaleSource() throws Exception {
        Files.writeString(project.resolve("pom.xml"), "<project/>");
        Path source = project.resolve("Auth.java");
        Files.writeString(source, "class Auth {\n  void authenticate() {}\n}\n");
        new CodeIndexService().index(project);
        var controller = new DashboardController(project.toString(), TOKEN);
        var snapshot = controller.snapshot(request(TOKEN));
        assertEquals(200, snapshot.getStatusCode().value());
        assertEquals(1, ((Map<?, ?>) snapshot.getBody()).get("fileCount"));
        MockHttpServletRequest search = request(TOKEN);
        search.setContent("{\"question\":\"authenticate\"}".getBytes(StandardCharsets.UTF_8));
        EvidenceRetriever.Result result = (EvidenceRetriever.Result) controller.search(search).getBody();
        assertFalse(result.snippets().isEmpty());
        Files.writeString(source, "class Auth { void changed() {} }\n");
        search = request(TOKEN);
        search.setContent("{\"question\":\"authenticate\"}".getBytes(StandardCharsets.UTF_8));
        result = (EvidenceRetriever.Result) controller.search(search).getBody();
        assertTrue(result.snippets().isEmpty());
    }

    @Test
    void rejectsMalformedAndOversizedInputWithoutReadingForUnauthorizedRequests() {
        var controller = new DashboardController(project.toString(), TOKEN);
        var invalid = request(TOKEN);
        invalid.setContent("{".getBytes(StandardCharsets.UTF_8));
        assertEquals(400, controller.search(invalid).getStatusCode().value());
        var oversized = request(TOKEN);
        oversized.setContent(new byte[8193]);
        assertEquals(400, controller.ask(oversized).getStatusCode().value());
        var unauthorized = request("wrong");
        unauthorized.setContent(new byte[8193]);
        assertEquals(403, controller.ask(unauthorized).getStatusCode().value());
    }

    @Test
    void answersUseVerifiedEvidenceAndRejectInventedCitations() throws Exception {
        Files.writeString(project.resolve("pom.xml"), "<project/>");
        Files.writeString(project.resolve("Auth.java"), "class Auth {\n void authenticate() {}\n}\n");
        new CodeIndexService().index(project);
        String[] citation = {"Auth.java:1-1"};
        var controller = new DashboardController(project.toString(), TOKEN, () ->
            new GroundedAnswerService(new IndexEvidenceRetriever(new CodeIndexService()),
                (ChatInference) (model, messages) -> new ChatInference.Reply(
                    "{\"insufficient_evidence\":false,\"statements\":[{\"kind\":\"confirmed\","
                    + "\"text\":\"class Auth {\",\"citations\":[\"" + citation[0] + "\"]}]}", "test"),
                () -> "test"));
        var input = request(TOKEN);
        input.setContent("{\"question\":\"authenticate\"}".getBytes(StandardCharsets.UTF_8));
        var answer = (QuestionAnswerer.Answer) controller.ask(input).getBody();
        assertEquals(QuestionAnswerer.Status.ANSWERED, answer.status());
        assertTrue(answer.text().contains("Auth.java:1-1"));
        citation[0] = "Fake.java:1-1";
        input = request(TOKEN);
        input.setContent("{\"question\":\"authenticate\"}".getBytes(StandardCharsets.UTF_8));
        answer = (QuestionAnswerer.Answer) controller.ask(input).getBody();
        assertEquals(QuestionAnswerer.Status.REJECTED, answer.status());
    }

    @Test
    void springRouteSerializesRealIndexedData() throws Exception {
        Files.writeString(project.resolve("pom.xml"), "<project/>");
        Files.writeString(project.resolve("Example.java"), "class Example {}\n");
        new CodeIndexService().index(project);
        var mvc = MockMvcBuilders.standaloneSetup(new DashboardController(project.toString(), TOKEN)).build();
        String json = mvc.perform(get("/api/dashboard/snapshot").header("Authorization", "Bearer " + TOKEN))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(json.contains("Example.java"));
        assertTrue(json.contains("\"fileCount\":1"));
    }

    @Test
    void runningServerServesAuthorizedSnapshotAndVerifiedSearchWithCors() throws Exception {
        Files.writeString(project.resolve("pom.xml"), "<project/>");
        Files.writeString(project.resolve("Auth.java"), "class Auth { void authenticate() {} }\n");
        new CodeIndexService().index(project);
        try (var context = new SpringApplicationBuilder(ExplainItApplication.class).run(
                "--server.port=0", "--server.address=127.0.0.1",
                "--EXPLAINIT_DASHBOARD_PROJECT=" + project, "--EXPLAINIT_DASHBOARD_TOKEN=" + TOKEN)) {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            var client = HttpClient.newHttpClient();
            var snapshot = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dashboard/snapshot"))
                .header("Authorization", "Bearer " + TOKEN).header("Origin", "http://localhost:5173").GET().build();
            var response = client.send(snapshot, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals("http://localhost:5173", response.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
            assertTrue(response.body().contains("Auth.java"));
            var search = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/dashboard/search"))
                .header("Authorization", "Bearer " + TOKEN).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"question\":\"authenticate\"}")).build();
            var result = client.send(search, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, result.statusCode());
            assertTrue(result.body().contains("Auth.java"));
            assertTrue(result.body().contains("authenticate"));

            var archive = new ByteArrayOutputStream();
            try (var zip = new ZipOutputStream(archive)) {
                zip.putNextEntry(new ZipEntry("pom.xml"));
                zip.write("<project/>".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
                zip.putNextEntry(new ZipEntry("src/main/java/Example.java"));
                zip.write("class Example {}".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            String boundary = "explainit-test-boundary";
            var multipart = new ByteArrayOutputStream();
            multipart.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; "
                + "filename=\"project.zip\"\r\nContent-Type: application/zip\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            multipart.write(archive.toByteArray());
            multipart.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            var upload = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/explain/analyze"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipart.toByteArray())).build();
            var analysis = client.send(upload, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, analysis.statusCode());
            assertTrue(analysis.body().contains("projectMetadata"));
        }
    }
}
