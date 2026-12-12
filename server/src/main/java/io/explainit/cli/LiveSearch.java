package io.explainit.cli;

import io.explainit.qa.MapAnswers;
import io.explainit.util.FileScanResult;
import io.explainit.util.FileTraversal;
import io.explainit.util.FileTraversalPolicy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Keyword search over the files on disk, for questions nothing else covers. Needs no index. */
final class LiveSearch {
    private static final Pattern TEXT = Pattern.compile(
        "(?i).*(\\.(java|kt|js|jsx|ts|tsx|py|go|cs|rs|md|ya?ml|xml|properties|toml|gradle|html|css)"
        + "|(^|/)(package|manifest)\\.json|(^|/)requirements\\.txt)");
    private static final Pattern SKIPPED = Pattern.compile("(?i)(^|/)(\\.[^/]*|node_modules|target|build|dist|out"
        + "|coverage|vendor|generated|test|tests|__tests__|scripts?|tools)(/)"
        + "|(^|/)\\.|(Test|Tests)\\.(java|kt|cs)$|\\.(test|spec)\\.[a-z]+$|(^|/)(package-lock\\.json|yarn\\.lock"
        + "|pnpm-lock\\.yaml)$|\\.min\\.(js|css)$");
    private static final long MAX_BYTES = 1024 * 1024;
    private static final int MAX_FILES = 3000;

    private record Hit(String path, int score, int stems, List<String> lines) { }

    record Result(String text, boolean strong, boolean readable) { }

    private LiveSearch() { }

    static Result run(Path folder, String question) throws IOException {
        List<String> stems = MapAnswers.stems(question);
        FileScanResult files = new FileTraversal(FileTraversalPolicy.defaults()).scan(folder);
        List<Hit> hits = new ArrayList<>();
        int readable = 0;
        for (Path file : files.getFiles()) {
            String path = files.relativePath(file).replace('\\', '/');
            Path actual = folder.resolve(path);
            if (readable >= MAX_FILES || files.isSensitiveFile(file) || !TEXT.matcher(path).matches()
                || SKIPPED.matcher(path).find() || !Files.isRegularFile(actual, LinkOption.NOFOLLOW_LINKS)
                || Files.size(actual) > MAX_BYTES) continue;
            readable++;
            List<String> lines = new String(Files.readAllBytes(actual), StandardCharsets.UTF_8).lines().toList();
            // Minified bundles match every word and say nothing.
            if (lines.stream().anyMatch(line -> line.length() > 2000)) continue;
            boolean[] found = new boolean[stems.size()];
            List<String> matching = new ArrayList<>();
            int count = 0;
            for (int i = 0; i < lines.size(); i++) {
                String lower = lines.get(i).toLowerCase(Locale.ROOT);
                if (lower.strip().startsWith("import ")) continue;
                boolean any = false;
                for (int s = 0; s < stems.size(); s++) {
                    if (lower.contains(stems.get(s))) found[s] = any = true;
                }
                if (!any) continue;
                count++;
                if (matching.size() < 3) {
                    String shown = lines.get(i).strip().replaceAll("\\p{Cntrl}", " ");
                    matching.add((shown.length() > 90 ? shown.substring(0, 90) + "..." : shown)
                        + "  [" + path + ":" + (i + 1) + "-" + (i + 1) + "]");
                }
            }
            int distinct = 0;
            for (boolean value : found) if (value) distinct++;
            if (distinct > 0) hits.add(new Hit(path, distinct * 100 + Math.min(count, 20), distinct, matching));
        }
        if (hits.isEmpty()) return new Result(null, false, readable > 0);
        hits.sort(Comparator.comparingInt((Hit hit) -> -hit.score()).thenComparing(Hit::path));
        // One shared word out of several says little about what was asked.
        boolean strong = hits.get(0).stems() * 2 >= stems.size() && (stems.size() < 2 || hits.get(0).stems() >= 2);
        StringBuilder text = new StringBuilder(strong ? "Best matching files for \"" : "Closest match for \"")
            .append(String.join("\", \"", stems)).append("\":");
        hits.stream().limit(strong ? 3 : 1).forEach(hit -> hit.lines().forEach(line -> text.append("\n  ").append(line)));
        return new Result(text.toString(), strong, true);
    }
}
