package io.explainit.cli;

import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import io.explainit.qa.ProjectMap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.ObjectMapper;

/**
 * A fact sheet of a folder, and a few sentences a local model wrote from it alone. Both are kept
 * outside the folder. The sentences are labelled as unverified wherever they are shown, and no
 * answer waits for them.
 */
final class ProjectBrief {
    static final String LABEL = "AI-generated, unverified";
    private static final int MAX_BYTES = 3600;
    private static final String SYSTEM = """
        Write a 3 to 5 sentence plain-English brief of this software for a new developer. Use only the
        facts given. Name no language, framework, technology, file or feature that the facts do not
        name. No lists, no headings, no line numbers.""";

    record Stored(String facts, String brief) { }

    private ProjectBrief() { }

    /** Description, languages, frameworks, main files, start and a few central lines of every part. */
    static String factSheet(Path root, ProjectMap map) throws IOException {
        List<String> parts = ProjectParts.find(root, map);
        StringBuilder sheet = new StringBuilder("Folder: ").append(root.getFileName()).append('\n');
        ProjectParts.Fact about = ProjectParts.readme(root, "");
        if (about != null) sheet.append("It says: ").append(about.text()).append('\n');
        List<String> shown = new ArrayList<>(ProjectParts.several(root, parts) ? parts : List.of(""));
        if (shown.size() == 1) shown.addAll(parts);
        for (String part : shown) {
            List<ProjectMap.Source> files = ProjectParts.files(map, part, parts);
            sheet.append("\nPart ").append(part.isEmpty() ? "(root)" : part).append(":\n");
            ProjectParts.Fact description = ProjectParts.description(root, part, files);
            if (description != null) sheet.append("  description: ").append(description.text()).append('\n');
            sheet.append("  made of: ").append(join(ProjectParts.madeOf(root, part,
                PlainFiles.under(PlainFiles.list(root), part)))).append('\n');
            sheet.append("  main files: ").append(join(ProjectParts.mainFiles(files, 3))).append('\n');
            sheet.append("  starts at: ").append(join(ProjectParts.starts(root, part, files))).append('\n');
        }
        for (ProjectParts.Fact call : ProjectParts.calls(root, map, parts)) {
            sheet.append(call.text()).append('\n');
        }
        for (ProjectMap.Source source : map.core().stream().limit(3).toList()) {
            if (source.methods().isEmpty()) continue;
            List<String> lines = ProjectParts.lines(root.resolve(source.path()));
            int at = source.methods().get(0).line() - 1;
            sheet.append("\nFrom ").append(source.path()).append(":\n");
            lines.subList(Math.max(0, at), Math.min(lines.size(), at + 4)).forEach(line ->
                sheet.append("  ").append(ProjectParts.shorten(line.strip(), 80)).append('\n'));
        }
        byte[] bytes = sheet.toString().getBytes(StandardCharsets.UTF_8);
        return bytes.length <= MAX_BYTES ? sheet.toString()
            : sheet.substring(0, Math.min(sheet.length(), MAX_BYTES * sheet.length() / bytes.length));
    }

    private static String join(List<ProjectParts.Fact> facts) {
        return String.join(", ", facts.stream().map(ProjectParts.Fact::text).toList());
    }

    private static Path file(Path root) {
        return ProjectMap.cacheDirectory(root).resolve("brief.json");
    }

    /** The brief written earlier from the same facts, or null. */
    static String cached(Path root, String sheet) {
        try {
            Path file = file(root);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
            Stored stored = new ObjectMapper().readValue(Files.readString(file), Stored.class);
            return stored.facts().equals(sheet) ? withoutPreamble(stored.brief()) : null;
        } catch (IOException | tools.jackson.core.JacksonException e) {
            return null;
        }
    }

    /** A model often announces what it is about to write; that line is not part of the brief. */
    private static String withoutPreamble(String text) {
        return text.strip().replaceFirst(
            "(?i)^(?:(?:sure|okay|certainly)\\b[,!.]?\\s*)?(?:here(?:'s| is)|below is)\\b[^:]{0,120}:\\s*", "");
    }

    /** Sentences that name nothing the facts do not; null when fewer than two are left. */
    static String accept(String reply, String sheet) {
        if (reply == null) return null;
        List<String> kept = new ArrayList<>();
        for (String sentence : withoutPreamble(reply.replaceAll("\\p{Cntrl}+", " ")).split("(?<=[.!?])\\s+")) {
            if (kept.size() < 5 && ModelRewrite.accept(sentence.strip(), sheet) != null) kept.add(sentence.strip());
        }
        return kept.size() < 2 ? null : String.join(" ", kept);
    }

    /** Asks the model and stores what passes; silent when there is nothing to store. */
    static void write(Path root, String sheet, LocalInference model, String name) throws InterruptedException {
        try {
            String brief = accept(model.complete(name, List.of(
                new LocalInference.Message(LocalInference.Role.SYSTEM, SYSTEM),
                new LocalInference.Message(LocalInference.Role.USER, sheet))), sheet);
            if (brief == null) return;
            Files.createDirectories(file(root).getParent());
            Files.writeString(file(root), new ObjectMapper().writeValueAsString(new Stored(sheet, brief)));
        } catch (InferenceException | IOException | IllegalArgumentException e) {
            // The brief is optional; answers are built from the facts without it.
        }
    }
}
