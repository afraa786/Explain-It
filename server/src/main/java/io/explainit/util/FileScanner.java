package io.explainit.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

public class FileScanner {

    public static Set<String> getAllFileExtensions(Path rootPath) throws IOException {
        return completeScan(rootPath).getAllFileExtensions();
    }

    public static List<Path> findFilesByExtension(Path rootPath, String extension) throws IOException {
        return completeScan(rootPath).findFilesByExtension(extension);
    }

    public static List<String> readFileAsLines(Path filePath) throws IOException {
        String content = readFileAsString(filePath);
        try (BufferedReader reader = new BufferedReader(new StringReader(content))) {
            return reader.lines().collect(Collectors.toCollection(ArrayList::new));
        }
    }

    public static String readFileAsString(Path filePath) throws IOException {
        Path parent = filePath == null ? null : filePath.toAbsolutePath().normalize().getParent();
        if (parent == null) {
            throw new IOException("File is outside the scanned project scope.");
        }
        ProjectAnalysisContext context = ProjectAnalysisContext.scan(parent);
        String content = context.readFileAsString(filePath);
        requireComplete(context);
        if (content.isEmpty() && context.getScanResult().getIssues().stream().anyMatch(issue ->
            issue.getCode() == FileTraversalIssue.Code.SENSITIVE_FILE_SKIPPED
                && issue.getRelativePath().equals(context.getScanResult().relativePath(filePath)))) {
            throw new IOException("Sensitive file content is not accessible.");
        }
        return content;
    }

    public static long countFilesByExtension(Path rootPath, String extension) throws IOException {
        return completeScan(rootPath).countFilesByExtension(extension);
    }

    public static boolean fileExists(Path rootPath, String filename) throws IOException {
        return completeScan(rootPath).fileExists(filename);
    }

    public static Optional<Path> findFile(Path rootPath, String filename) throws IOException {
        return completeScan(rootPath).findFile(filename);
    }

    public static long calculateTotalSize(Path rootPath) throws IOException {
        return completeScan(rootPath).getTotalSizeBytes();
    }

    public static long countDirectories(Path rootPath) throws IOException {
        return completeScan(rootPath).countDirectories();
    }

    public static long countAllFiles(Path rootPath) throws IOException {
        return completeScan(rootPath).countAllFiles();
    }

    private static FileScanResult completeScan(Path rootPath) throws IOException {
        FileScanResult result = FileTraversal.defaults().scan(rootPath);
        if (result.isPartial()) {
            throw new IOException("Filesystem traversal was incomplete.");
        }
        return result;
    }

    private static void requireComplete(ProjectAnalysisContext context) throws IOException {
        if (context.getScanResult().isPartial()) {
            throw new IOException("Filesystem traversal was incomplete.");
        }
    }
}
