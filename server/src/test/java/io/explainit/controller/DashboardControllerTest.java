package io.explainit.controller;

import static org.junit.jupiter.api.Assertions.*;

import io.explainit.indexing.CodeIndexService;
import io.explainit.qa.EvidenceRetriever;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;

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
}
