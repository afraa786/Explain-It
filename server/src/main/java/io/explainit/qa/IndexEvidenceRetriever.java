package io.explainit.qa;

import io.explainit.indexing.CodeIndexService;
import io.explainit.indexing.IndexedFile;
import io.explainit.indexing.IndexedProject;
import io.explainit.indexing.IndexedRelationship;
import io.explainit.indexing.IndexedSymbol;
import io.explainit.discovery.DiscoveredProject;
import io.explainit.discovery.DiscoveryStatus;
import io.explainit.discovery.ProjectDiscoveryResult;
import io.explainit.discovery.ProjectDiscoveryService;
import io.explainit.util.FileTraversalPolicy;
import io.explainit.util.SensitiveFilePolicy;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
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
    private static final int MAX_FILE_BYTES = (int) FileTraversalPolicy.defaults().getMaxTextFileBytes();
    private static final int MAX_SNIPPETS = 6;
    private static final int MAX_LINE_CHARS = 240;
    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9_]+");
    private static final Set<String> STOP_WORDS = Set.of(
        "the", "and", "for", "from", "how", "does", "what", "where", "which", "this",
        "that", "work", "with", "should", "would", "could", "add", "new", "are", "using",
        "use", "was", "have", "has", "about", "explain", "project", "file", "files",
        "class", "classes", "method", "methods", "configured");
    private final CodeIndexService index;
    private final SensitiveFilePolicy sensitive = new SensitiveFilePolicy();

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
                new IndexUnavailableException("No complete index exists for this project."));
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
        if (questionTerms.isEmpty()) return new Result(List.of(), List.of());
        boolean termsLimited = questionTerms.size() > 32;
        Set<String> original = termsLimited
            ? new LinkedHashSet<>(questionTerms.stream().limit(32).toList()) : questionTerms;
        Set<String> terms = expand(original);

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
        for (IndexedFile file : project.getFiles()) {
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
            files.add(new Candidate(file, score(words(metadata.toString()), original, terms)));
        }
        files.sort(Comparator.comparingInt(Candidate::score).reversed()
            .thenComparing(value -> value.file().getRelativePath()));

        List<RankedSnippet> matches = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        warnings.add("Only files in the last complete index were searched; reindex after adding files.");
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
                text = readVerified(root, candidate.file());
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
                bestLine = fileSymbols.stream()
                    .max(Comparator.comparingInt(value -> score(words(value.getQualifiedName()), original, terms)))
                    .map(value -> value.getStartLine() - 1).orElse(0);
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
                if (line.length() > MAX_LINE_CHARS) line = line.substring(0, MAX_LINE_CHARS) + " ...[truncated]";
                content.append(i + 1).append(": ").append(line).append('\n');
            }
            matches.add(new RankedSnippet(candidate.score() + bestScore,
                new Snippet(candidate.file().getRelativePath(), start + 1, end + 1, content.toString())));
        }
        if (stale) warnings.add("Some indexed files changed or could not be read safely; rerun index.");
        matches.sort(Comparator.comparingInt(RankedSnippet::score).reversed()
            .thenComparing(value -> value.snippet().path()));
        return new Result(matches.stream().limit(MAX_SNIPPETS).map(RankedSnippet::snippet).toList(), warnings);
    }

    private String readVerified(Path root, IndexedFile file) throws IOException {
        String relative = file.getRelativePath();
        if (relative.chars().anyMatch(Character::isISOControl) || relative.contains(":") || relative.contains("`")) {
            throw new IOException("Unsafe indexed path.");
        }
        Path path = Path.of(relative.replace('/', java.io.File.separatorChar));
        if (path.isAbsolute() || !path.normalize().equals(path) || path.startsWith("..")
            || sensitive.isSensitive(path)) throw new IOException("Unsafe indexed path.");
        Path current = root;
        for (Path part : path) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) throw new IOException("Symbolic link in indexed path.");
        }
        Path resolved = current.normalize();
        if (!resolved.startsWith(root) || !resolved.toRealPath().equals(resolved)
            || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Indexed file is outside the project.");
        }
        if (file.getSize() > MAX_FILE_BYTES) throw new IOException("Indexed file is too large.");
        byte[] content;
        try (InputStream input = Files.newInputStream(resolved, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            content = input.readNBytes((int) file.getSize() + 1);
        }
        if (content.length > MAX_FILE_BYTES || content.length != file.getSize()
            || !sha256(content).equals(file.getHash())) throw new IOException("Indexed file has changed.");
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content)).toString();
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable.", e);
        }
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
