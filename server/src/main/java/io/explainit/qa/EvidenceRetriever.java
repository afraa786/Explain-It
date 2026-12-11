package io.explainit.qa;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

public interface EvidenceRetriever {
    record Snippet(String path, int startLine, int endLine, String content) {
        public String citation() {
            return path + ":" + startLine + "-" + endLine;
        }
    }

    record Result(List<Snippet> snippets, List<String> warnings) {
        public Result {
            snippets = List.copyOf(snippets);
            warnings = List.copyOf(warnings);
        }
    }

    Result retrieve(Path projectDirectory, String question) throws IOException;
}
