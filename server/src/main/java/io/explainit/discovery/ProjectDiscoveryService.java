package io.explainit.discovery;

import io.explainit.util.FileScanResult;
import io.explainit.util.FileTraversal;
import io.explainit.util.FileTraversalIssue;
import io.explainit.util.FileTraversalPolicy;
import io.explainit.util.ProjectAnalysisContext;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Discovers project and workspace boundaries from one bounded filesystem inventory.
 */
public final class ProjectDiscoveryService {

    private static final Set<String> SOURCE_EXTENSIONS = Set.of(
        "java", "kt", "kts", "scala", "groovy", "js", "jsx", "ts", "tsx", "mjs", "cjs",
        "py", "go", "rs", "rb", "php", "cs", "fs", "ex", "exs", "dart", "c", "cc",
        "cpp", "h", "hpp", "swift"
    );
    private static final Set<ProjectMarker.Type> PROJECT_MANIFESTS = Set.of(
        ProjectMarker.Type.POM_XML,
        ProjectMarker.Type.GRADLE_BUILD,
        ProjectMarker.Type.PACKAGE_JSON,
        ProjectMarker.Type.PYPROJECT_TOML,
        ProjectMarker.Type.SETUP_PY,
        ProjectMarker.Type.SETUP_CFG,
        ProjectMarker.Type.PIPFILE,
        ProjectMarker.Type.CARGO_TOML,
        ProjectMarker.Type.GO_MOD,
        ProjectMarker.Type.GEMFILE,
        ProjectMarker.Type.COMPOSER_JSON,
        ProjectMarker.Type.CSHARP_PROJECT,
        ProjectMarker.Type.MIX_EXS,
        ProjectMarker.Type.PUBSPEC_YAML
    );
    private static final Pattern UNSUPPORTED_GLOB_CHARS = Pattern.compile("[\\[\\]{}]");

    private final FileTraversal traversal;

    public ProjectDiscoveryService() {
        this(FileTraversal.defaults());
    }

    public ProjectDiscoveryService(FileTraversalPolicy policy) {
        this(new FileTraversal(policy));
    }

    public ProjectDiscoveryService(FileTraversal traversal) {
        if (traversal == null) {
            throw new IllegalArgumentException("File traversal is required.");
        }
        this.traversal = traversal;
    }

    public FileTraversalPolicy getTraversalPolicy() {
        return traversal.getPolicy();
    }

    public ProjectDiscoveryResult discover(Path selectedRoot) {
        IssueCollector issues = new IssueCollector();
        if (selectedRoot == null) {
            issues.add(
                ProjectDiscoveryIssue.Code.INVALID_SCAN_ROOT,
                ProjectDiscoveryIssue.Severity.ERROR,
                ".",
                "A scan root directory is required.",
                false,
                null,
                null
            );
            return failedResult(null, null, issues);
        }

        final ProjectAnalysisContext context;
        try {
            context = ProjectAnalysisContext.fromScanResult(traversal.scan(selectedRoot));
        } catch (IOException | SecurityException e) {
            ProjectDiscoveryIssue.Code code = rootFailureCode(e);
            String message = code == ProjectDiscoveryIssue.Code.SYMBOLIC_LINK_SKIPPED
                ? "The selected scan root is a symbolic link and was not traversed."
                : (code == ProjectDiscoveryIssue.Code.UNREADABLE_DIRECTORY
                    ? "The selected scan root is not readable."
                    : (code == ProjectDiscoveryIssue.Code.CANONICALIZATION_FAILED
                        ? "The selected scan root could not be canonicalized safely."
                        : "Selected scan root is missing or is not a directory."));
            issues.add(
                code,
                ProjectDiscoveryIssue.Severity.ERROR,
                ".",
                message,
                false,
                null,
                null
            );
            return failedResult(safeRootName(selectedRoot), null, issues);
        }

        FileScanResult scan = context.getScanResult();
        Path root = scan.getRoot();
        String rootName = safeRootName(root);
        String rootIdentity;
        try {
            rootIdentity = digest(normalizedIdentity(root.toString()));
        } catch (NoSuchAlgorithmException e) {
            issues.add(
                ProjectDiscoveryIssue.Code.PATH_IDENTITY_FAILED,
                ProjectDiscoveryIssue.Severity.ERROR,
                ".",
                "A stable identity for the scan root could not be created.",
                false,
                null,
                null
            );
            return new ProjectDiscoveryResult(
                DiscoveryStatus.FAILED, rootName, null,
                scan.getDirectoriesVisited(), scan.getFilesVisited(),
                List.of(), List.of(), issues.values()
            );
        }

        Map<Path, CandidateBuilder> builders = new LinkedHashMap<>();
        collectCandidates(scan, root, rootIdentity, builders, issues);
        attachSupportingMarkers(scan, root, builders);
        readProjectManifests(scan, root, builders, issues);
        addSourceBackedRootCandidate(scan, root, rootIdentity, builders, issues);

        List<String> directoryPaths = relativeDirectories(scan, root);
        Map<String, CandidateBuilder> buildersByRelativePath = new HashMap<>();
        for (CandidateBuilder builder : builders.values()) {
            buildersByRelativePath.put(builder.relativePath, builder);
        }
        resolveWorkspaceDeclarations(
            builders.values(),
            buildersByRelativePath,
            directoryPaths,
            root,
            issues
        );

        inferParents(builders.values(), issues);
        List<CandidateBuilder> orderedBuilders = new ArrayList<>(builders.values());
        orderedBuilders.sort(Comparator.comparingInt(
            (CandidateBuilder builder) -> pathDepth(builder.relativePath)
        ).thenComparing(builder -> builder.relativePath));
        Map<CandidateBuilder, Path> ownedSourceFiles = findOwnedSourceFiles(
            scan, root, buildersByRelativePath
        );

        for (CandidateBuilder builder : orderedBuilders) {
            inspectCandidate(builder, ownedSourceFiles.get(builder), root, issues);
        }

        List<CandidateBuilder> syntheticContainers = addSyntheticMonorepoIfNeeded(
            orderedBuilders, root, rootIdentity, issues
        );
        orderedBuilders.addAll(syntheticContainers);
        orderedBuilders.sort(Comparator.comparing(builder -> builder.relativePath));

        Map<String, CandidateBuilder> finalBuildersByPath = new HashMap<>();
        for (CandidateBuilder builder : orderedBuilders) {
            finalBuildersByPath.put(builder.relativePath, builder);
        }
        translateTraversalIssues(scan, finalBuildersByPath, issues);
        if (scan.isPartial()) {
            for (CandidateBuilder builder : orderedBuilders) {
                builder.partial = true;
            }
        }

        Map<CandidateBuilder, List<CandidateBuilder>> children = collectChildren(orderedBuilders);
        Map<CandidateBuilder, List<String>> ownershipBoundaries = ownershipBoundaries(
            orderedBuilders, children, root, issues
        );

        List<ProjectCandidate> candidates = new ArrayList<>();
        List<DiscoveredProject> projects = new ArrayList<>();
        for (CandidateBuilder builder : orderedBuilders) {
            if (!builder.synthetic) {
                candidates.add(toCandidate(builder));
            }
            projects.add(toDiscoveredProject(
                builder,
                children.getOrDefault(builder, Collections.emptyList()),
                ownershipBoundaries.getOrDefault(builder, Collections.emptyList())
            ));
        }
        candidates.sort(Comparator.comparing(ProjectCandidate::getRelativePath));
        projects.sort(Comparator.comparing(DiscoveredProject::getRelativePath));

        DiscoveryStatus status = issues.hasFatal()
            ? DiscoveryStatus.FAILED
            : (scan.isPartial() || issues.hasWarnings() ? DiscoveryStatus.PARTIAL : DiscoveryStatus.COMPLETE);
        return new ProjectDiscoveryResult(
            status,
            rootName,
            "sha256:" + rootIdentity,
            scan.getDirectoriesVisited(),
            scan.getFilesVisited(),
            candidates,
            projects,
            issues.values()
        );
    }

    private void collectCandidates(
        FileScanResult scan,
        Path root,
        String rootIdentity,
        Map<Path, CandidateBuilder> builders,
        IssueCollector issues
    ) {
        Set<Path> seen = new HashSet<>();
        for (Path file : scan.getFiles()) {
            MarkerDescriptor descriptor = markerFor(file.getFileName().toString());
            if (descriptor == null || descriptor.strength != ProjectMarker.Strength.STRONG) {
                continue;
            }
            Path directory = file.getParent();
            if (directory == null || !directory.startsWith(root)) {
                issues.add(
                    ProjectDiscoveryIssue.Code.PATH_OUTSIDE_ROOT,
                    ProjectDiscoveryIssue.Severity.WARNING,
                    "<outside-root>",
                    "A project marker was outside the selected scan root and was ignored.",
                    true,
                    null,
                    null
                );
                continue;
            }
            CandidateBuilder builder = builders.computeIfAbsent(directory, path -> {
                String relative = relativePath(root, path);
                try {
                    return new CandidateBuilder(
                        stableProjectId(rootIdentity, relative),
                        relative,
                        directoryName(path, root),
                        "sha256:" + digest(root.resolve(relativePath(root, path)).normalize().toString())
                    );
                } catch (NoSuchAlgorithmException e) {
                    issues.add(
                        ProjectDiscoveryIssue.Code.PATH_IDENTITY_FAILED,
                        ProjectDiscoveryIssue.Severity.ERROR,
                        relative,
                        "A stable project identity could not be created.",
                        false,
                        null,
                        null
                    );
                    return null;
                }
            });
            if (builder == null) {
                continue;
            }
            if (!seen.add(file)) {
                builder.partial = true;
                issues.add(
                    ProjectDiscoveryIssue.Code.DUPLICATE_CANDIDATE,
                    ProjectDiscoveryIssue.Severity.WARNING,
                    builder.relativePath,
                    "The same project marker was encountered more than once and was deduplicated.",
                    true,
                    builder.id,
                    builder
                );
                continue;
            }
            builder.addMarker(file, descriptor, root);
        }
    }

    private void attachSupportingMarkers(
        FileScanResult scan,
        Path root,
        Map<Path, CandidateBuilder> builders
    ) {
        for (Path file : scan.getFiles()) {
            MarkerDescriptor descriptor = markerFor(file.getFileName().toString());
            if (descriptor == null || descriptor.strength != ProjectMarker.Strength.SUPPORTING) {
                continue;
            }
            CandidateBuilder builder = builders.get(file.getParent());
            if (builder != null) {
                builder.addMarker(file, descriptor, root);
            }
        }
    }

    private void readProjectManifests(
        FileScanResult scan,
        Path root,
        Map<Path, CandidateBuilder> builders,
        IssueCollector issues
    ) {
        List<CandidateBuilder> ordered = new ArrayList<>(builders.values());
        ordered.sort(Comparator.comparing(builder -> builder.relativePath));
        for (CandidateBuilder builder : ordered) {
            for (Map.Entry<ProjectMarker.Type, List<Path>> markerEntry : builder.markerFiles.entrySet()) {
                ProjectMarker.Type type = markerEntry.getKey();
                for (Path manifestPath : markerEntry.getValue()) {
                    Optional<String> contents = scan.readTextFile(manifestPath);
                    if (!contents.isPresent()) {
                        builder.partial = true;
                        issues.add(
                            ProjectDiscoveryIssue.Code.UNREADABLE_MANIFEST,
                            ProjectDiscoveryIssue.Severity.WARNING,
                            relativePath(root, manifestPath),
                            "Project manifest could not be read within the traversal policy.",
                            true,
                            builder.id,
                            builder
                        );
                        continue;
                    }
                    try {
                        WorkspaceManifestReader.ManifestData data =
                            WorkspaceManifestReader.read(type, contents.get());
                        if (data.isWorkspaceDeclared()) {
                            builder.workspaceDeclared = true;
                        }
                        if (type == ProjectMarker.Type.POM_XML
                            && "pom".equalsIgnoreCase(data.getPackaging())) {
                            builder.packagingPom = true;
                        }
                        for (WorkspaceManifestReader.WorkspacePattern pattern : data.getWorkspacePatterns()) {
                            addWorkspacePattern(builder, pattern, manifestPath, root, issues);
                        }
                    } catch (WorkspaceManifestReader.ManifestException e) {
                        builder.manifestMalformed = true;
                        builder.partial = true;
                        issues.add(
                            ProjectDiscoveryIssue.Code.MALFORMED_MANIFEST,
                            ProjectDiscoveryIssue.Severity.WARNING,
                            relativePath(root, manifestPath),
                            e.getMessage(),
                            true,
                            builder.id,
                            builder
                        );
                    }
                }
            }
        }
    }

    private void addSourceBackedRootCandidate(
        FileScanResult scan,
        Path root,
        String rootIdentity,
        Map<Path, CandidateBuilder> builders,
        IssueCollector issues
    ) {
        if (builders.isEmpty() || builders.containsKey(root)) {
            return;
        }
        Map<String, CandidateBuilder> indexed = new HashMap<>();
        for (CandidateBuilder candidate : builders.values()) {
            indexed.put(candidate.relativePath, candidate);
        }
        Path ownedSource = null;
        for (Path file : scan.getFiles()) {
            if (!isSourceFile(file)) continue;
            CandidateBuilder existingOwner = nearestCandidate(
                relativePath(root, file.getParent()),
                indexed
            );
            if (existingOwner == null) {
                ownedSource = file;
                break;
            }
        }
        if (ownedSource == null) {
            return;
        }
        try {
            CandidateBuilder rootCandidate = new CandidateBuilder(
                stableProjectId(rootIdentity, "."),
                ".",
                directoryName(root, root),
                "sha256:" + digest(root.toString())
            );
            rootCandidate.directory = root;
            builders.put(root, rootCandidate);
        } catch (NoSuchAlgorithmException e) {
            issues.add(
                ProjectDiscoveryIssue.Code.PATH_IDENTITY_FAILED,
                ProjectDiscoveryIssue.Severity.ERROR,
                ".",
                "A stable identity for the source-backed project could not be created.",
                false,
                null,
                null
            );
        }
    }

    private void addWorkspacePattern(
        CandidateBuilder builder,
        WorkspaceManifestReader.WorkspacePattern pattern,
        Path manifestPath,
        Path root,
        IssueCollector issues
    ) {
        if (!pattern.isSupported()) {
            builder.partial = true;
            issues.add(
                ProjectDiscoveryIssue.Code.UNSUPPORTED_WORKSPACE_PATTERN,
                ProjectDiscoveryIssue.Severity.WARNING,
                relativePath(root, manifestPath),
                pattern.getUnsupportedReason() == null
                    ? "Workspace declaration uses an unsupported pattern."
                    : pattern.getUnsupportedReason(),
                true,
                builder.id,
                builder
            );
            return;
        }
        String normalized = normalizeWorkspacePattern(pattern.getValue());
        if (normalized == null) {
            builder.partial = true;
            issues.add(
                ProjectDiscoveryIssue.Code.UNSUPPORTED_WORKSPACE_PATTERN,
                ProjectDiscoveryIssue.Severity.WARNING,
                relativePath(root, manifestPath),
                "Workspace declaration is absolute, escapes the scan root, or uses unsupported syntax.",
                true,
                builder.id,
                builder
            );
            return;
        }
        boolean exclusion = pattern.isExclusion();
        if (exclusion && normalized.startsWith("!")) {
            normalized = normalized.substring(1);
        }
        if (!normalized.isEmpty()) {
            builder.declaredMemberPatterns.add((exclusion ? "!" : "") + normalized);
            builder.workspacePatterns.add(new WorkspaceReference(
                normalized,
                exclusion,
                containsGlob(normalized),
                manifestPath
            ));
        }
    }

    private void resolveWorkspaceDeclarations(
        Collection<CandidateBuilder> builders,
        Map<String, CandidateBuilder> buildersByRelativePath,
        List<String> directoryPaths,
        Path root,
        IssueCollector issues
    ) {
        for (CandidateBuilder parent : builders) {
            Set<CandidateBuilder> included = new LinkedHashSet<>();
            for (WorkspaceReference reference : parent.workspacePatterns) {
                if (".".equals(reference.pattern)) {
                    continue;
                }
                String fullPattern = combine(parent.relativePath, reference.pattern);
                if (reference.exclusion) {
                    included.removeIf(child -> matchesGlob(child.relativePath, fullPattern));
                    continue;
                }
                List<String> matchedDirectories = new ArrayList<>();
                if (reference.glob) {
                    for (String directory : directoryPaths) {
                        if (matchesGlob(directory, fullPattern)) {
                            matchedDirectories.add(directory);
                        }
                    }
                } else {
                    matchedDirectories.add(fullPattern);
                }

                if (matchedDirectories.isEmpty()) {
                    addWorkspaceIssue(
                        parent,
                        reference,
                        ProjectDiscoveryIssue.Code.WORKSPACE_MEMBER_MISSING,
                        "Workspace declaration references a directory that was not found.",
                        root,
                        issues
                    );
                    continue;
                }

                boolean foundCandidate = false;
                for (String matchedDirectory : matchedDirectories) {
                    if (matchedDirectory.equals(parent.relativePath)) {
                        continue;
                    }
                    CandidateBuilder child = buildersByRelativePath.get(matchedDirectory);
                    if (child != null && child != parent) {
                        foundCandidate = true;
                        if (!included.add(child)) {
                            parent.partial = true;
                            issues.add(
                                ProjectDiscoveryIssue.Code.DUPLICATE_CANDIDATE,
                                ProjectDiscoveryIssue.Severity.WARNING,
                                child.relativePath,
                                "The workspace references the same project more than once; duplicate ownership was removed.",
                                true,
                                child.id,
                                parent
                            );
                        }
                    }
                }
                if (!foundCandidate && !reference.glob) {
                    boolean directoryExists = directoryPaths.contains(fullPattern);
                    addWorkspaceIssue(
                        parent,
                        reference,
                        directoryExists
                            ? ProjectDiscoveryIssue.Code.WORKSPACE_MEMBER_NOT_PROJECT
                            : ProjectDiscoveryIssue.Code.WORKSPACE_MEMBER_MISSING,
                        directoryExists
                            ? "Workspace member directory contains no supported project manifest."
                            : "Workspace declaration references a directory that was not found.",
                        root,
                        issues
                    );
                } else if (!foundCandidate && reference.glob) {
                    addWorkspaceIssue(
                        parent,
                        reference,
                        ProjectDiscoveryIssue.Code.WORKSPACE_MEMBER_NOT_PROJECT,
                        "Workspace pattern matched directories but no supported project manifests.",
                        root,
                        issues
                    );
                }
            }
            parent.declaredChildren.addAll(included);
        }
    }

    private void addWorkspaceIssue(
        CandidateBuilder parent,
        WorkspaceReference reference,
        ProjectDiscoveryIssue.Code code,
        String message,
        Path root,
        IssueCollector issues
    ) {
        parent.partial = true;
        issues.add(
            code,
            ProjectDiscoveryIssue.Severity.WARNING,
            relativePath(root, reference.manifestPath),
            message,
            true,
            parent.id,
            parent
        );
    }

    private void inferParents(Collection<CandidateBuilder> builders, IssueCollector issues) {
        List<CandidateBuilder> candidates = new ArrayList<>(builders);
        Map<CandidateBuilder, List<CandidateBuilder>> declaredParents = new HashMap<>();
        Map<String, CandidateBuilder> byPath = new HashMap<>();
        for (CandidateBuilder candidate : candidates) {
            byPath.put(candidate.relativePath, candidate);
        }
        for (CandidateBuilder parent : candidates) {
            for (CandidateBuilder child : parent.declaredChildren) {
                declaredParents.computeIfAbsent(child, ignored -> new ArrayList<>()).add(parent);
            }
        }
        for (CandidateBuilder child : candidates) {
            List<CandidateBuilder> parents = new ArrayList<>(
                declaredParents.getOrDefault(child, Collections.emptyList())
            );
            parents.sort(Comparator.comparingInt(
                (CandidateBuilder builder) -> pathDepth(builder.relativePath)
            ).reversed().thenComparing(builder -> builder.relativePath));
            if (!parents.isEmpty()) {
                child.parent = parents.get(0);
                if (parents.size() > 1) {
                    child.partial = true;
                    issues.add(
                        ProjectDiscoveryIssue.Code.AMBIGUOUS_PARENT,
                        ProjectDiscoveryIssue.Severity.WARNING,
                        child.relativePath,
                        "Multiple workspace declarations claim this project; the nearest workspace was selected.",
                        true,
                        child.id,
                        child
                    );
                }
                continue;
            }
            child.parent = nearestAncestor(child.relativePath, byPath);
        }
    }

    private void inspectCandidate(
        CandidateBuilder builder,
        Path sourceFile,
        Path root,
        IssueCollector issues
    ) {
        Set<ProjectEcosystem> ecosystems = new HashSet<>();
        Set<ProjectMarker.Type> primaryMarkers = new HashSet<>();
        for (ProjectMarker marker : builder.markers) {
            if (marker.getEcosystem() != ProjectEcosystem.UNKNOWN) {
                ecosystems.add(marker.getEcosystem());
            }
            if (PROJECT_MANIFESTS.contains(marker.getType())) {
                primaryMarkers.add(marker.getType());
            }
        }
        boolean ambiguousMarkers = ecosystems.size() > 1 || primaryMarkers.size() > 1;
        if (sourceFile != null) {
            ProjectEcosystem sourceEcosystem = ecosystemForSource(sourceFile);
            if (sourceEcosystem != ProjectEcosystem.UNKNOWN) {
                ecosystems.add(sourceEcosystem);
            }
        }
        builder.ecosystem = ecosystems.isEmpty()
            ? ProjectEcosystem.UNKNOWN
            : (ecosystems.size() == 1 ? ecosystems.iterator().next() : ProjectEcosystem.MIXED);
        if (ambiguousMarkers) {
            builder.ambiguous = true;
            builder.partial = true;
            issues.add(
                ProjectDiscoveryIssue.Code.AMBIGUOUS_PROJECT_MARKERS,
                ProjectDiscoveryIssue.Severity.WARNING,
                builder.relativePath,
                "Multiple independent project marker sets were found in one directory and were kept as one ambiguous candidate.",
                true,
                builder.id,
                builder
            );
        }

        builder.ownsSource = sourceFile != null;
        if (sourceFile != null) {
            builder.markers.add(new ProjectMarker(
                ProjectMarker.Type.SOURCE_FILE,
                ProjectMarker.Strength.SUPPORTING,
                ecosystemForSource(sourceFile),
                relativePath(root, sourceFile),
                "Source file exists outside nested project boundaries."
            ));
        }

        boolean hasProjectManifest = builder.markers.stream()
            .anyMatch(marker -> PROJECT_MANIFESTS.contains(marker.getType()));
        boolean hasValidProjectManifest = hasProjectManifest && !builder.manifestMalformed;
        boolean onlyAggregatorPom = builder.packagingPom && builder.workspaceDeclared && !builder.ownsSource;
        boolean nestedUndeclaredWithoutSource = builder.parent != null
            && !builder.ownsSource
            && !builder.declaredChildrenOf(builder.parent)
            && hasProjectManifest;
        if (nestedUndeclaredWithoutSource) {
            builder.ambiguous = true;
            builder.partial = true;
            issues.add(
                ProjectDiscoveryIssue.Code.AMBIGUOUS_PROJECT_MARKERS,
                ProjectDiscoveryIssue.Severity.WARNING,
                builder.relativePath,
                "Nested manifest has no owned source files or workspace declaration; it is retained as a non-analyzable candidate.",
                true,
                builder.id,
                builder
            );
        }
        boolean onlyPackageWorkspaceDefinition = builder.workspaceDeclared
            && primaryMarkers.size() == 1
            && primaryMarkers.contains(ProjectMarker.Type.PACKAGE_JSON)
            && !builder.ownsSource;
        builder.analyzable = (hasValidProjectManifest || builder.ownsSource)
            && !onlyAggregatorPom
            && !onlyPackageWorkspaceDefinition
            && !nestedUndeclaredWithoutSource;
        if (builder.markers.stream().noneMatch(marker ->
            marker.getType() == ProjectMarker.Type.SOURCE_FILE)) {
            builder.markers.sort(Comparator.comparing(ProjectMarker::getRelativePath));
        }
    }

    private List<CandidateBuilder> addSyntheticMonorepoIfNeeded(
        List<CandidateBuilder> candidates,
        Path root,
        String rootIdentity,
        IssueCollector issues
    ) {
        CandidateBuilder rootCandidate = candidates.stream()
            .filter(candidate -> ".".equals(candidate.relativePath))
            .findFirst()
            .orElse(null);
        if (rootCandidate != null) {
            return Collections.emptyList();
        }
        List<CandidateBuilder> topLevel = candidates.stream()
            .filter(candidate -> candidate.parent == null)
            .collect(Collectors.toList());
        if (topLevel.size() < 2) {
            return Collections.emptyList();
        }
        try {
            CandidateBuilder container = new CandidateBuilder(
                stableProjectId(rootIdentity, "."),
                ".",
                directoryName(root, root),
                "sha256:" + digest(root.toString())
            );
            container.synthetic = true;
            container.ecosystem = ProjectEcosystem.UNKNOWN;
            container.declaredChildren.addAll(topLevel);
            container.analyzable = false;
            container.parent = null;
            for (CandidateBuilder child : topLevel) {
                child.parent = container;
            }
            return List.of(container);
        } catch (NoSuchAlgorithmException e) {
            issues.add(
                ProjectDiscoveryIssue.Code.PATH_IDENTITY_FAILED,
                ProjectDiscoveryIssue.Severity.ERROR,
                ".",
                "A stable identity for the project container could not be created.",
                false,
                null,
                null
            );
            return Collections.emptyList();
        }
    }

    private Map<CandidateBuilder, List<CandidateBuilder>> collectChildren(
        List<CandidateBuilder> builders
    ) {
        Map<CandidateBuilder, List<CandidateBuilder>> children = new HashMap<>();
        for (CandidateBuilder builder : builders) {
            if (builder.parent != null) {
                children.computeIfAbsent(builder.parent, ignored -> new ArrayList<>()).add(builder);
            }
        }
        for (List<CandidateBuilder> values : children.values()) {
            values.sort(Comparator.comparing(builder -> builder.relativePath));
        }
        return children;
    }

    private Map<CandidateBuilder, List<String>> ownershipBoundaries(
        List<CandidateBuilder> builders,
        Map<CandidateBuilder, List<CandidateBuilder>> children,
        Path root,
        IssueCollector issues
    ) {
        Map<CandidateBuilder, List<String>> boundaries = new HashMap<>();
        for (CandidateBuilder parent : builders) {
            List<String> paths = new ArrayList<>();
            for (CandidateBuilder child : children.getOrDefault(parent, Collections.emptyList())) {
                String relativeToParent = relativeChildPath(parent.relativePath, child.relativePath);
                if (relativeToParent == null || ".".equals(relativeToParent)) {
                    parent.partial = true;
                    issues.add(
                        ProjectDiscoveryIssue.Code.OVERLAPPING_CANDIDATE_SCOPE,
                        ProjectDiscoveryIssue.Severity.WARNING,
                        child.relativePath,
                        "Nested project scope could not be isolated from its parent.",
                        true,
                        child.id,
                        parent
                    );
                    continue;
                }
                paths.add(relativeToParent);
            }
            Collections.sort(paths);
            boundaries.put(parent, Collections.unmodifiableList(paths));
        }

        for (CandidateBuilder parent : builders) {
            for (CandidateBuilder child : children.getOrDefault(parent, Collections.emptyList())) {
                String childBoundary = relativeChildPath(parent.relativePath, child.relativePath);
                if (childBoundary == null || !boundaries.getOrDefault(parent, Collections.emptyList())
                    .contains(childBoundary)) {
                    parent.partial = true;
                    child.partial = true;
                    issues.add(
                        ProjectDiscoveryIssue.Code.OVERLAPPING_CANDIDATE_SCOPE,
                        ProjectDiscoveryIssue.Severity.WARNING,
                        child.relativePath,
                        "Parent and child project ownership scopes overlap.",
                        true,
                        child.id,
                        parent
                    );
                }
            }
        }
        return boundaries;
    }

    private ProjectCandidate toCandidate(CandidateBuilder builder) {
        return new ProjectCandidate(
            builder.id,
            builder.name,
            builder.relativePath,
            builder.canonicalIdentity,
            builder.ecosystem,
            builder.markers,
            builder.declaredMemberPatterns,
            builder.ambiguous,
            builder.analyzable,
            builder.partial ? DiscoveryStatus.PARTIAL : DiscoveryStatus.COMPLETE
        );
    }

    private DiscoveredProject toDiscoveredProject(
        CandidateBuilder builder,
        List<CandidateBuilder> children,
        List<String> boundaries
    ) {
        boolean hasChildren = !children.isEmpty();
        boolean container = hasChildren || builder.workspaceDeclared || builder.synthetic
            || builder.markers.stream().anyMatch(marker ->
                marker.getType() == ProjectMarker.Type.SOLUTION
                    || marker.getType() == ProjectMarker.Type.GRADLE_SETTINGS
                    || marker.getType() == ProjectMarker.Type.PNPM_WORKSPACE
            );
        ProjectRole role;
        if (builder.synthetic) {
            role = ProjectRole.MONOREPO;
        } else if (builder.parent != null) {
            role = ProjectRole.WORKSPACE_MEMBER;
        } else if (hasChildren) {
            role = builder.workspaceDeclared ? ProjectRole.WORKSPACE : ProjectRole.MONOREPO;
        } else if (builder.workspaceDeclared || container) {
            role = ProjectRole.WORKSPACE;
        } else {
            role = ProjectRole.PROJECT;
        }
        List<String> childIds = new ArrayList<>();
        for (CandidateBuilder child : children) {
            childIds.add(child.id);
        }
        DiscoveryStatus status = builder.partial ? DiscoveryStatus.PARTIAL : DiscoveryStatus.COMPLETE;
        return new DiscoveredProject(
            builder.id,
            builder.name,
            builder.relativePath,
            builder.canonicalIdentity,
            builder.ecosystem,
            role,
            builder.markers,
            builder.parent == null ? null : builder.parent.id,
            childIds,
            builder.analyzable,
            container,
            status,
            boundaries
        );
    }

    private void translateTraversalIssues(
        FileScanResult scan,
        Map<String, CandidateBuilder> candidatesByPath,
        IssueCollector issues
    ) {
        for (FileTraversalIssue issue : scan.getIssues()) {
            ProjectDiscoveryIssue.Code code;
            ProjectDiscoveryIssue.Severity severity = ProjectDiscoveryIssue.Severity.WARNING;
            switch (issue.getCode()) {
                case UNREADABLE_DIRECTORY:
                    code = ProjectDiscoveryIssue.Code.UNREADABLE_DIRECTORY;
                    break;
                case UNREADABLE_FILE:
                    code = ProjectDiscoveryIssue.Code.UNREADABLE_FILE;
                    break;
                case SYMBOLIC_LINK_SKIPPED:
                    code = ProjectDiscoveryIssue.Code.SYMBOLIC_LINK_SKIPPED;
                    break;
                case OUTSIDE_ROOT:
                    code = ProjectDiscoveryIssue.Code.PATH_OUTSIDE_ROOT;
                    break;
                case SENSITIVE_FILE_SKIPPED:
                    code = ProjectDiscoveryIssue.Code.SENSITIVE_FILE_SKIPPED;
                    severity = ProjectDiscoveryIssue.Severity.INFO;
                    break;
                case MAX_DEPTH_REACHED:
                    code = ProjectDiscoveryIssue.Code.MAX_DEPTH_REACHED;
                    break;
                case MAX_DIRECTORIES_REACHED:
                    code = ProjectDiscoveryIssue.Code.MAX_DIRECTORIES_REACHED;
                    break;
                case MAX_FILES_REACHED:
                    code = ProjectDiscoveryIssue.Code.MAX_FILES_REACHED;
                    break;
                case MAX_TEXT_FILE_SIZE_EXCEEDED:
                    code = ProjectDiscoveryIssue.Code.MAX_TEXT_FILE_SIZE_EXCEEDED;
                    break;
                case MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED:
                    code = ProjectDiscoveryIssue.Code.MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED;
                    break;
                case MAX_DURATION_REACHED:
                    code = ProjectDiscoveryIssue.Code.MAX_DURATION_REACHED;
                    break;
                case INVALID_ENTRY:
                default:
                    code = ProjectDiscoveryIssue.Code.INVALID_ENTRY;
                    break;
            }
            issues.add(
                code,
                severity,
                issue.getRelativePath(),
                issue.getMessage(),
                true,
                nearestCandidateForIssue(issue.getRelativePath(), candidatesByPath),
                null
            );
        }
    }

    private Map<CandidateBuilder, Path> findOwnedSourceFiles(
        FileScanResult scan,
        Path scanRoot,
        Map<String, CandidateBuilder> candidatesByPath
    ) {
        Map<CandidateBuilder, Path> result = new HashMap<>();
        for (Path file : scan.getFiles()) {
            if (!isSourceFile(file)) continue;
            String relativeParent = relativePath(scanRoot, file.getParent());
            CandidateBuilder owner = nearestCandidate(relativeParent, candidatesByPath);
            if (owner != null) result.putIfAbsent(owner, file);
        }
        return result;
    }

    private boolean isSourceFile(Path file) {
        String filename = file.getFileName().toString();
        int dot = filename.lastIndexOf('.');
        return dot > 0 && SOURCE_EXTENSIONS.contains(
            filename.substring(dot + 1).toLowerCase(Locale.ROOT)
        );
    }

    private CandidateBuilder nearestCandidate(
        String relativePath,
        Map<String, CandidateBuilder> candidatesByPath
    ) {
        String current = relativePath;
        while (current != null) {
            CandidateBuilder candidate = candidatesByPath.get(current);
            if (candidate != null) return candidate;
            if (".".equals(current) || current.isEmpty()) return null;
            int slash = current.lastIndexOf('/');
            current = slash < 0 ? "." : current.substring(0, slash);
        }
        return null;
    }

    private CandidateBuilder nearestAncestor(
        String relativePath,
        Map<String, CandidateBuilder> candidatesByPath
    ) {
        if (relativePath == null || ".".equals(relativePath)) return null;
        int slash = relativePath.lastIndexOf('/');
        String parent = slash < 0 ? "." : relativePath.substring(0, slash);
        return nearestCandidate(parent, candidatesByPath);
    }

    private String nearestCandidateId(
        String relativePath,
        Map<String, CandidateBuilder> candidatesByPath
    ) {
        CandidateBuilder candidate = nearestCandidate(relativePath, candidatesByPath);
        return candidate == null ? null : candidate.id;
    }

    private String nearestCandidateForIssue(
        String relativePath,
        Map<String, CandidateBuilder> candidatesByPath
    ) {
        String directory = relativePath;
        if (directory != null && !directory.startsWith("<") && !".".equals(directory)) {
            int slash = directory.lastIndexOf('/');
            directory = slash < 0 ? "." : directory.substring(0, slash);
        }
        return nearestCandidateId(directory, candidatesByPath);
    }

    private List<String> relativeDirectories(FileScanResult scan, Path root) {
        List<String> result = new ArrayList<>();
        for (Path directory : scan.getDirectories()) {
            result.add(relativePath(root, directory));
        }
        Collections.sort(result);
        return result;
    }

    private MarkerDescriptor markerFor(String filename) {
        String value = filename.toLowerCase(Locale.ROOT);
        if ("pom.xml".equals(value)) return strong(ProjectMarker.Type.POM_XML, ProjectEcosystem.JVM);
        if ("build.gradle".equals(value) || "build.gradle.kts".equals(value))
            return strong(ProjectMarker.Type.GRADLE_BUILD, ProjectEcosystem.JVM);
        if ("settings.gradle".equals(value) || "settings.gradle.kts".equals(value))
            return strong(ProjectMarker.Type.GRADLE_SETTINGS, ProjectEcosystem.JVM);
        if ("package.json".equals(value)) return strong(ProjectMarker.Type.PACKAGE_JSON, ProjectEcosystem.JAVASCRIPT);
        if ("pnpm-workspace.yaml".equals(value))
            return strong(ProjectMarker.Type.PNPM_WORKSPACE, ProjectEcosystem.JAVASCRIPT);
        if ("pyproject.toml".equals(value)) return strong(ProjectMarker.Type.PYPROJECT_TOML, ProjectEcosystem.PYTHON);
        if ("setup.py".equals(value)) return strong(ProjectMarker.Type.SETUP_PY, ProjectEcosystem.PYTHON);
        if ("setup.cfg".equals(value)) return strong(ProjectMarker.Type.SETUP_CFG, ProjectEcosystem.PYTHON);
        if ("pipfile".equals(value)) return strong(ProjectMarker.Type.PIPFILE, ProjectEcosystem.PYTHON);
        if ("requirements.txt".equals(value)) return supporting(ProjectMarker.Type.REQUIREMENTS, ProjectEcosystem.PYTHON);
        if ("cargo.toml".equals(value)) return strong(ProjectMarker.Type.CARGO_TOML, ProjectEcosystem.RUST);
        if ("go.mod".equals(value)) return strong(ProjectMarker.Type.GO_MOD, ProjectEcosystem.GO);
        if ("gemfile".equals(value)) return strong(ProjectMarker.Type.GEMFILE, ProjectEcosystem.RUBY);
        if ("composer.json".equals(value)) return strong(ProjectMarker.Type.COMPOSER_JSON, ProjectEcosystem.PHP);
        if (value.endsWith(".csproj")) return strong(ProjectMarker.Type.CSHARP_PROJECT, ProjectEcosystem.DOTNET);
        if (value.endsWith(".sln")) return strong(ProjectMarker.Type.SOLUTION, ProjectEcosystem.DOTNET);
        if ("mix.exs".equals(value)) return strong(ProjectMarker.Type.MIX_EXS, ProjectEcosystem.ELIXIR);
        if ("pubspec.yaml".equals(value)) return strong(ProjectMarker.Type.PUBSPEC_YAML, ProjectEcosystem.DART);
        if ("package-lock.json".equals(value) || "yarn.lock".equals(value)
            || "pnpm-lock.yaml".equals(value) || "bun.lock".equals(value)
            || "bun.lockb".equals(value)) {
            return supporting(ProjectMarker.Type.PACKAGE_LOCK, ProjectEcosystem.JAVASCRIPT);
        }
        if ("pipfile.lock".equals(value)) return supporting(ProjectMarker.Type.LOCKFILE, ProjectEcosystem.PYTHON);
        if ("cargo.lock".equals(value)) return supporting(ProjectMarker.Type.LOCKFILE, ProjectEcosystem.RUST);
        if ("go.sum".equals(value)) return supporting(ProjectMarker.Type.LOCKFILE, ProjectEcosystem.GO);
        if ("gemfile.lock".equals(value)) return supporting(ProjectMarker.Type.LOCKFILE, ProjectEcosystem.RUBY);
        if ("composer.lock".equals(value)) return supporting(ProjectMarker.Type.LOCKFILE, ProjectEcosystem.PHP);
        if ("mix.lock".equals(value)) return supporting(ProjectMarker.Type.LOCKFILE, ProjectEcosystem.ELIXIR);
        if ("pubspec.lock".equals(value)) return supporting(ProjectMarker.Type.LOCKFILE, ProjectEcosystem.DART);
        if ("dockerfile".equals(value) || value.startsWith("docker-compose.")
            || "compose.yaml".equals(value) || "compose.yml".equals(value)) {
            return supporting(ProjectMarker.Type.DOCKERFILE, ProjectEcosystem.UNKNOWN);
        }
        return null;
    }

    private MarkerDescriptor strong(ProjectMarker.Type type, ProjectEcosystem ecosystem) {
        return new MarkerDescriptor(type, ProjectMarker.Strength.STRONG, ecosystem);
    }

    private MarkerDescriptor supporting(ProjectMarker.Type type, ProjectEcosystem ecosystem) {
        return new MarkerDescriptor(type, ProjectMarker.Strength.SUPPORTING, ecosystem);
    }

    private String normalizeWorkspacePattern(String value) {
        if (value == null) return null;
        String pattern = value.trim().replace('\\', '/');
        boolean excluded = pattern.startsWith("!");
        if (excluded) pattern = pattern.substring(1);
        while (pattern.startsWith("./")) pattern = pattern.substring(2);
        if (pattern.startsWith("/") || pattern.matches("^[A-Za-z]:.*")
            || UNSUPPORTED_GLOB_CHARS.matcher(pattern).find()) {
            return null;
        }
        for (String segment : pattern.split("/")) {
            if ("..".equals(segment)) return null;
        }
        while (pattern.endsWith("/") && pattern.length() > 1) {
            pattern = pattern.substring(0, pattern.length() - 1);
        }
        return (excluded ? "!" : "") + pattern;
    }

    private boolean containsGlob(String value) {
        return value.contains("*") || value.contains("?");
    }

    private String combine(String parent, String pattern) {
        if (".".equals(parent) || parent.isEmpty()) return pattern;
        if (".".equals(pattern)) return parent;
        return parent + "/" + pattern;
    }

    private boolean matchesGlob(String path, String pattern) {
        String normalizedPath = ".".equals(path) ? "" : path;
        String normalizedPattern = ".".equals(pattern) ? "" : pattern;
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < normalizedPattern.length(); i++) {
            char current = normalizedPattern.charAt(i);
            if (current == '*' && i + 1 < normalizedPattern.length()
                && normalizedPattern.charAt(i + 1) == '*') {
                i++;
                if (i + 1 < normalizedPattern.length() && normalizedPattern.charAt(i + 1) == '/') {
                    i++;
                    regex.append("(?:.*/)?");
                } else {
                    regex.append(".*");
                }
            } else if (current == '*') {
                regex.append("[^/]*");
            } else if (current == '?') {
                regex.append("[^/]");
            } else if ("\\.()+|^$".indexOf(current) >= 0) {
                regex.append('\\').append(current);
            } else {
                regex.append(current);
            }
        }
        regex.append('$');
        return normalizedPath.matches(regex.toString());
    }

    private String relativePath(Path root, Path path) {
        if (path == null || !path.toAbsolutePath().normalize().startsWith(root)) {
            return "<outside-root>";
        }
        String relative = root.relativize(path.toAbsolutePath().normalize()).toString().replace('\\', '/');
        return relative.isEmpty() ? "." : relative;
    }

    private String relativeChildPath(String parent, String child) {
        if (".".equals(parent)) return child;
        if (child.startsWith(parent + "/")) return child.substring(parent.length() + 1);
        return null;
    }

    private boolean isAncestor(String parent, String child) {
        if (".".equals(parent)) return !".".equals(child);
        return child.startsWith(parent + "/");
    }

    private int pathDepth(String relativePath) {
        if (relativePath == null || relativePath.isEmpty() || ".".equals(relativePath)) return 0;
        return relativePath.split("/").length;
    }

    private String directoryName(Path directory, Path root) {
        Path name = directory.getFileName();
        if (name != null) return name.toString();
        Path rootName = root.getFileName();
        return rootName == null ? "project" : rootName.toString();
    }

    private ProjectEcosystem ecosystemForSource(Path file) {
        String extension = file.getFileName().toString();
        int dot = extension.lastIndexOf('.');
        if (dot < 0) return ProjectEcosystem.UNKNOWN;
        switch (extension.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "java":
            case "kt":
            case "kts":
            case "scala":
            case "groovy":
                return ProjectEcosystem.JVM;
            case "js":
            case "jsx":
            case "ts":
            case "tsx":
            case "mjs":
            case "cjs":
                return ProjectEcosystem.JAVASCRIPT;
            case "py":
                return ProjectEcosystem.PYTHON;
            case "go":
                return ProjectEcosystem.GO;
            case "rs":
                return ProjectEcosystem.RUST;
            case "rb":
                return ProjectEcosystem.RUBY;
            case "php":
                return ProjectEcosystem.PHP;
            case "cs":
            case "fs":
                return ProjectEcosystem.DOTNET;
            case "ex":
            case "exs":
                return ProjectEcosystem.ELIXIR;
            case "dart":
                return ProjectEcosystem.DART;
            default:
                return ProjectEcosystem.UNKNOWN;
        }
    }

    private String stableProjectId(String rootIdentity, String relativePath) throws NoSuchAlgorithmException {
        return "project-" + digest(
            rootIdentity + "\0" + normalizedIdentity(relativePath)
        ).substring(0, 24);
    }

    private String normalizedIdentity(String value) {
        String osName = System.getProperty("os.name", "");
        return osName.toLowerCase(Locale.ROOT).startsWith("windows")
            ? value.toLowerCase(Locale.ROOT)
            : value;
    }

    private String digest(String value) throws NoSuchAlgorithmException {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte current : bytes) {
            result.append(String.format(Locale.ROOT, "%02x", current & 0xff));
        }
        return result.toString();
    }

    private String safeRootName(Path root) {
        Path name = root == null ? null : root.getFileName();
        if (name != null) return name.toString();
        return root == null ? null : "root";
    }

    private ProjectDiscoveryIssue.Code rootFailureCode(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof AccessDeniedException || current instanceof SecurityException) {
                return ProjectDiscoveryIssue.Code.UNREADABLE_DIRECTORY;
            }
            if (current instanceof NoSuchFileException || current instanceof NotDirectoryException) {
                return ProjectDiscoveryIssue.Code.INVALID_SCAN_ROOT;
            }
            if (current instanceof IOException && current.getMessage() != null
                && current.getMessage().contains("may not be a symbolic link")) {
                return ProjectDiscoveryIssue.Code.SYMBOLIC_LINK_SKIPPED;
            }
            current = current.getCause();
        }
        return ProjectDiscoveryIssue.Code.CANONICALIZATION_FAILED;
    }

    private ProjectDiscoveryResult failedResult(
        String rootName,
        String rootIdentity,
        IssueCollector issues
    ) {
        return new ProjectDiscoveryResult(
            DiscoveryStatus.FAILED,
            rootName,
            rootIdentity,
            0,
            0,
            List.of(),
            List.of(),
            issues.values()
        );
    }

    private static final class CandidateBuilder {
        private final String id;
        private final String relativePath;
        private final String name;
        private final String canonicalIdentity;
        private final List<ProjectMarker> markers = new ArrayList<>();
        private final Map<ProjectMarker.Type, List<Path>> markerFiles = new TreeMap<>();
        private final List<WorkspaceReference> workspacePatterns = new ArrayList<>();
        private final List<String> declaredMemberPatterns = new ArrayList<>();
        private final Set<CandidateBuilder> declaredChildren = new LinkedHashSet<>();
        private CandidateBuilder parent;
        private ProjectEcosystem ecosystem = ProjectEcosystem.UNKNOWN;
        private boolean workspaceDeclared;
        private boolean packagingPom;
        private boolean ownsSource;
        private boolean analyzable;
        private boolean ambiguous;
        private boolean partial;
        private boolean synthetic;
        private boolean manifestMalformed;
        private Path directory;

        private CandidateBuilder(String id, String relativePath, String name, String canonicalIdentity) {
            this.id = id;
            this.relativePath = relativePath;
            this.name = name;
            this.canonicalIdentity = canonicalIdentity;
        }

        private void addMarker(Path file, MarkerDescriptor descriptor, Path root) {
            String relative = root.relativize(file).toString().replace('\\', '/');
            markers.add(new ProjectMarker(
                descriptor.type,
                descriptor.strength,
                descriptor.ecosystem,
                relative,
                descriptor.strength == ProjectMarker.Strength.STRONG
                    ? "Strong " + descriptor.type.name().toLowerCase(Locale.ROOT) + " marker."
                    : "Supporting " + descriptor.type.name().toLowerCase(Locale.ROOT) + " evidence."
            ));
            markerFiles.computeIfAbsent(descriptor.type, ignored -> new ArrayList<>()).add(file);
            directory = file.getParent();
            if (descriptor.type == ProjectMarker.Type.GRADLE_SETTINGS
                || descriptor.type == ProjectMarker.Type.PNPM_WORKSPACE
                || descriptor.type == ProjectMarker.Type.SOLUTION) {
                workspaceDeclared = true;
            }
        }

        private boolean declaredChildrenOf(CandidateBuilder candidate) {
            return candidate != null && candidate.declaredChildren.contains(this);
        }
    }

    private static final class MarkerDescriptor {
        private final ProjectMarker.Type type;
        private final ProjectMarker.Strength strength;
        private final ProjectEcosystem ecosystem;

        private MarkerDescriptor(
            ProjectMarker.Type type,
            ProjectMarker.Strength strength,
            ProjectEcosystem ecosystem
        ) {
            this.type = type;
            this.strength = strength;
            this.ecosystem = ecosystem;
        }
    }

    private static final class WorkspaceReference {
        private final String pattern;
        private final boolean exclusion;
        private final boolean glob;
        private final Path manifestPath;

        private WorkspaceReference(String pattern, boolean exclusion, boolean glob, Path manifestPath) {
            this.pattern = pattern;
            this.exclusion = exclusion;
            this.glob = glob;
            this.manifestPath = manifestPath;
        }
    }

    private static final class IssueCollector {
        private final List<ProjectDiscoveryIssue> issues = new ArrayList<>();
        private final Set<String> issueKeys = new HashSet<>();
        private boolean fatal;
        private boolean warnings;

        private void add(
            ProjectDiscoveryIssue.Code code,
            ProjectDiscoveryIssue.Severity severity,
            String relativePath,
            String message,
            boolean canContinue,
            String relatedProjectId,
            CandidateBuilder candidate
        ) {
            String key = code.name() + "\u0000" + relativePath + "\u0000"
                + (relatedProjectId == null ? "" : relatedProjectId);
            if (issueKeys.add(key)) {
                issues.add(new ProjectDiscoveryIssue(
                    code, severity, relativePath, message, canContinue, relatedProjectId
                ));
            }
            if (severity == ProjectDiscoveryIssue.Severity.ERROR && !canContinue) {
                fatal = true;
            } else if (severity != ProjectDiscoveryIssue.Severity.INFO) {
                warnings = true;
            }
            if (candidate != null && severity != ProjectDiscoveryIssue.Severity.INFO) {
                candidate.partial = true;
            }
        }

        private List<ProjectDiscoveryIssue> values() {
            return Collections.unmodifiableList(new ArrayList<>(issues));
        }

        private boolean hasFatal() {
            return fatal;
        }

        private boolean hasWarnings() {
            return warnings;
        }
    }

}
