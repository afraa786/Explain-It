package io.explainit.cli;

import io.explainit.scan.ProjectScanProjectResult;
import io.explainit.scan.ProjectScanResult;
import io.explainit.scan.ProjectScanStatus;
import io.explainit.scan.ProjectScanSummary;
import io.explainit.scan.ProjectScanProjectStatus;
import io.explainit.discovery.DiscoveryStatus;
import io.explainit.util.DependencySafety;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.HashSet;
import java.util.Locale;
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
        validate(metadata);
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
                "The latest scan cache is malformed or unreadable.",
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
        if (metadata.getSchemaVersion() != 1
            && metadata.getSchemaVersion() != LatestScanMetadata.SCHEMA_VERSION) {
            throw new CacheException(
                "The latest scan cache uses an unsupported schema version.",
                null
            );
        }
        LatestScanMetadata.Summary summary = metadata.getSummary();
        int succeeded = 0, partial = 0, failed = 0, skipped = 0, containers = 0;
        Set<String> paths = new HashSet<>();
        for (LatestScanMetadata.Project project : metadata.getProjects()) {
            if (project == null || project.getName().isBlank() || project.getRelativePath().isBlank()
                || !validRelativePath(project.getRelativePath())
                || !paths.add(pathIdentity(project.getRelativePath()))) {
                throw invalidCache();
            }

            switch (project.getStatus()) {
                case SUCCEEDED: succeeded++; break;
                case PARTIAL: partial++; break;
                case FAILED: failed++; break;
                case SKIPPED: skipped++; break;
                case CONTAINER: containers++; break;
                default: throw invalidCache();
            }
            if (metadata.getSchemaVersion() == LatestScanMetadata.SCHEMA_VERSION) {
                List<TechnologyEvidence> evidence = project.getTechnologyEvidence();
                boolean usable = project.getStatus() == ProjectScanProjectStatus.SUCCEEDED
                    || project.getStatus() == ProjectScanProjectStatus.PARTIAL;
                if (evidence == null || (!usable && !evidence.isEmpty())) throw invalidCache();
                if (evidence != null) {
                    for (TechnologyEvidence item : evidence) {
                        if (!validEvidence(item, project.getRelativePath())) throw invalidCache();
                    }
                }
            }
        }
        int total = metadata.getProjects().size();
        if (summary.getDiscoveredCount() != total || summary.getSucceededCount() != succeeded
            || summary.getPartialCount() != partial || summary.getFailedCount() != failed
            || summary.getSkippedCount() != skipped || summary.getContainerCount() < containers
            || summary.getContainerCount() > total || summary.getAnalyzableCount() < succeeded + partial + failed
            || summary.getAnalyzableCount() > total || metadata.getScanRootName().isBlank()
            || metadata.getScanStatus() == ProjectScanStatus.FAILED
            || metadata.getDiscoveryStatus() == DiscoveryStatus.FAILED
            || (metadata.getScanStatus() == ProjectScanStatus.COMPLETE
                && (metadata.getDiscoveryStatus() != DiscoveryStatus.COMPLETE
                    || partial + failed + skipped > 0))) {
            throw invalidCache();
        }
    }

    private boolean validRelativePath(String path) {
        String normalized = path.replace('\\', '/');
        if (".".equals(normalized)) return true;
        if (normalized.startsWith("/") || normalized.endsWith("/")
            || normalized.contains("//") || normalized.contains(":")
            || normalized.indexOf('\0') >= 0) return false;
        for (String part : normalized.split("/")) {
            if (part.equals(".") || part.equals("..")) return false;
        }
        return true;
    }

    private String pathIdentity(String path) {
        String identity = path.replace('\\', '/');
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows")
            ? identity.toLowerCase(Locale.ROOT) : identity;
    }

    private boolean validEvidence(TechnologyEvidence item, String path) {
        if (item == null || !path.equals(item.getProjectPath())
            || !Set.of("Languages", "Frameworks", "Build tools", "Libraries and dependencies",
                "Databases", "ORMs", "Data tools", "Security", "Infrastructure").contains(item.getCategory())
            || !Set.of("filename/extension inference", "inferred metadata", "dependency manifest",
                "configuration").contains(item.getSource())
            || !(TechnologyEvidence.SAFE_REASONS.contains(item.getExplanation())
                || Set.of("Language inferred from file extensions.",
                "Build tool inferred from project metadata.",
                "Dependency declaration collected from a manifest; exact file unavailable.",
                "Infrastructure configuration filename detected.",
                "Analyzer supplied no detailed evidence.",
                "Analyzer matched a dependency or package marker; declaration may not be verified.",
                "Analyzer matched configuration text; contents are not stored.",
                "Analyzer detected a configuration filename.",
                "Analyzer inferred this from a project file or directory.").contains(item.getExplanation()))) {
            return false;
        }
        String name = item.getName();
        return "Libraries and dependencies".equals(item.getCategory())
            ? DependencySafety.safeIdentifier(name)
            : name.matches("[A-Za-z0-9][A-Za-z0-9 .()+#/-]{0,100}")
                && (DependencySafety.safeDeclaration(name)
                    || Set.of("BCrypt (Password Hashing)", "BCryptjs (Password Hashing)").contains(name));
    }

    private CacheException invalidCache() {
        return new CacheException("The latest scan cache is inconsistent or contains invalid evidence.", null);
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
