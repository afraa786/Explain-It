package io.explainit.cli;

import io.explainit.scan.ProjectScanProjectResult;
import io.explainit.scan.ProjectScanResult;
import io.explainit.scan.ProjectScanStatus;
import io.explainit.scan.ProjectScanSummary;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.ObjectMapper;

final class ScanCacheService {

    static final String CACHE_FILE_NAME = "latest-scan.json";

    private final Path cacheDirectory;
    private final Path cacheFile;
    private final ObjectMapper objectMapper;

    ScanCacheService() {
        this(PathsUnderHome.explainItDirectory());
    }

    ScanCacheService(Path cacheDirectory) {
        this(cacheDirectory, new ObjectMapper());
    }

    ScanCacheService(Path cacheDirectory, ObjectMapper objectMapper) {
        if (cacheDirectory == null || objectMapper == null) {
            throw new IllegalArgumentException(
                "Cache directory and ObjectMapper are required."
            );
        }
        this.cacheDirectory = cacheDirectory.toAbsolutePath().normalize();
        this.cacheFile = this.cacheDirectory.resolve(CACHE_FILE_NAME);
        this.objectMapper = objectMapper;
    }

    void save(ProjectScanResult result) throws CacheException {
        if (result == null
            || result.getStatus() == ProjectScanStatus.FAILED) {
            throw new IllegalArgumentException(
                "Only successful or partial scan results can be cached."
            );
        }
        LatestScanMetadata metadata = metadata(result);
        try {
            Files.createDirectories(cacheDirectory);
            Path temporary = Files.createTempFile(
                cacheDirectory,
                "latest-scan-",
                ".tmp"
            );
            try {
                objectMapper.writeValue(temporary.toFile(), metadata);
                try {
                    Files.move(
                        temporary,
                        cacheFile,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    );
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(
                        temporary,
                        cacheFile,
                        StandardCopyOption.REPLACE_EXISTING
                    );
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException | RuntimeException e) {
            throw new CacheException("The latest scan cache could not be written.", e);
        }
    }

    Optional<LatestScanMetadata> load() throws CacheException {
        try {
            if (!Files.exists(cacheFile)) {
                return Optional.empty();
            }
            LatestScanMetadata metadata = objectMapper.readValue(
                cacheFile.toFile(),
                LatestScanMetadata.class
            );
            validate(metadata);
            return Optional.of(metadata);
        } catch (RuntimeException e) {
            throw new CacheException(
                "The latest scan cache is malformed or unreadable: "
                    + e.getMessage(),
                e
            );
        }
    }

    Path getCacheFile() {
        return cacheFile;
    }

    private LatestScanMetadata metadata(ProjectScanResult result) {
        ProjectScanSummary sourceSummary = result.getSummary();
        LatestScanMetadata.Summary summary = new LatestScanMetadata.Summary(
            sourceSummary.getDiscoveredCount(),
            sourceSummary.getAnalyzableCount(),
            sourceSummary.getSucceededCount(),
            sourceSummary.getPartialCount(),
            sourceSummary.getFailedCount(),
            sourceSummary.getSkippedCount(),
            sourceSummary.getContainerCount()
        );
        List<LatestScanMetadata.Project> projects = new ArrayList<>();
        for (ProjectScanProjectResult project : result.getProjects()) {
            projects.add(new LatestScanMetadata.Project(
                project.getName(),
                project.getRelativePath(),
                project.getStatus(),
                TechnologyProfile.evidenceFor(project)
            ));
        }
        return new LatestScanMetadata(
            LatestScanMetadata.SCHEMA_VERSION,
            result.getStatus(),
            result.getDiscoveryStatus(),
            result.getScanRootName(),
            result.getScanRootIdentity(),
            summary,
            projects
        );
    }

    private void validate(LatestScanMetadata metadata) throws CacheException {
        if (metadata == null) {
            throw new CacheException("The latest scan cache is empty or malformed.", null);
        }
        if (metadata.getSchemaVersion() != LatestScanMetadata.SCHEMA_VERSION) {
            throw new CacheException(
                "The latest scan cache uses an unsupported schema version.",
                null
            );
        }
    }

    static final class CacheException extends Exception {
        CacheException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final class PathsUnderHome {
        private PathsUnderHome() {
        }

        private static Path explainItDirectory() {
            return java.nio.file.Paths.get(
                System.getProperty("user.home"),
                ".explainit"
            );
        }
    }
}
