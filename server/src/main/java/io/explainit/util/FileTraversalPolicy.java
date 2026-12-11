package io.explainit.util;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class FileTraversalPolicy {

    public static final long MEBIBYTE = 1024L * 1024L;

    private final int maxDepth;
    private final long maxDirectories;
    private final long maxFiles;
    private final long maxTextFileBytes;
    private final long maxCumulativeTextBytes;
    private final Duration maxDuration;
    private final Set<String> excludedDirectoryNames;
    private final Set<String> excludedRelativePaths;
    private final SensitiveFilePolicy sensitiveFilePolicy;

    private FileTraversalPolicy(Builder builder) {
        if (builder.maxDepth < 0 || builder.maxDirectories < 1 || builder.maxFiles < 1
            || builder.maxTextFileBytes < 1 || builder.maxCumulativeTextBytes < 1
            || builder.maxDuration == null || builder.maxDuration.isZero()
            || builder.maxDuration.isNegative()) {
            throw new IllegalArgumentException("Traversal limits must be positive (depth may be zero)");
        }
        this.maxDepth = builder.maxDepth;
        this.maxDirectories = builder.maxDirectories;
        this.maxFiles = builder.maxFiles;
        this.maxTextFileBytes = builder.maxTextFileBytes;
        this.maxCumulativeTextBytes = builder.maxCumulativeTextBytes;
        this.maxDuration = builder.maxDuration;
        this.excludedDirectoryNames = immutableLowercase(builder.excludedDirectoryNames);
        this.excludedRelativePaths = immutableLowercase(builder.excludedRelativePaths);
        this.sensitiveFilePolicy = builder.sensitiveFilePolicy;
    }

    public static FileTraversalPolicy defaults() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public int getMaxDepth() {
        return maxDepth;
    }

    public long getMaxDirectories() {
        return maxDirectories;
    }

    public long getMaxFiles() {
        return maxFiles;
    }

    public long getMaxTextFileBytes() {
        return maxTextFileBytes;
    }

    public long getMaxCumulativeTextBytes() {
        return maxCumulativeTextBytes;
    }

    public Duration getMaxDuration() {
        return maxDuration;
    }

    public SensitiveFilePolicy getSensitiveFilePolicy() {
        return sensitiveFilePolicy;
    }

    boolean isExcludedDirectory(Path relativePath) {
        Path current = relativePath;
        while (current != null) {
            String name = current.getFileName() == null
                ? ""
                : current.getFileName().toString().toLowerCase(Locale.ROOT);
            if (".explainit".equals(name) || excludedDirectoryNames.contains(name)) {
                return true;
            }
            current = current.getParent();
        }

        String normalized = normalize(relativePath);
        for (String excludedPath : excludedRelativePaths) {
            if (normalized.equals(excludedPath) || normalized.startsWith(excludedPath + "/")) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(Path path) {
        return path.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
    }

    private static Set<String> immutableLowercase(Set<String> values) {
        Set<String> normalized = new HashSet<>();
        for (String value : values) {
            normalized.add(value.replace('\\', '/').toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableSet(normalized);
    }

    public static final class Builder {
        private int maxDepth = 32;
        private long maxDirectories = 100_000;
        private long maxFiles = 250_000;
        private long maxTextFileBytes = 5 * MEBIBYTE;
        private long maxCumulativeTextBytes = 512 * MEBIBYTE;
        private Duration maxDuration = Duration.ofMinutes(10);
        private Set<String> excludedDirectoryNames = defaultExcludedDirectoryNames();
        private Set<String> excludedRelativePaths = defaultExcludedRelativePaths();
        private SensitiveFilePolicy sensitiveFilePolicy = new SensitiveFilePolicy();

        public Builder maxDepth(int value) {
            this.maxDepth = value;
            return this;
        }

        public Builder maxDirectories(long value) {
            this.maxDirectories = value;
            return this;
        }

        public Builder maxFiles(long value) {
            this.maxFiles = value;
            return this;
        }

        public Builder maxTextFileBytes(long value) {
            this.maxTextFileBytes = value;
            return this;
        }

        public Builder maxCumulativeTextBytes(long value) {
            this.maxCumulativeTextBytes = value;
            return this;
        }

        public Builder maxDuration(Duration value) {
            this.maxDuration = value;
            return this;
        }

        public Builder excludedDirectoryNames(Set<String> value) {
            this.excludedDirectoryNames = new HashSet<>(value);
            return this;
        }

        public Builder excludedRelativePaths(Set<String> value) {
            this.excludedRelativePaths = new HashSet<>(value);
            return this;
        }

        public Builder sensitiveFilePolicy(SensitiveFilePolicy value) {
            this.sensitiveFilePolicy = value;
            return this;
        }

        public FileTraversalPolicy build() {
            if (sensitiveFilePolicy == null) {
                throw new IllegalArgumentException("Sensitive file policy is required");
            }
            return new FileTraversalPolicy(this);
        }

        private static Set<String> defaultExcludedDirectoryNames() {
            Set<String> names = new HashSet<>();
            Collections.addAll(names,
                ".git", ".idea", "node_modules", "target", "build", "dist", "out",
                ".gradle", ".venv", "venv", "pycache", "__pycache__", ".pytest_cache",
                ".mypy_cache", ".ruff_cache", ".tox", ".next", ".nuxt", "coverage",
                "vendor", ".cache", "cache", "tmp", "temp", "bower_components", "pods",
                ".terraform", "bin", "obj", ".maven", ".m2");
            return names;
        }

        private static Set<String> defaultExcludedRelativePaths() {
            Set<String> paths = new HashSet<>();
            Collections.addAll(paths,
                ".mvn/wrapper",
                "generated",
                "generated-sources",
                "gen",
                ".vscode/workspacestorage",
                ".vscode/globalstorage",
                ".vscode/extensions",
                ".vscode/cachedextensions");
            return paths;
        }
    }
}
