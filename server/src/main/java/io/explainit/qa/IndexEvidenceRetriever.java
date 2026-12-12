package io.explainit.qa;

import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.IndexedFile;
import io.explainit.indexing.IndexedProject;
import io.explainit.indexing.IndexedRelationship;
import io.explainit.indexing.IndexedSymbol;
import io.explainit.indexing.VerifiedSource;
import io.explainit.discovery.DiscoveredProject;
import io.explainit.discovery.DiscoveryStatus;
import io.explainit.discovery.ProjectDiscoveryResult;
import io.explainit.discovery.ProjectDiscoveryService;
import io.explainit.util.FileScanResult;
import io.explainit.util.FileTraversal;
import java.io.IOException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class IndexEvidenceRetriever implements EvidenceRetriever {
    private static final int MAX_FILES = 128;
    private static final long MAX_BYTES = 16L * 1024 * 1024;
    private static final int MAX_SNIPPETS = 6;
    private static final int MAX_LINE_CHARS = 240;
    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9_]+");
    private static final Set<String> STOP_WORDS = Set.of(
        "the", "and", "for", "from", "how", "does", "what", "where", "which", "this",
        "that", "work", "with", "should", "would", "could", "add", "new", "are", "using",
        "use", "was", "have", "has", "about", "explain", "project", "file", "files",
        "class", "classes", "method", "methods", "configured");
    private final CodeIndexService index;

    public IndexEvidenceRetriever(CodeIndexService index) {
        this.index = index;
    }

    @Override
    public Result retrieve(Path projectDirectory, String question) throws IOException {
        if (question == null || question.isBlank() || question.length() > 2000) {
            throw new IllegalArgumentException("Question must contain 1 to 2000 characters.");
        }
        IndexedProject project;
        Path root;
        try {
            project = index.restoreProject(projectDirectory).orElseThrow(() ->
                new IndexUnavailableException("No index exists for this project."));
            root = projectDirectory.toAbsolutePath().normalize().toRealPath(LinkOption.NOFOLLOW_LINKS);
        } catch (IndexUnavailableException e) {
            throw e;
        } catch (IOException | SecurityException e) {
            throw new IndexUnavailableException("The project index could not be loaded safely.", e);
        }
        ProjectDiscoveryResult discovery = new ProjectDiscoveryService().discover(root);
        if (discovery.getStatus() != DiscoveryStatus.COMPLETE) {
            throw new IndexUnavailableException("Project ownership could not be verified completely.");
        }
        DiscoveredProject currentProject = discovery.getProjects().stream()
            .filter(value -> ".".equals(value.getRelativePath()) && value.isAnalyzable())
            .findFirst().orElseThrow(() -> new IndexUnavailableException(
                "The indexed project root is no longer an analyzable project."));
        List<Path> excludedSubtrees = currentProject.getOwnedFileScopeBoundaries().stream()
            .map(Path::of).toList();
        Set<String> questionTerms = words(question);
        questionTerms.removeAll(STOP_WORDS);
        questionTerms.removeIf(value -> value.length() < 3 && !value.equals("db"));
        boolean broad = EvidenceFilter.isBroad(question);
        if (questionTerms.isEmpty() && !broad) return new Result(List.of(), List.of());
        boolean termsLimited = questionTerms.size() > 32;
        Set<String> original = termsLimited
            ? new LinkedHashSet<>(questionTerms.stream().limit(32).toList()) : questionTerms;
        Set<String> terms = expand(original);
        boolean architectureQuestion = isStructureQuestion(question);

        Map<String, List<IndexedSymbol>> symbols = new HashMap<>();
        Map<String, List<IndexedRelationship>> relationships = new HashMap<>();
        for (IndexedSymbol symbol : project.getSymbols()) {
            symbols.computeIfAbsent(symbol.getFileId(), unused -> new ArrayList<>()).add(symbol);
        }
        Map<String, String> symbolFiles = new HashMap<>();
        for (IndexedSymbol symbol : project.getSymbols()) symbolFiles.put(symbol.getId(), symbol.getFileId());
        for (IndexedRelationship relationship : project.getRelationships()) {
            String fileId = symbolFiles.get(relationship.getSourceSymbolId());
            if (fileId != null) {
                relationships.computeIfAbsent(fileId, unused -> new ArrayList<>()).add(relationship);
            }
        }
        List<Candidate> files = new ArrayList<>();
        boolean ownershipChanged = false;
        // For broad questions, the files that declare the most are a good place to start.
        Set<String> largest = !broad ? Set.of() : symbols.entrySet().stream()
            .sorted(Comparator.<Map.Entry<String, List<IndexedSymbol>>>comparingInt(entry -> entry.getValue().size())
                .reversed().thenComparing(Map.Entry::getKey))
            .limit(5).map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
        for (IndexedFile file : project.getFiles()) {
            if (broad && EvidenceFilter.excluded(file.getRelativePath(), question)) continue;
            Path relative = Path.of(file.getRelativePath().replace('/', java.io.File.separatorChar));
            if (excludedSubtrees.stream().anyMatch(relative::startsWith)) {
                ownershipChanged = true;
                continue;
            }
            StringBuilder metadata = new StringBuilder(file.getRelativePath());
            file.getImports().forEach(value -> metadata.append(' ').append(value.getModule()));
            symbols.getOrDefault(file.getId(), List.of()).forEach(value ->
                metadata.append(' ').append(value.getQualifiedName()).append(' ').append(value.getSignature()));
            relationships.getOrDefault(file.getId(), List.of()).forEach(value ->
                metadata.append(' ').append(value.getSourceQualifiedName())
                    .append(' ').append(value.getTargetQualifiedName()).append(' ').append(value.getType()));
            int structuralScore = architectureQuestion
                ? Math.min(3, file.getImports().size())
                    + Math.min(3, symbols.getOrDefault(file.getId(), List.of()).size())
                    + Math.min(3, relationships.getOrDefault(file.getId(), List.of()).size())
                : 0;
            int entryScore = architectureQuestion ? structurePriority(file.getRelativePath()) : 0;
            int broadScore = broad ? broadBoost(file.getRelativePath()) + (largest.contains(file.getId()) ? 4 : 0) : 0;
            files.add(new Candidate(file, score(words(metadata.toString()), original, terms)
                + structuralScore + entryScore + broadScore));
        }
        files.sort(Comparator.comparingInt(Candidate::score).reversed()
            .thenComparing(value -> value.file().getRelativePath()));

        List<RankedSnippet> matches = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (project.getStatus() == io.explainit.indexing.CodeIndexStatus.PARTIAL) {
            warnings.add("Index is partial (" + project.getSkippedFileCount() + " files skipped)");
        }
        warnings.add("Only indexed files were searched; reindex after adding files.");
        if (termsLimited) warnings.add("Search used only the first 32 distinct question terms.");
        if (ownershipChanged) warnings.add("Project ownership changed; rerun index.");
        boolean stale = false;
        long bytes = 0;
        int examined = 0;
        for (Candidate candidate : files) {
            if (examined >= MAX_FILES || candidate.file().getSize() > MAX_BYTES - bytes) {
                warnings.add("Search was limited to a bounded subset of indexed files.");
                break;
            }
            examined++;
            bytes += candidate.file().getSize();
            String text;
            try {
                text = VerifiedSource.read(root, candidate.file());
            } catch (IOException | SecurityException e) {
                stale = true;
                continue;
            }
            String[] lines = text.split("\n", -1);
            int bestLine = -1;
            int bestScore = 0;
            for (int i = 0; i < lines.length; i++) {
                int lineScore = score(words(lines[i]), original, terms);
                if (lineScore > bestScore) {
                    bestScore = lineScore;
                    bestLine = i;
                }
            }
            if (bestLine < 0 && candidate.score() == 0) continue;
            if (bestLine < 0) {
                List<IndexedSymbol> fileSymbols = symbols.getOrDefault(candidate.file().getId(), List.of());
                if (architectureQuestion) {
                    for (int i = 0; i < lines.length && bestLine < 0; i++) {
                        String line = lines[i];
                        if (candidate.file().getImports().stream()
                            .anyMatch(value -> line.contains(value.getModule()))) bestLine = i;
                    }
                }
                if (bestLine < 0) {
                    bestLine = fileSymbols.stream()
                        .max(Comparator.comparingInt(value -> score(words(value.getQualifiedName()), original, terms)))
                        .map(value -> value.getStartLine() - 1).orElse(0);
                }
                if (bestLine < 0 || bestLine >= lines.length) {
                    stale = true;
                    continue;
                }
            }
            int lastLine = lines.length;
            if (lastLine > 1 && lines[lastLine - 1].isEmpty()) lastLine--;
            if (bestLine >= lastLine) continue;
            int start = Math.max(0, bestLine - 4);
            int end = Math.min(lastLine - 1, bestLine + 4);
            StringBuilder content = new StringBuilder();
            for (int i = start; i <= end; i++) {
                String line = lines[i].endsWith("\r") ? lines[i].substring(0, lines[i].length() - 1) : lines[i];
                if (line.length() > MAX_LINE_CHARS) {
                    line = line.substring(0, MAX_LINE_CHARS) + Snippet.TRUNCATION_MARKER;
                }
                content.append(i + 1).append(": ").append(line).append('\n');
            }
            matches.add(new RankedSnippet(candidate.score() + bestScore,
                new Snippet(candidate.file().getRelativePath(), start + 1, end + 1, content.toString())));
        }
        if (architectureQuestion) {
            FileScanResult live = FileTraversal.defaults().scan(root, excludedSubtrees);
            Set<String> indexedPaths = new HashSet<>();
            project.getFiles().forEach(file -> indexedPaths.add(file.getRelativePath()));
            for (Path path : live.getFiles()) {
                String relative = live.relativePath(path);
                int priority = structurePriority(relative);
                if (priority == 0 || indexedPaths.contains(relative) || EvidenceFilter.excluded(relative, question)
                    || !(isRootManifest(relative) || relative.startsWith("src/pages/") && relative.endsWith(".astro"))) {
                    continue;
                }
                var content = live.readTextFile(path);
                if (content.isEmpty()) continue;
                String[] lines = content.get().split("\n", -1);
                int count = lines.length;
                if (count > 1 && lines[count - 1].isEmpty()) count--;
                if (count == 0 || count == 1 && lines[0].isEmpty()) continue;
                int focus = 0;
                if (isRootManifest(relative)) {
                    for (int i = 0; i < count; i++) {
                        if (lines[i].matches(".*[\"'](?:scripts|main|bin)[\"']\\s*:.*")
                            || lines[i].contains("<artifactId>")) {
                            focus = i;
                            break;
                        }
                    }
                }
                int start = Math.max(0, focus - 1);
                int end = Math.min(count - 1, start + 8);
                StringBuilder excerpt = new StringBuilder();
                for (int i = start; i <= end; i++) {
                    String line = lines[i].endsWith("\r") ? lines[i].substring(0, lines[i].length() - 1) : lines[i];
                    if (line.length() > MAX_LINE_CHARS) {
                        line = line.substring(0, MAX_LINE_CHARS) + Snippet.TRUNCATION_MARKER;
                    }
                    excerpt.append(i + 1).append(": ").append(line).append('\n');
                }
                matches.add(new RankedSnippet(priority, new Snippet(relative, start + 1, end + 1,
                    excerpt.toString())));
            }
            if (live.isPartial()) warnings.add("Some live manifest or entry-file evidence could not be inspected.");
            warnings.add("Manifest and unsupported entry-file excerpts are read live and are not indexed.");
        }
        if (broad) readmeIntroduction(root, architectureQuestion ? 130 : 12).ifPresent(matches::add);
        if (stale) warnings.add("Some indexed files changed or could not be read safely; rerun index.");
        matches.sort(Comparator.comparingInt(RankedSnippet::score).reversed()
            .thenComparing(value -> value.snippet().path()));
        return new Result(matches.stream().limit(MAX_SNIPPETS).map(RankedSnippet::snippet).toList(), warnings);
    }

    private static int broadBoost(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        String name = lower.substring(lower.lastIndexOf('/') + 1);
        if (name.equals("pom.xml") || name.equals("package.json") || name.startsWith("build.gradle")) return 8;
        if (name.matches("(main|index|app|server|application|.*application|.*cli)\\.[a-z0-9]+")) return 6;
        if (name.matches(".*(config|configuration|settings|properties)\\.[a-z0-9]+") || name.endsWith(".toml")
            || name.endsWith(".yml") || name.endsWith(".yaml")) return 4;
        return 0;
    }

    /** The first paragraph of README.md, read live, as ordinary evidence. */
    private static java.util.Optional<RankedSnippet> readmeIntroduction(Path root, int score) throws IOException {
        Path readme = root.resolve("README.md");
        if (!java.nio.file.Files.isRegularFile(readme, LinkOption.NOFOLLOW_LINKS)
            || java.nio.file.Files.size(readme) > 1024 * 1024) return java.util.Optional.empty();
        String[] lines = new String(java.nio.file.Files.readAllBytes(readme), java.nio.charset.StandardCharsets.UTF_8)
            .split("\r?\n");
        int start = 0;
        while (start < lines.length && !lines[start].matches("\\s*[A-Za-z].*")) start++;
        if (start == lines.length) return java.util.Optional.empty();
        StringBuilder content = new StringBuilder();
        int end = start;
        for (int i = start; i < lines.length && i < start + 6 && !lines[i].isBlank(); i++) {
            String line = lines[i].length() > MAX_LINE_CHARS
                ? lines[i].substring(0, MAX_LINE_CHARS) + Snippet.TRUNCATION_MARKER : lines[i];
            content.append(i + 1).append(": ").append(line).append('\n');
            end = i;
        }
        return java.util.Optional.of(new RankedSnippet(score,
            new Snippet("README.md", start + 1, end + 1, content.toString())));
    }

    static boolean isStructureQuestion(String question) {
        Set<String> terms = words(question);
        return terms.contains("architecture") || terms.contains("entrypoint") || terms.contains("entrypoints")
            || terms.contains("entry") && (terms.contains("point") || terms.contains("points"));
    }

    private static boolean isRootManifest(String path) {
        return path.equals("package.json") || path.equals("pom.xml");
    }

    private static int structurePriority(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (isRootManifest(lower)) return 120;
        if (!lower.contains("/") && lower.matches("(astro|vite|next)\\.config\\.[a-z0-9]+")) return 110;
        if (lower.matches("(src/)?pages/index\\.[a-z0-9]+")) return 105;
        if (lower.matches("(src/)?pages/\\[\\.\\.\\.[^/]+\\]\\.[a-z0-9]+")) return 104;
        if (lower.matches("(src/)?pages/[^/]+\\.astro")) return 101;
        if (lower.matches("(src/)?(main|index|app|server)\\.[a-z0-9]+")) return 100;
        if (lower.startsWith("src/pages/") || lower.startsWith("src/routes/")
            || lower.startsWith("routes/")) return 90;
        return 0;
    }

    private static Set<String> words(String text) {
        Set<String> values = new LinkedHashSet<>();
        Matcher whole = WORD.matcher(text);
        while (whole.find()) values.add(whole.group().toLowerCase(Locale.ROOT));
        Matcher split = WORD.matcher(text.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replace('_', ' '));
        while (split.find()) values.add(split.group().toLowerCase(Locale.ROOT));
        return values;
    }

    private static Set<String> expand(Set<String> original) {
        Set<String> result = new HashSet<>(original);
        for (String token : original) {
            switch (token) {
                case "authentication", "authenticate", "auth", "login" ->
                    result.addAll(Set.of("authentication", "authenticate", "auth", "login", "security", "password"));
                case "database", "db" ->
                    result.addAll(Set.of("database", "db", "datasource", "repository", "jdbc"));
                case "endpoint", "api", "route" ->
                    result.addAll(Set.of("endpoint", "api", "controller", "route", "mapping"));
                case "request", "lifecycle" ->
                    result.addAll(Set.of("request", "lifecycle", "controller", "handler", "filter", "middleware"));
                default -> { }
            }
        }
        return result;
    }

    private static int score(Set<String> values, Set<String> original, Set<String> terms) {
        int score = 0;
        for (String term : terms) {
            if (values.contains(term)) score += original.contains(term) ? 3 : 1;
        }
        return score;
    }

    private record Candidate(IndexedFile file, int score) { }
    private record RankedSnippet(int score, Snippet snippet) { }
}
