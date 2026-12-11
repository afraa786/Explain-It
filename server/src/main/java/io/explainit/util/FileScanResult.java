package io.explainit.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

public final class FileScanResult {

    private final Path root;
    private final FileTraversalPolicy policy;
    private final LongSupplier ticker;
    private final long startedAtNanos;
    private final Map<Path, Long> files;
    private final Set<Path> directories;
    private final Set<Path> sensitiveFiles;
    private final List<FileTraversalIssue> issues;
    private final Map<Path, Optional<String>> textCache = new HashMap<>();
    private final long totalSizeBytes;
    private long cumulativeTextBytes;
    private boolean partial;

    FileScanResult(
        Path root,
        FileTraversalPolicy policy,
        LongSupplier ticker,
        long startedAtNanos,
        Map<Path, Long> files,
        Set<Path> directories,
        Set<Path> sensitiveFiles,
        List<FileTraversalIssue> issues,
        long totalSizeBytes,
        boolean partial
    ) {
        this.root = root;
        this.policy = policy;
        this.ticker = ticker;
        this.startedAtNanos = startedAtNanos;
        this.files = new HashMap<>(files);
        this.directories = new HashSet<>(directories);
        this.sensitiveFiles = new HashSet<>(sensitiveFiles);
        this.issues = new ArrayList<>(issues);
        this.totalSizeBytes = totalSizeBytes;
        this.partial = partial;
    }

    public Path getRoot() {
        return root;
    }

    public synchronized List<Path> getFiles() {
        List<Path> result = new ArrayList<>(files.keySet());
        result.sort(Comparator.comparing(this::relativePath));
        return Collections.unmodifiableList(result);
    }

    public synchronized List<Path> getDirectories() {
        List<Path> result = new ArrayList<>(directories);
        result.sort(Comparator.comparing(this::relativePath));
        return Collections.unmodifiableList(result);
    }

    public synchronized List<FileTraversalIssue> getIssues() {
        return Collections.unmodifiableList(new ArrayList<>(issues));
    }

    public synchronized boolean isPartial() {
        return partial;
    }

    public synchronized long getFilesVisited() {
        return files.size();
    }

    public synchronized long getFileSize(Path filePath) {
        Path normalized = filePath.toAbsolutePath().normalize();
        return files.getOrDefault(normalized, 0L);
    }

    public synchronized long getDirectoriesVisited() {
        return directories.size();
    }

    public long getTotalSizeBytes() {
        return totalSizeBytes;
    }

    public synchronized long getCumulativeTextBytesRead() {
        return cumulativeTextBytes;
    }

    public String relativePath(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) {
            return "<outside-root>";
        }
        Path relative = root.relativize(normalized);
        return relative.toString().isEmpty()
            ? "."
            : relative.toString().replace('\\', '/');
    }

    public synchronized Optional<Path> findFile(String filename) {
        return getFiles().stream()
            .filter(path -> path.getFileName().toString().equalsIgnoreCase(filename))
            .findFirst();
    }

    public synchronized Optional<Path> findDirectory(String directoryName) {
        return getDirectories().stream()
            .filter(path -> path.getFileName() != null
                && path.getFileName().toString().equalsIgnoreCase(directoryName))
            .findFirst();
    }

    public synchronized List<Path> findFilesByExtension(String extension) {
        String normalizedExtension = extension.toLowerCase(Locale.ROOT);
        List<Path> result = new ArrayList<>();
        for (Path path : getFiles()) {
            String filename = path.getFileName().toString().toLowerCase(Locale.ROOT);
            if (filename.endsWith("." + normalizedExtension)) {
                result.add(path);
            }
        }
        return Collections.unmodifiableList(result);
    }

    public synchronized Set<String> getAllFileExtensions() {
        Set<String> extensions = new HashSet<>();
        for (Path path : files.keySet()) {
            String filename = path.getFileName().toString();
            int dotIndex = filename.lastIndexOf('.');
            if (dotIndex > 0) {
                extensions.add(filename.substring(dotIndex + 1).toLowerCase(Locale.ROOT));
            }
        }
        return Collections.unmodifiableSet(extensions);
    }

    public synchronized boolean fileExists(String filename) {
        return findFile(filename).isPresent();
    }

    public synchronized boolean isSensitiveFile(Path filePath) {
        Path normalized = filePath.toAbsolutePath().normalize();
        return sensitiveFiles.contains(normalized);
    }

    public synchronized boolean directoryExists(String relativeDirectory) {
        Path normalized = root.resolve(relativeDirectory).toAbsolutePath().normalize();
        return normalized.startsWith(root) && directories.contains(normalized);
    }

    public synchronized long countFilesByExtension(String extension) {
        return findFilesByExtension(extension).size();
    }

    public synchronized long countAllFiles() {
        return files.size();
    }

    public synchronized long countDirectories() {
        return directories.size();
    }

    public synchronized Optional<String> readTextFile(Path filePath) {
        Path normalized = filePath.toAbsolutePath().normalize();
        Optional<String> cached = textCache.get(normalized);
        if (cached != null) {
            return cached;
        }
        if (!normalized.startsWith(root) || !files.containsKey(normalized)) {
            addIssue(normalized, FileTraversalIssue.Code.OUTSIDE_ROOT, "File is outside the scanned project scope.", true);
            return Optional.empty();
        }
        if (sensitiveFiles.contains(normalized)) {
            return Optional.empty();
        }
        if (isOverDuration()) {
            addLimitIssue(normalized, FileTraversalIssue.Code.MAX_DURATION_REACHED,
                "The maximum scan duration was reached.");
            return Optional.empty();
        }

        long recordedSize = files.get(normalized);
        if (recordedSize > policy.getMaxTextFileBytes()) {
            addLimitIssue(normalized, FileTraversalIssue.Code.MAX_TEXT_FILE_SIZE_EXCEEDED,
                "Text file exceeds the configured size limit.");
            textCache.put(normalized, Optional.empty());
            return Optional.empty();
        }
        if (recordedSize > policy.getMaxCumulativeTextBytes() - cumulativeTextBytes) {
            addLimitIssue(normalized, FileTraversalIssue.Code.MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED,
                "The cumulative text-read limit was reached.");
            textCache.put(normalized, Optional.empty());
            return Optional.empty();
        }

        try {
            Path realPath = normalized.toRealPath();
            if (!realPath.startsWith(root) || !realPath.equals(normalized)) {
                addIssue(normalized, FileTraversalIssue.Code.OUTSIDE_ROOT,
                    "File is outside the scanned project scope.", true);
                return Optional.empty();
            }
            if (java.nio.file.Files.isSymbolicLink(normalized)) {
                addIssue(normalized, FileTraversalIssue.Code.SYMBOLIC_LINK_SKIPPED,
                    "Symbolic links are not read.", true);
                return Optional.empty();
            }

            BasicFileAttributes currentAttributes = java.nio.file.Files.readAttributes(
                normalized,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            long currentSize = currentAttributes.size();
            if (currentSize > policy.getMaxTextFileBytes()) {
                addLimitIssue(normalized, FileTraversalIssue.Code.MAX_TEXT_FILE_SIZE_EXCEEDED,
                    "Text file exceeds the configured size limit.");
                textCache.put(normalized, Optional.empty());
                return Optional.empty();
            }
            if (currentSize > policy.getMaxCumulativeTextBytes() - cumulativeTextBytes) {
                addLimitIssue(normalized, FileTraversalIssue.Code.MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED,
                    "The cumulative text-read limit was reached.");
                textCache.put(normalized, Optional.empty());
                return Optional.empty();
            }

            byte[] content;
            try (FileChannel channel = FileChannel.open(
                normalized,
                StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS
            )) {
                ByteArrayOutputStream output = new ByteArrayOutputStream((int) Math.min(currentSize, 8192L));
                ByteBuffer buffer = ByteBuffer.allocate(8192);
                long bytesRead = 0;
                long allowedBytes = Math.min(
                    policy.getMaxTextFileBytes(),
                    policy.getMaxCumulativeTextBytes() - cumulativeTextBytes
                );
                while (channel.read(buffer) >= 0) {
                    if (isOverDuration()) {
                        addLimitIssue(normalized, FileTraversalIssue.Code.MAX_DURATION_REACHED,
                            "The maximum scan duration was reached.");
                        return Optional.empty();
                    }
                    buffer.flip();
                    int count = buffer.remaining();
                    if (bytesRead + count > allowedBytes) {
                        addLimitIssue(normalized,
                            allowedBytes == policy.getMaxTextFileBytes()
                                ? FileTraversalIssue.Code.MAX_TEXT_FILE_SIZE_EXCEEDED
                                : FileTraversalIssue.Code.MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED,
                            "Text read limit was reached.");
                        return Optional.empty();
                    }
                    byte[] chunk = new byte[count];
                    buffer.get(chunk);
                    output.write(chunk);
                    bytesRead += count;
                    buffer.clear();
                    if (count == 0) {
                        break;
                    }
                }
                content = output.toByteArray();
            }
            if (isOverDuration()) {
                addLimitIssue(normalized, FileTraversalIssue.Code.MAX_DURATION_REACHED,
                    "The maximum scan duration was reached.");
                return Optional.empty();
            }

            String text;
            try {
                text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content))
                    .toString();
            } catch (CharacterCodingException e) {
                addIssue(normalized, FileTraversalIssue.Code.UNREADABLE_FILE,
                    "File could not be decoded as UTF-8 text.", true);
                textCache.put(normalized, Optional.empty());
                return Optional.empty();
            }
            cumulativeTextBytes += content.length;
            Optional<String> result = Optional.of(text);
            textCache.put(normalized, result);
            return result;
        } catch (IOException | SecurityException e) {
            addIssue(normalized, FileTraversalIssue.Code.UNREADABLE_FILE,
                "File could not be read.", true);
            textCache.put(normalized, Optional.empty());
            return Optional.empty();
        }
    }

    public synchronized void addIssue(
        Path path,
        FileTraversalIssue.Code code,
        String message,
        boolean marksPartial
    ) {
        String relative = relativePath(path);
        boolean duplicate = issues.stream().anyMatch(issue ->
            issue.getCode() == code && issue.getRelativePath().equals(relative));
        if (!duplicate) {
            issues.add(new FileTraversalIssue(relative, code, message));
        }
        if (marksPartial) {
            partial = true;
        }
    }

    private void addLimitIssue(Path path, FileTraversalIssue.Code code, String message) {
        addIssue(path, code, message, true);
    }

    private boolean isOverDuration() {
        long elapsed = ticker.getAsLong() - startedAtNanos;
        return elapsed >= policy.getMaxDuration().toNanos();
    }
}
