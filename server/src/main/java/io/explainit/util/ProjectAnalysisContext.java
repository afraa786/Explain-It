package io.explainit.util;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class ProjectAnalysisContext {

    private final FileScanResult scanResult;

    private ProjectAnalysisContext(FileScanResult scanResult) {
        this.scanResult = scanResult;
    }

    public static ProjectAnalysisContext scan(Path projectRoot) throws IOException {
        return scan(projectRoot, FileTraversalPolicy.defaults(), List.of());
    }

    public static ProjectAnalysisContext scan(
        Path projectRoot,
        FileTraversalPolicy policy,
        Collection<Path> excludedSubtrees
    ) throws IOException {
        return new ProjectAnalysisContext(
            new FileTraversal(policy).scan(projectRoot, excludedSubtrees)
        );
    }

    public static ProjectAnalysisContext fromScanResult(FileScanResult scanResult) {
        if (scanResult == null) {
            throw new IllegalArgumentException("Scan result is required.");
        }
        return new ProjectAnalysisContext(scanResult);
    }

    public Path getProjectRoot() {
        return scanResult.getRoot();
    }

    public FileScanResult getFiles() {
        return scanResult;
    }

    public FileScanResult getScanResult() {
        return scanResult;
    }

    public Set<String> getAllFileExtensions() {
        return scanResult.getAllFileExtensions();
    }

    public List<Path> findFilesByExtension(String extension) {
        return scanResult.findFilesByExtension(extension);
    }

    public Optional<Path> findFile(String filename) {
        return scanResult.findFile(filename);
    }

    public Optional<Path> findDirectory(String directoryName) {
        return scanResult.findDirectory(directoryName);
    }

    public boolean fileExists(String filename) {
        return scanResult.fileExists(filename);
    }

    public boolean directoryExists(String relativeDirectory) {
        return scanResult.directoryExists(relativeDirectory);
    }

    public String readFileAsString(Path path) {
        return scanResult.readTextFile(path).orElse("");
    }

    public long countFilesByExtension(String extension) {
        return scanResult.countFilesByExtension(extension);
    }

    public long countAllFiles() {
        return scanResult.countAllFiles();
    }

    public long countDirectories() {
        return scanResult.countDirectories();
    }
}
