package io.explainit.indexing;

import io.explainit.inference.InferenceException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;

public interface SemanticIndexer {
    record Progress(int chunks, int reused, int generated) { }

    Progress index(Path projectDirectory, String projectId, Consumer<Progress> progress)
        throws IOException, InferenceException, InterruptedException;
}
