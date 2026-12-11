package io.explainit.scan;

import java.nio.file.Path;

public final class ProjectScanRequest {

    private final Path scanRoot;

    public ProjectScanRequest(Path scanRoot) {
        this.scanRoot = scanRoot;
    }

    public Path getScanRoot() {
        return scanRoot;
    }
}
