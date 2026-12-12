package io.explainit.util;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

public final class FileTraversal {

    @FunctionalInterface
    public interface DirectoryStreamOpener {
        DirectoryStream<Path> open(Path directory) throws IOException;
    }

    private final FileTraversalPolicy policy;
    private final LongSupplier ticker;
    private final DirectoryStreamOpener directoryStreamOpener;

    public FileTraversal(FileTraversalPolicy policy) {
        this(policy, System::nanoTime, Files::newDirectoryStream);
    }

    public FileTraversal(FileTraversalPolicy policy, LongSupplier ticker) {
        this(policy, ticker, Files::newDirectoryStream);
    }

    public FileTraversal(
        FileTraversalPolicy policy,
        LongSupplier ticker,
        DirectoryStreamOpener directoryStreamOpener
    ) {
        if (policy == null || ticker == null || directoryStreamOpener == null) {
            throw new IllegalArgumentException("Traversal policy, ticker, and directory opener are required");
        }
        this.policy = policy;
        this.ticker = ticker;
        this.directoryStreamOpener = directoryStreamOpener;
    }

    public static FileTraversal defaults() {
        return new FileTraversal(FileTraversalPolicy.defaults());
    }

    public FileTraversalPolicy getPolicy() {
        return policy;
    }

    public FileScanResult scan(Path selectedRoot) throws IOException {
        return scan(selectedRoot, List.of());
    }

    public FileScanResult scan(Path selectedRoot, Collection<Path> excludedSubtrees) throws IOException {
        if (selectedRoot == null) {
            throw new IOException("Selected root directory is required.");
        }

        long startedAt = ticker.getAsLong();
        final Path root;
        try {
            Path normalizedSelectedRoot = selectedRoot.toAbsolutePath().normalize();
            if (Files.isSymbolicLink(normalizedSelectedRoot)) {
                throw new IOException("Selected root may not be a symbolic link.");
            }
            root = normalizedSelectedRoot.toRealPath();
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
                throw new NotDirectoryException("Selected root is not a directory.");
            }
        } catch (IOException e) {
            throw new IOException("Selected root is not an accessible directory.", e);
        } catch (SecurityException e) {
            throw new IOException("Selected root is not an accessible directory.", e);
        }

        Map<Path, Long> files = new HashMap<>();
        Set<Path> directories = new HashSet<>();
        Set<Path> sensitiveFiles = new HashSet<>();
        List<FileTraversalIssue> issues = new ArrayList<>();
        Set<Path> boundaries = normalizeBoundaries(root, excludedSubtrees);
        boolean partial = false;
        long totalSizeBytes = 0L;

        ArrayDeque<Node> pending = new ArrayDeque<>();
        pending.push(new Node(root, 0));
        boolean finished = false;

        while (!pending.isEmpty() && !finished) {
            Node node = pending.pop();
            if (expired(startedAt)) {
                addIssue(issues, root, node.path, FileTraversalIssue.Code.MAX_DURATION_REACHED,
                    "The maximum scan duration was reached.");
                partial = true;
                break;
            }
            if (directories.size() >= policy.getMaxDirectories()) {
                addIssue(issues, root, node.path, FileTraversalIssue.Code.MAX_DIRECTORIES_REACHED,
                    "The maximum directory count was reached.");
                partial = true;
                break;
            }
            directories.add(node.path);

            List<Path> childDirectories = new ArrayList<>();
            try (DirectoryStream<Path> entries = directoryStreamOpener.open(node.path)) {
                for (Path entry : entries) {
                    if (expired(startedAt)) {
                        addIssue(issues, root, entry, FileTraversalIssue.Code.MAX_DURATION_REACHED,
                            "The maximum scan duration was reached.");
                        partial = true;
                        finished = true;
                        break;
                    }

                    Path normalized = entry.toAbsolutePath().normalize();
                    if (!normalized.startsWith(root)) {
                        addIssue(issues, root, entry, FileTraversalIssue.Code.OUTSIDE_ROOT,
                            "Entry is outside the selected root.");
                        partial = true;
                        continue;
                    }
                    if (Files.isSymbolicLink(entry)) {
                        addIssue(issues, root, entry, FileTraversalIssue.Code.SYMBOLIC_LINK_SKIPPED,
                            "Symbolic links are not traversed.");
                        partial = true;
                        continue;
                    }

                    BasicFileAttributes attributes;
                    try {
                        attributes = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    } catch (IOException | SecurityException e) {
                        addIssue(issues, root, entry, FileTraversalIssue.Code.INVALID_ENTRY,
                            "Entry could not be inspected.");
                        partial = true;
                        continue;
                    }

                    if (attributes.isDirectory() && attributes.isOther()) {
                        addIssue(issues, root, entry, FileTraversalIssue.Code.SYMBOLIC_LINK_SKIPPED,
                            "Junctions are not traversed.");
                        partial = true;
                        continue;
                    }

                    Path relative = root.relativize(normalized);
                    if (attributes.isDirectory()) {
                        if (policy.isExcludedDirectory(relative) || isExcludedSubtree(normalized, boundaries)) {
                            continue;
                        }
                        int childDepth = node.depth + 1;
                        if (childDepth > policy.getMaxDepth()) {
                            addIssue(issues, root, entry, FileTraversalIssue.Code.MAX_DEPTH_REACHED,
                                "The maximum directory depth was reached.");
                            partial = true;
                            continue;
                        }
                        if (directories.size() + pending.size() + childDirectories.size()
                            >= policy.getMaxDirectories()) {
                            addIssue(issues, root, entry, FileTraversalIssue.Code.MAX_DIRECTORIES_REACHED,
                                "The maximum directory count was reached.");
                            partial = true;
                            finished = true;
                            break;
                        }
                        childDirectories.add(normalized);
                    } else if (attributes.isRegularFile()) {
                        if (files.size() >= policy.getMaxFiles()) {
                            addIssue(issues, root, entry, FileTraversalIssue.Code.MAX_FILES_REACHED,
                                "The maximum file count was reached.");
                            partial = true;
                            finished = true;
                            break;
                        }
                        files.put(normalized, attributes.size());
                        totalSizeBytes = saturatedAdd(totalSizeBytes, attributes.size());
                        if (policy.getSensitiveFilePolicy().isSensitive(relative)) {
                            sensitiveFiles.add(normalized);
                            addIssue(issues, root, entry, FileTraversalIssue.Code.SENSITIVE_FILE_SKIPPED,
                                "Sensitive file content is not accessed.");
                        }
                    }
                }
            } catch (IOException | SecurityException e) {
                addIssue(issues, root, node.path, FileTraversalIssue.Code.UNREADABLE_DIRECTORY,
                    "Directory could not be inspected.");
                partial = true;
            }

            childDirectories.sort(Comparator.comparing(path -> path.getFileName().toString()));
            for (int i = childDirectories.size() - 1; i >= 0; i--) {
                pending.push(new Node(childDirectories.get(i), node.depth + 1));
            }
        }

        if (!partial && expired(startedAt)) {
            addIssue(issues, root, root, FileTraversalIssue.Code.MAX_DURATION_REACHED,
                "The maximum scan duration was reached.");
            partial = true;
        }

        return new FileScanResult(
            root,
            policy,
            ticker,
            startedAt,
            files,
            directories,
            sensitiveFiles,
            issues,
            totalSizeBytes,
            partial
        );
    }

    public String relativePath(Path root, Path path) {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path normalizedPath = path.toAbsolutePath().normalize();
        if (!normalizedPath.startsWith(normalizedRoot)) {
            return "<outside-root>";
        }
        String value = normalizedRoot.relativize(normalizedPath).toString().replace('\\', '/');
        return value.isEmpty() ? "." : value;
    }

    private Set<Path> normalizeBoundaries(Path root, Collection<Path> boundaries) throws IOException {
        Set<Path> result = new HashSet<>();
        if (boundaries == null) {
            return result;
        }
        for (Path boundary : boundaries) {
            if (boundary == null) {
                continue;
            }
            Path normalized = boundary.isAbsolute()
                ? boundary.toAbsolutePath().normalize()
                : root.resolve(boundary).toAbsolutePath().normalize();
            if (!normalized.startsWith(root)) {
                throw new IOException("Excluded project boundary is outside the selected root.");
            }
            result.add(normalized);
        }
        return result;
    }

    private boolean isExcludedSubtree(Path path, Set<Path> boundaries) {
        for (Path boundary : boundaries) {
            if (path.startsWith(boundary)) {
                return true;
            }
        }
        return false;
    }

    private boolean expired(long startedAt) {
        return Thread.currentThread().isInterrupted()
            || ticker.getAsLong() - startedAt >= policy.getMaxDuration().toNanos();
    }

    private void addIssue(
        List<FileTraversalIssue> issues,
        Path root,
        Path path,
        FileTraversalIssue.Code code,
        String message
    ) {
        String relative = relativePath(root, path);
        boolean duplicate = issues.stream().anyMatch(issue ->
            issue.getCode() == code && issue.getRelativePath().equals(relative));
        if (!duplicate) {
            issues.add(new FileTraversalIssue(relative, code, message));
        }
    }

    private long saturatedAdd(long first, long second) {
        if (Long.MAX_VALUE - first < second) {
            return Long.MAX_VALUE;
        }
        return first + second;
    }

    private static final class Node {
        private final Path path;
        private final int depth;

        private Node(Path path, int depth) {
            this.path = path;
            this.depth = depth;
        }
    }
}
