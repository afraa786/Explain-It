package io.explainit.indexing;

import io.explainit.discovery.DiscoveryStatus;
import io.explainit.discovery.DiscoveredProject;
import io.explainit.discovery.ProjectDiscoveryResult;
import io.explainit.discovery.ProjectDiscoveryIssue;
import io.explainit.discovery.ProjectDiscoveryService;
import io.explainit.indexing.parser.ParsedImport;
import io.explainit.indexing.parser.ParsedRelationship;
import io.explainit.indexing.parser.ParsedSource;
import io.explainit.indexing.parser.ParsedSymbol;
import io.explainit.indexing.parser.ParserSupport;
import io.explainit.indexing.parser.SourceParserFactory;
import io.explainit.util.FileScanResult;
import io.explainit.util.FileTraversalIssue;
import io.explainit.util.FileTraversalPolicy;
import io.explainit.util.ProjectAnalysisContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Creates a bounded, incremental code index for discovered projects.
 */
public final class CodeIndexService {

    private final ProjectDiscoveryService discoveryService;
    private final FileTraversalPolicy traversalPolicy;
    private final Clock clock;
    private final RootCanonicalizer rootCanonicalizer;
    private final CodeIndexStore store = new CodeIndexStore();
    private final Map<String, IndexedProject> previousIndexes = new HashMap<>();
    private final Map<String, IndexedProject> partialIndexes = new HashMap<>();

    public CodeIndexService() {
        this(new ProjectDiscoveryService());
    }

    public CodeIndexService(ProjectDiscoveryService discoveryService) {
        this(discoveryService, Clock.systemUTC());
    }

    public CodeIndexService(
        ProjectDiscoveryService discoveryService,
        Clock clock
    ) {
        this(discoveryService, clock, CodeIndexService::canonicalizeRoot);
    }

    CodeIndexService(
        ProjectDiscoveryService discoveryService,
        Clock clock,
        RootCanonicalizer rootCanonicalizer
    ) {
        if (discoveryService == null || clock == null || rootCanonicalizer == null) {
            throw new IllegalArgumentException(
                "Discovery service and clock are required."
            );
        }
        this.discoveryService = discoveryService;
        this.traversalPolicy = discoveryService.getTraversalPolicy();
        this.clock = clock;
        this.rootCanonicalizer = rootCanonicalizer;
    }

    public CodeIndexResult index(Path scanRoot) {
        Instant startedAt = clock.instant();
        ProjectDiscoveryResult discovery = discoveryService.discover(scanRoot);
        List<CodeIndexIssue> issues = new ArrayList<>();
        for (ProjectDiscoveryIssue discoveryIssue : discovery.getIssues()) {
            issues.add(mapDiscoveryIssue(discoveryIssue));
        }
        if (discovery.getStatus() == DiscoveryStatus.FAILED) {
            issues.add(new CodeIndexIssue(
                CodeIndexIssue.Code.DISCOVERY_FAILED,
                CodeIndexIssue.Severity.ERROR,
                ".",
                "Project discovery failed.",
                false,
                null
            ));
            return result(
                CodeIndexStatus.FAILED,
                startedAt,
                List.of(),
                issues,
                List.of(),
                List.of(),
                List.of(),
                List.of()
            );
        }
        if (discovery.getStatus() == DiscoveryStatus.PARTIAL) {
            issues.add(new CodeIndexIssue(
                CodeIndexIssue.Code.DISCOVERY_PARTIAL,
                CodeIndexIssue.Severity.WARNING,
                ".",
                "Project discovery was incomplete.",
                true,
                null
            ));
        }
        final Path canonicalRoot;
        try {
            canonicalRoot = canonicalRoot(scanRoot);
        } catch (IOException | SecurityException e) {
            issues.add(new CodeIndexIssue(
                CodeIndexIssue.Code.INVALID_SCAN_ROOT,
                CodeIndexIssue.Severity.ERROR,
                ".",
                "The selected scan root is not accessible.",
                false,
                null
            ));
            return result(
                CodeIndexStatus.FAILED,
                startedAt,
                List.of(),
                issues,
                List.of(),
                List.of(),
                List.of(),
                List.of()
            );
        }
        if (discovery.getStatus() == DiscoveryStatus.COMPLETE) {
            reconcileCompleteDiscovery(discovery);
        }

        List<IndexedProject> projects = new ArrayList<>();
        List<String> newFiles = new ArrayList<>();
        List<String> changedFiles = new ArrayList<>();
        List<String> unchangedFiles = new ArrayList<>();
        List<String> deletedFiles = new ArrayList<>();
        List<CodeIndexFileChange> fileChanges = new ArrayList<>();
        Set<String> seenProjectIds = new HashSet<>();
        boolean partial = discovery.getStatus() == DiscoveryStatus.PARTIAL;
        boolean discoveryPartial = discovery.getStatus() == DiscoveryStatus.PARTIAL;
        int eligibleProjects = 0;
        int failedProjects = 0;

        for (DiscoveredProject project : discovery.getProjects()) {
            if (!seenProjectIds.add(project.getId())) {
                issues.add(new CodeIndexIssue(
                    CodeIndexIssue.Code.DUPLICATE_PROJECT_ID,
                    CodeIndexIssue.Severity.WARNING,
                    project.getRelativePath(),
                    "A duplicate project ID was skipped.",
                    true,
                    project.getId()
                ));
                partial = true;
                continue;
            }
            if (!project.isAnalyzable()) {
                projects.add(new IndexedProject(
                    project.getId(),
                    project.getName(),
                    project.getRelativePath(),
                    project.getEcosystem(),
                    CodeIndexStatus.COMPLETE,
                    project.isContainer(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of()
                ));
                continue;
            }
            eligibleProjects++;

            ProjectIndexOutcome outcome = indexProject(project, canonicalRoot, !discoveryPartial);
            IndexedProject snapshot = outcome.project;
            if (discoveryPartial
                && snapshot.getStatus() == CodeIndexStatus.COMPLETE) {
                snapshot = projectWithStatus(snapshot, CodeIndexStatus.PARTIAL);
            }
            projects.add(snapshot);
            issues.addAll(outcome.issues);
            newFiles.addAll(outcome.newFiles);
            changedFiles.addAll(outcome.changedFiles);
            unchangedFiles.addAll(outcome.unchangedFiles);
            boolean traversalComplete =
                !discoveryPartial && outcome.project.getStatus() == CodeIndexStatus.COMPLETE;
            if (traversalComplete) {
                deletedFiles.addAll(outcome.deletedFiles);
            }
            addFileChanges(
                project.getId(),
                outcome.newFiles,
                outcome.changedFiles,
                outcome.unchangedFiles,
                traversalComplete ? outcome.deletedFiles : List.of(),
                fileChanges
            );
            if (snapshot.getStatus() == CodeIndexStatus.PARTIAL) {
                partial = true;
                partialIndexes.put(project.getId(), snapshot);
            } else if (snapshot.getStatus() == CodeIndexStatus.FAILED) {
                partial = true;
                failedProjects++;
            } else {
                previousIndexes.put(project.getId(), snapshot);
                partialIndexes.remove(project.getId());
            }

        }

        if (projects.stream().noneMatch(project -> !project.isContainer())) {
            issues.add(new CodeIndexIssue(
                CodeIndexIssue.Code.NO_ANALYZABLE_PROJECTS,
                CodeIndexIssue.Severity.INFO,
                ".",
                "No independently analyzable projects were discovered.",
                true,
                null
            ));
        }
        CodeIndexStatus status = eligibleProjects > 0
            && failedProjects == eligibleProjects
                ? CodeIndexStatus.FAILED
                : (partial ? CodeIndexStatus.PARTIAL : CodeIndexStatus.COMPLETE);
        return result(
            status,
            startedAt,
            projects,
            issues,
            newFiles,
            changedFiles,
            unchangedFiles,
            deletedFiles,
            fileChanges
        );
    }

    public Optional<IndexedProject> restoreProject(Path projectDirectory) throws IOException {
        Path root = canonicalRoot(projectDirectory);
        CodeIndexStore.Loaded loaded = store.loadProject(root);
        if (loaded.project() != null) {
            previousIndexes.put(loaded.project().getId(), loaded.project());
        }
        return Optional.ofNullable(loaded.project());
    }

    private ProjectIndexOutcome indexProject(
        DiscoveredProject project,
        Path canonicalRoot,
        boolean allowCommit
    ) {
        List<CodeIndexIssue> issues = new ArrayList<>();
        final Path projectRoot;
        try {
            projectRoot = projectRoot(canonicalRoot, project.getRelativePath());
        } catch (IOException | SecurityException | InvalidPathException e) {
            issues.add(new CodeIndexIssue(
                CodeIndexIssue.Code.PROJECT_CONTEXT_FAILED,
                CodeIndexIssue.Severity.ERROR,
                project.getRelativePath(),
                "The project root could not be accessed.",
                true,
                project.getId()
            ));
            return outcome(failedProject(project, issues), issues, List.of(), List.of(),
                List.of(), List.of());
        }

        final CodeIndexStore.Loaded loaded;
        try {
            loaded = store.load(projectRoot, project.getId());
            if (loaded.project() != null) {
                if (!project.getRelativePath().equals(loaded.project().getRelativePath())) {
                    throw new IOException("Stored project identity does not match discovery.");
                }
                previousIndexes.put(project.getId(), loaded.project());
            } else if (previousIndexes.containsKey(project.getId())) {
                throw new IOException("The previously loaded project index is missing.");
            }
        } catch (IOException | SecurityException e) {
            issues.add(new CodeIndexIssue(
                CodeIndexIssue.Code.INDEX_STORAGE_FAILED,
                CodeIndexIssue.Severity.ERROR,
                project.getRelativePath(),
                "The local code index could not be restored safely: " + e.getMessage(),
                false,
                project.getId()
            ));
            return outcome(failedProject(project, issues), issues, List.of(), List.of(),
                List.of(), List.of());
        }

        List<Path> excludedSubtrees = new ArrayList<>();
        for (String boundary : project.getOwnedFileScopeBoundaries()) {
            Path relative = Path.of(boundary);
            if (relative.isAbsolute()
                || !projectRoot.resolve(relative).normalize().startsWith(projectRoot)) {
                issues.add(new CodeIndexIssue(
                    CodeIndexIssue.Code.OWNERSHIP_BOUNDARY_INVALID,
                    CodeIndexIssue.Severity.ERROR,
                    project.getRelativePath(),
                    "A project ownership boundary was unsafe.",
                    true,
                    project.getId()
                ));
                return outcome(failedProject(project, issues), issues, List.of(), List.of(),
                    List.of(), List.of());
            }
            excludedSubtrees.add(relative);
        }

        final ProjectAnalysisContext context;
        try {
            context = ProjectAnalysisContext.scan(
                projectRoot,
                traversalPolicy,
                excludedSubtrees
            );
        } catch (IOException | SecurityException e) {
            issues.add(new CodeIndexIssue(
                CodeIndexIssue.Code.PROJECT_CONTEXT_FAILED,
                CodeIndexIssue.Severity.ERROR,
                project.getRelativePath(),
                "The project filesystem scope could not be scanned.",
                true,
                project.getId()
            ));
            return outcome(failedProject(project, issues), issues, List.of(), List.of(),
                List.of(), List.of());
        }

        FileScanResult scan = context.getScanResult();
        boolean partial = scan.isPartial();

        IndexedProject previous = previousIndexes.get(project.getId());
        if (previous == null) {
            previous = partialIndexes.get(project.getId());
        }
        Map<String, IndexedFile> previousFiles = previous == null
            ? Collections.emptyMap()
            : filesByRelativePath(previous);
        Map<String, IndexedFile> currentFiles = new LinkedHashMap<>();
        List<IndexedSymbol> symbols = new ArrayList<>();
        List<IndexedRelationship> relationships = new ArrayList<>();
        List<String> newFileNames = new ArrayList<>();
        List<String> changedFileNames = new ArrayList<>();
        List<String> unchangedFileNames = new ArrayList<>();

        for (Path file : scan.getFiles()) {
            String relative = scan.relativePath(file);
            if (scan.isSensitiveFile(file)) {
                issues.add(new CodeIndexIssue(
                    CodeIndexIssue.Code.SENSITIVE_FILE_SKIPPED,
                    CodeIndexIssue.Severity.INFO,
                    relative,
                    "Sensitive file content was not indexed.",
                    true,
                    project.getId()
                ));
                continue;
            }
            if (isNonSourceMetadata(file)) {
                continue;
            }
            Optional<String> content = scan.readTextFile(file);
            if (content.isEmpty()) {
                issues.add(new CodeIndexIssue(
                    CodeIndexIssue.Code.FILE_UNREADABLE,
                    CodeIndexIssue.Severity.WARNING,
                    relative,
                    "File content could not be read within traversal policy.",
                    true,
                    project.getId()
                ));
                partial = true;
                continue;
            }

            String hash = sha256(content.get());
            if (isBinaryContent(content.get())) {
                currentFiles.put(relative, fileRecord(
                    project.getId(),
                    relative,
                    IndexedLanguage.UNKNOWN,
                    hash,
                    scan.getFileSize(file),
                    null,
                    List.of(),
                    List.of(),
                    IndexedFileStatus.UNSUPPORTED
                ));
                issues.add(new CodeIndexIssue(
                    CodeIndexIssue.Code.UNSUPPORTED_FILE,
                    CodeIndexIssue.Severity.WARNING,
                    relative,
                    "Binary file content was not parsed as source.",
                    true,
                    project.getId()
                ));
                partial = true;
                continue;
            }
            IndexedFile previousFile = previousFiles.get(relative);
            if (previousFile != null && previousFile.getHash().equals(hash)) {
                IndexedFileStatus preservedStatus =
                    previousFile.getStatus() == IndexedFileStatus.PARTIAL
                        || previousFile.getStatus() == IndexedFileStatus.UNSUPPORTED
                            ? previousFile.getStatus()
                            : IndexedFileStatus.UNCHANGED;
                if (preservedStatus == IndexedFileStatus.PARTIAL
                    || preservedStatus == IndexedFileStatus.UNSUPPORTED) {
                    partial = true;
                    issues.addAll(preservedIssues(
                        previous,
                        relative,
                        preservedStatus
                    ));
                }
                IndexedFile unchanged = fileRecord(
                    project.getId(),
                    relative,
                    previousFile.getLanguage(),
                    previousFile.getHash(),
                    previousFile.getSize(),
                    previousFile.getPackageDeclaration(),
                    previousFile.getImports(),
                    previousFile.getSymbolIds(),
                    preservedStatus
                );
                currentFiles.put(relative, unchanged);
                unchangedFileNames.add(relative);
                symbols.addAll(symbolsFor(unchanged, previous));
                relationships.addAll(relationshipsFor(unchanged, previous));
                continue;
            }

            IndexedFileStatus status = previousFile == null
                ? IndexedFileStatus.NEW
                : IndexedFileStatus.CHANGED;
            if (previousFile == null) {
                newFileNames.add(relative);
            } else {
                changedFileNames.add(relative);
            }

            IndexedLanguage language = languageFor(file);
            if (language == IndexedLanguage.UNKNOWN) {
                currentFiles.put(relative, fileRecord(
                    project.getId(),
                    relative,
                    language,
                    hash,
                    scan.getFileSize(file),
                    null,
                    List.of(),
                    List.of(),
                    IndexedFileStatus.UNSUPPORTED
                ));
                issues.add(new CodeIndexIssue(
                    CodeIndexIssue.Code.UNSUPPORTED_FILE,
                    CodeIndexIssue.Severity.WARNING,
                    relative,
                    "File type is not supported by the code index.",
                    true,
                    project.getId()
                ));
                partial = true;
                continue;
            }

            ParsedSource parsed;
            try {
                parsed = SourceParserFactory.parse(language, content.get(), relative);
            } catch (RuntimeException e) {
                issues.add(new CodeIndexIssue(
                    CodeIndexIssue.Code.MALFORMED_SOURCE,
                    CodeIndexIssue.Severity.WARNING,
                    relative,
                    "Source could not be parsed safely.",
                    true,
                    project.getId()
                ));
                partial = true;
                continue;
            }
            if (parsed.isMalformed()) {
                issues.add(new CodeIndexIssue(
                    CodeIndexIssue.Code.MALFORMED_SOURCE,
                    CodeIndexIssue.Severity.WARNING,
                    relative,
                    "Source structure appears malformed.",
                    true,
                    project.getId()
                ));
                partial = true;
            }

            List<IndexedSymbol> fileSymbols = new ArrayList<>();
            List<String> symbolIds = new ArrayList<>();
            for (ParsedSymbol parsedSymbol : parsed.getSymbols()) {
                String symbolId = stableId(
                    project.getId(),
                    relative,
                    parsedSymbol.getQualifiedName()
                        + "\0"
                        + parsedSymbol.getSignature()
                );
                IndexedSymbol symbol = new IndexedSymbol(
                    symbolId,
                    project.getId(),
                    fileId(project.getId(), relative),
                    parsedSymbol.getName(),
                    parsedSymbol.getQualifiedName(),
                    parsedSymbol.getType(),
                    parsedSymbol.getStartLine(),
                    parsedSymbol.getEndLine(),
                    parsedSymbol.getParentQualifiedName(),
                    parsedSymbol.getSignature()
                );
                fileSymbols.add(symbol);
                symbolIds.add(symbolId);
            }
            symbols.addAll(fileSymbols);

            List<IndexedRelationship> fileRelationships = new ArrayList<>();
            for (ParsedRelationship parsedRelationship : parsed.getRelationships()) {
                String sourceSymbolId = symbolIds.stream()
                    .filter(id -> symbolById(fileSymbols, id).getQualifiedName()
                        .equals(parsedRelationship.getSourceQualifiedName()))
                    .findFirst()
                    .orElse(null);
                IndexedRelationship relationship = new IndexedRelationship(
                    stableId(
                        project.getId(),
                        relative,
                        parsedRelationship.getSourceQualifiedName()
                            + ":" + parsedRelationship.getTargetQualifiedName()
                            + ":" + parsedRelationship.getType()
                    ),
                    project.getId(),
                    sourceSymbolId,
                    parsedRelationship.getSourceQualifiedName(),
                    parsedRelationship.getTargetQualifiedName(),
                    parsedRelationship.getType()
                );
                fileRelationships.add(relationship);
            }
            relationships.addAll(fileRelationships);

            List<IndexedImport> imports = new ArrayList<>();
            for (ParsedImport parsedImport : parsed.getImports()) {
                imports.add(new IndexedImport(
                    parsedImport.getModule(),
                    parsedImport.isStaticImport()
                ));
            }
            currentFiles.put(relative, fileRecord(
                project.getId(),
                relative,
                language,
                hash,
                scan.getFileSize(file),
                parsed.getPackageDeclaration(),
                imports,
                symbolIds,
                parsed.isMalformed() ? IndexedFileStatus.PARTIAL : status
            ));
        }

        List<String> deletedFileNames = new ArrayList<>();
        if (!partial) {
            for (String relative : previousFiles.keySet()) {
                if (!currentFiles.containsKey(relative)) {
                    deletedFileNames.add(relative);
                }
            }
        }
        for (FileTraversalIssue issue : scan.getIssues()) {
            issues.add(mapTraversalIssue(issue, project.getId()));
        }

        IndexedProject indexedProject = new IndexedProject(
            project.getId(),
            project.getName(),
            project.getRelativePath(),
            project.getEcosystem(),
            partial ? CodeIndexStatus.PARTIAL : CodeIndexStatus.COMPLETE,
            project.isContainer(),
            new ArrayList<>(currentFiles.values()),
            symbols,
            relationships,
            issues
        );
        if (!partial && allowCommit) {
            try {
                store.save(projectRoot, indexedProject, loaded.generation());
            } catch (IOException | SecurityException e) {
                issues.add(new CodeIndexIssue(
                    CodeIndexIssue.Code.INDEX_STORAGE_FAILED,
                    CodeIndexIssue.Severity.ERROR,
                    project.getRelativePath(),
                    "The local code index could not be saved safely: " + e.getMessage(),
                    false,
                    project.getId()
                ));
                return outcome(failedProject(project, issues), issues, List.of(), List.of(),
                    List.of(), List.of());
            }
        }
        return outcome(
            indexedProject,
            issues,
            newFileNames,
            changedFileNames,
            unchangedFileNames,
            deletedFileNames
        );
    }

    private IndexedProject failedProject(
        DiscoveredProject project,
        List<CodeIndexIssue> issues
    ) {
        return new IndexedProject(
            project.getId(),
            project.getName(),
            project.getRelativePath(),
            project.getEcosystem(),
            CodeIndexStatus.FAILED,
            project.isContainer(),
            List.of(),
            List.of(),
            List.of(),
            issues
        );
    }

    private IndexedProject projectWithStatus(
        IndexedProject project,
        CodeIndexStatus status
    ) {
        return new IndexedProject(
            project.getId(),
            project.getName(),
            project.getRelativePath(),
            project.getEcosystem(),
            status,
            project.isContainer(),
            project.getFiles(),
            project.getSymbols(),
            project.getRelationships(),
            project.getIssues()
        );
    }

    private ProjectIndexOutcome outcome(
        IndexedProject project,
        List<CodeIndexIssue> issues,
        List<String> newFiles,
        List<String> changedFiles,
        List<String> unchangedFiles,
        List<String> deletedFiles
    ) {
        return new ProjectIndexOutcome(
            project,
            issues,
            newFiles,
            changedFiles,
            unchangedFiles,
            deletedFiles
        );
    }

    private IndexedFile fileRecord(
        String projectId,
        String relative,
        IndexedLanguage language,
        String hash,
        long size,
        String packageDeclaration,
        List<IndexedImport> imports,
        List<String> symbolIds,
        IndexedFileStatus status
    ) {
        return new IndexedFile(
            fileId(projectId, relative),
            projectId,
            relative,
            language,
            hash,
            size,
            packageDeclaration,
            imports,
            symbolIds,
            status
        );
    }

    private Map<String, IndexedFile> filesByRelativePath(IndexedProject project) {
        Map<String, IndexedFile> result = new HashMap<>();
        for (IndexedFile file : project.getFiles()) {
            result.put(file.getRelativePath(), file);
        }
        return result;
    }

    private List<IndexedSymbol> symbolsFor(
        IndexedFile file,
        IndexedProject project
    ) {
        List<IndexedSymbol> result = new ArrayList<>();
        for (IndexedSymbol symbol : project.getSymbols()) {
            if (file.getSymbolIds().contains(symbol.getId())) {
                result.add(symbol);
            }
        }
        return result;
    }

    private List<IndexedRelationship> relationshipsFor(
        IndexedFile file,
        IndexedProject project
    ) {
        List<IndexedRelationship> result = new ArrayList<>();
        for (IndexedRelationship relationship : project.getRelationships()) {
            if (file.getSymbolIds().contains(relationship.getSourceSymbolId())) {
                result.add(relationship);
            }
        }
        return result;
    }

    private IndexedSymbol symbolById(
        List<IndexedSymbol> symbols,
        String id
    ) {
        for (IndexedSymbol symbol : symbols) {
            if (symbol.getId().equals(id)) return symbol;
        }
        throw new IllegalStateException("Indexed symbol not found.");
    }

    private IndexedLanguage languageFor(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".java")) return IndexedLanguage.JAVA;
        if (name.endsWith(".js") || name.endsWith(".jsx")
            || name.endsWith(".mjs") || name.endsWith(".cjs")) {
            return IndexedLanguage.JAVASCRIPT;
        }
        if (name.endsWith(".ts") || name.endsWith(".tsx")) {
            return IndexedLanguage.TYPESCRIPT;
        }
        if (name.endsWith(".py")) return IndexedLanguage.PYTHON;
        if (name.endsWith(".go")) return IndexedLanguage.GO;
        if (name.endsWith(".kt") || name.endsWith(".kts")) {
            return IndexedLanguage.KOTLIN;
        }
        if (name.endsWith(".cs")) return IndexedLanguage.CSHARP;
        return IndexedLanguage.UNKNOWN;
    }

    private boolean isNonSourceMetadata(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.equals("pom.xml")
            || name.equals("package.json")
            || name.equals("pyproject.toml")
            || name.equals("setup.cfg")
            || name.equals("pipfile")
            || name.equals("requirements.txt")
            || name.equals("go.mod")
            || name.equals("gemfile")
            || name.equals("composer.json")
            || name.equals("mix.exs")
            || name.equals("pubspec.yaml")
            || name.equals("build.gradle")
            || name.equals("build.gradle.kts")
            || name.equals("settings.gradle")
            || name.equals("settings.gradle.kts")
            || name.equals("cargo.toml")
            || name.equals("pnpm-workspace.yaml")
            || name.equals("readme.md")
            || name.equals("license")
            || name.equals("dockerfile")) {
            return true;
        }
        return name.endsWith(".xml")
            || name.endsWith(".json")
            || name.endsWith(".toml")
            || name.endsWith(".yaml")
            || name.endsWith(".yml")
            || name.endsWith(".ini")
            || name.endsWith(".cfg")
            || name.endsWith(".properties")
            || name.endsWith(".lock")
            || name.endsWith(".md")
            || name.endsWith(".txt")
            || name.endsWith(".sln")
            || name.endsWith(".csproj")
            || name.endsWith(".gradle");
    }

    private boolean isBinaryContent(String content) {
        if (content.indexOf('\0') >= 0) {
            return true;
        }
        int controlCharacters = 0;
        for (int i = 0; i < content.length(); i++) {
            char current = content.charAt(i);
            if (Character.isISOControl(current)
                && current != '\n' && current != '\r' && current != '\t') {
                controlCharacters++;
            }
        }
        return controlCharacters > 2
            && controlCharacters * 20 > content.length();
    }

    private CodeIndexIssue mapTraversalIssue(
        FileTraversalIssue issue,
        String projectId
    ) {
        CodeIndexIssue.Code code;
        switch (issue.getCode()) {
            case UNREADABLE_DIRECTORY:
            case UNREADABLE_FILE:
                code = CodeIndexIssue.Code.FILE_UNREADABLE;
                break;
            case INVALID_ENTRY:
                code = CodeIndexIssue.Code.INVALID_ENTRY;
                break;
            case SYMBOLIC_LINK_SKIPPED:
                code = CodeIndexIssue.Code.SYMBOLIC_LINK_SKIPPED;
                break;
            case OUTSIDE_ROOT:
                code = CodeIndexIssue.Code.OUTSIDE_ROOT;
                break;
            case SENSITIVE_FILE_SKIPPED:
                code = CodeIndexIssue.Code.SENSITIVE_FILE_SKIPPED;
                break;
            case MAX_DEPTH_REACHED:
                code = CodeIndexIssue.Code.MAX_DEPTH_REACHED;
                break;
            case MAX_DIRECTORIES_REACHED:
                code = CodeIndexIssue.Code.MAX_DIRECTORIES_REACHED;
                break;
            case MAX_FILES_REACHED:
                code = CodeIndexIssue.Code.MAX_FILES_REACHED;
                break;
            case MAX_TEXT_FILE_SIZE_EXCEEDED:
                code = CodeIndexIssue.Code.MAX_TEXT_FILE_SIZE_EXCEEDED;
                break;
            case MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED:
                code = CodeIndexIssue.Code.MAX_CUMULATIVE_TEXT_BYTES_EXCEEDED;
                break;
            case MAX_DURATION_REACHED:
                code = CodeIndexIssue.Code.MAX_DURATION_REACHED;
                break;
            default:
                code = CodeIndexIssue.Code.INVALID_ENTRY;
        }

        return new CodeIndexIssue(
            code,
            code == CodeIndexIssue.Code.SENSITIVE_FILE_SKIPPED
                ? CodeIndexIssue.Severity.INFO
                : CodeIndexIssue.Severity.WARNING,
            issue.getRelativePath(),
            issue.getMessage(),
            true,
            projectId
        );
    }

    private CodeIndexIssue mapDiscoveryIssue(ProjectDiscoveryIssue issue) {
        CodeIndexIssue.Severity severity;
        switch (issue.getSeverity()) {
            case INFO:
                severity = CodeIndexIssue.Severity.INFO;
                break;
            case ERROR:
                severity = CodeIndexIssue.Severity.ERROR;
                break;
            default:
                severity = CodeIndexIssue.Severity.WARNING;
        }
        return new CodeIndexIssue(
            CodeIndexIssue.Code.DISCOVERY_ISSUE,
            severity,
            issue.getRelativePath(),
            issue.getMessage(),
            issue.canContinue(),
            issue.getRelatedProjectId()
        );
    }

    private Path canonicalRoot(Path selectedRoot) throws IOException {
        if (selectedRoot == null) {
            throw new IOException("Selected root is required.");
        }
        Path root = rootCanonicalizer.canonicalize(selectedRoot);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Selected root is not a directory.");
        }
        return root;
    }

    private static Path canonicalizeRoot(Path selectedRoot) throws IOException {
        Path root = selectedRoot.toAbsolutePath().normalize()
            .toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Selected root is not a directory.");
        }
        return root;
    }

    private Path projectRoot(Path canonicalRoot, String relativePath)
        throws IOException, InvalidPathException {
        Path relative = Path.of(relativePath);
        if (relative.isAbsolute()) {
            throw new IOException("Discovered project path is not relative.");
        }
        Path root = canonicalRoot.resolve(relative).normalize();
        if (!root.startsWith(canonicalRoot)) {
            throw new IOException("Discovered project path is outside the scan root.");
        }
        Path realRoot = root.toRealPath();
        if (!realRoot.startsWith(canonicalRoot) || !Files.isDirectory(realRoot)) {
            throw new IOException("Discovered project root is not accessible.");
        }
        return realRoot;
    }

    private CodeIndexResult result(
        CodeIndexStatus status,
        Instant startedAt,
        List<IndexedProject> projects,
        List<CodeIndexIssue> issues,
        List<String> newFiles,
        List<String> changedFiles,
        List<String> unchangedFiles,
        List<String> deletedFiles
    ) {
        return result(
            status,
            startedAt,
            projects,
            issues,
            newFiles,
            changedFiles,
            unchangedFiles,
            deletedFiles,
            List.of()
        );
    }

    private CodeIndexResult result(
        CodeIndexStatus status,
        Instant startedAt,
        List<IndexedProject> projects,
        List<CodeIndexIssue> issues,
        List<String> newFiles,
        List<String> changedFiles,
        List<String> unchangedFiles,
        List<String> deletedFiles,
        List<CodeIndexFileChange> fileChanges
    ) {
        Instant endedAt = clock.instant();
        return new CodeIndexResult(
            status,
            startedAt,
            endedAt,
            Duration.between(startedAt, endedAt).toMillis(),
            projects,
            issues,
            newFiles,
            changedFiles,
            unchangedFiles,
            deletedFiles,
            fileChanges
        );
    }

    public List<IndexedFile> searchFiles(String projectId, String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String normalized = query.toLowerCase(Locale.ROOT);
        List<IndexedFile> result = new ArrayList<>();
        for (IndexedProject project : projects(projectId)) {
            for (IndexedFile file : project.getFiles()) {
                if (file.getRelativePath().toLowerCase(Locale.ROOT).contains(normalized)) {
                    result.add(file);
                }
            }
        }
        result.sort(
            Comparator.comparing(IndexedFile::getProjectId)
                .thenComparing(IndexedFile::getRelativePath)
        );
        return Collections.unmodifiableList(result);
    }

    public List<IndexedSymbol> searchSymbols(String projectId, String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String normalized = query.toLowerCase(Locale.ROOT);
        List<IndexedSymbol> result = new ArrayList<>();
        for (IndexedProject project : projects(projectId)) {
            for (IndexedSymbol symbol : project.getSymbols()) {
                if (symbol.getName().toLowerCase(Locale.ROOT).contains(normalized)
                    || symbol.getQualifiedName().toLowerCase(Locale.ROOT)
                        .contains(normalized)) {
                    result.add(symbol);
                }
            }
        }
        result.sort(
            Comparator.comparing(IndexedSymbol::getProjectId)
                .thenComparing(IndexedSymbol::getQualifiedName)
                .thenComparing(IndexedSymbol::getId)
        );
        return Collections.unmodifiableList(result);
    }

    public Optional<IndexedSymbol> findSymbol(
        String projectId,
        String qualifiedName
    ) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            return Optional.empty();
        }
        for (IndexedProject project : projects(projectId)) {
            for (IndexedSymbol symbol : project.getSymbols()) {
                if (symbol.getQualifiedName().equals(qualifiedName)) {
                    return Optional.of(symbol);
                }
            }
        }
        return Optional.empty();
    }

    public List<IndexedImport> listImports(String projectId, String relativePath) {
        if (projectId == null || projectId.isBlank()
            || relativePath == null || relativePath.isBlank()) {
            return List.of();
        }
        for (IndexedProject project : projects(projectId)) {
            for (IndexedFile file : project.getFiles()) {
                if (file.getRelativePath().equals(relativePath)) {
                    return file.getImports();
                }
            }
        }
        return List.of();
    }

    public List<IndexedFile> findFilesImporting(
        String projectId,
        String module
    ) {
        if (module == null || module.isBlank()) {
            return List.of();
        }
        String normalized = ParserSupport.normalizeModule(module);
        List<IndexedFile> result = new ArrayList<>();
        for (IndexedProject project : projects(projectId)) {
            for (IndexedFile file : project.getFiles()) {
                boolean matches = file.getImports().stream()
                    .anyMatch(indexedImport ->
                        ParserSupport.normalizeModule(indexedImport.getModule())
                            .equals(normalized)
                    );
                if (matches) result.add(file);
            }
        }
        result.sort(
            Comparator.comparing(IndexedFile::getProjectId)
                .thenComparing(IndexedFile::getRelativePath)
        );
        return Collections.unmodifiableList(result);
    }

    public List<IndexedRelationship> lookupRelationships(
        String projectId,
        String qualifiedName
    ) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            return List.of();
        }
        List<IndexedRelationship> result = new ArrayList<>();
        for (IndexedProject project : projects(projectId)) {
            for (IndexedRelationship relationship : project.getRelationships()) {
                if (relationship.getSourceQualifiedName().equals(qualifiedName)
                    || relationship.getTargetQualifiedName().equals(qualifiedName)) {
                    result.add(relationship);
                }
            }
        }
        result.sort(
            Comparator.comparing(IndexedRelationship::getProjectId)
                .thenComparing(IndexedRelationship::getSourceQualifiedName)
                .thenComparing(IndexedRelationship::getTargetQualifiedName)
                .thenComparing(relationship -> relationship.getType().name())
                .thenComparing(IndexedRelationship::getId)
        );
        return Collections.unmodifiableList(result);
    }

    private List<IndexedProject> projects(String projectId) {
        if (projectId == null) {
            List<IndexedProject> result = new ArrayList<>(previousIndexes.values());
            result.sort(Comparator.comparing(IndexedProject::getId));
            return result;
        }
        if (projectId.isBlank()) {
            return List.of();
        }
        IndexedProject project = previousIndexes.get(projectId);
        return project == null ? List.of() : List.of(project);
    }

    private String stableId(String projectId, String relativePath, String symbol) {
        return "idx-" + sha256(projectId + "\0" + relativePath + "\0" + symbol)
            .substring(0, 24);
    }

    private void reconcileCompleteDiscovery(ProjectDiscoveryResult discovery) {
        Set<String> discoveredIds = new HashSet<>();
        for (DiscoveredProject project : discovery.getProjects()) {
            discoveredIds.add(project.getId());
        }
        previousIndexes.keySet().removeIf(id -> !discoveredIds.contains(id));
        partialIndexes.keySet().removeIf(id -> !discoveredIds.contains(id));
    }

    private List<CodeIndexIssue> preservedIssues(
        IndexedProject previous,
        String relativePath,
        IndexedFileStatus status
    ) {
        CodeIndexIssue.Code code = status == IndexedFileStatus.PARTIAL
            ? CodeIndexIssue.Code.MALFORMED_SOURCE
            : CodeIndexIssue.Code.UNSUPPORTED_FILE;
        for (CodeIndexIssue issue : previous.getIssues()) {
            if (issue.getCode() == code
                && relativePath.equals(issue.getRelativePath())) {
                return List.of(issue);
            }
        }
        return List.of(new CodeIndexIssue(
            code,
            CodeIndexIssue.Severity.WARNING,
            relativePath,
            status == IndexedFileStatus.PARTIAL
                ? "Source structure appears malformed."
                : "File type is not supported by the code index.",
            true,
            previous.getId()
        ));
    }

    private void addFileChanges(
        String projectId,
        List<String> newFiles,
        List<String> changedFiles,
        List<String> unchangedFiles,
        List<String> deletedFiles,
        List<CodeIndexFileChange> target
    ) {
        for (String path : newFiles) {
            target.add(new CodeIndexFileChange(
                projectId,
                path,
                CodeIndexFileChange.Type.NEW
            ));
        }
        for (String path : changedFiles) {
            target.add(new CodeIndexFileChange(
                projectId,
                path,
                CodeIndexFileChange.Type.CHANGED
            ));
        }
        for (String path : unchangedFiles) {
            target.add(new CodeIndexFileChange(
                projectId,
                path,
                CodeIndexFileChange.Type.UNCHANGED
            ));
        }
        for (String path : deletedFiles) {
            target.add(new CodeIndexFileChange(
                projectId,
                path,
                CodeIndexFileChange.Type.DELETED
            ));
        }
    }

    private String fileId(String projectId, String relativePath) {
        return "file-" + sha256(projectId + "\0" + relativePath).substring(0, 24);
    }

    private String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte current : digest) {
                result.append(String.format(Locale.ROOT, "%02x", current & 0xff));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable.", e);
        }
    }

    private static final class ProjectIndexOutcome {
        private final IndexedProject project;
        private final List<CodeIndexIssue> issues;
        private final List<String> newFiles;
        private final List<String> changedFiles;
        private final List<String> unchangedFiles;
        private final List<String> deletedFiles;

        private ProjectIndexOutcome(
            IndexedProject project,
            List<CodeIndexIssue> issues,
            List<String> newFiles,
            List<String> changedFiles,
            List<String> unchangedFiles,
            List<String> deletedFiles
        ) {
            this.project = project;
            this.issues = issues;
            this.newFiles = newFiles;
            this.changedFiles = changedFiles;
            this.unchangedFiles = unchangedFiles;
            this.deletedFiles = deletedFiles;
        }
    }

    @FunctionalInterface
    interface RootCanonicalizer {
        Path canonicalize(Path selectedRoot) throws IOException;
    }
}
