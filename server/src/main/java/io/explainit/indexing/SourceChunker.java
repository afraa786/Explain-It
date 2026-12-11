package io.explainit.indexing;

import io.explainit.inference.LocalEmbedding;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

public final class SourceChunker {
    public static final int VERSION = 1;
    private static final int MAX_DOCUMENT_BYTES = 2048;
    private static final int MAX_LINES = 60;

    public record SourceChunk(String projectId, String relativePath, EmbeddingStore.Chunk chunk, String text) { }

    public List<SourceChunk> chunk(Path root, IndexedProject project) throws IOException {
        if (project.getStatus() != CodeIndexStatus.COMPLETE) {
            throw new IOException("Only a complete code index can be chunked.");
        }
        Map<String, List<IndexedSymbol>> symbols = new HashMap<>();
        for (IndexedSymbol symbol : project.getSymbols()) {
            symbols.computeIfAbsent(symbol.getFileId(), ignored -> new ArrayList<>()).add(symbol);
        }
        List<SourceChunk> result = new ArrayList<>();
        for (IndexedFile file : project.getFiles().stream()
            .sorted(Comparator.comparing(IndexedFile::getRelativePath)).toList()) {
            checkInterrupted();
            if (!project.getId().equals(file.getProjectId())) {
                throw new IOException("Indexed source belongs to a different project.");
            }
            String source = VerifiedSource.read(root, file);
            String[] lines = source.split("\n", -1);
            int count = lines.length > 1 && lines[lines.length - 1].isEmpty() ? lines.length - 1 : lines.length;
            TreeSet<Integer> boundaries = new TreeSet<>();
            boundaries.add(1);
            boundaries.add(count + 1);
            for (IndexedSymbol symbol : symbols.getOrDefault(file.getId(), List.of())) {
                if (!project.getId().equals(symbol.getProjectId()) || symbol.getStartLine() < 1
                    || symbol.getEndLine() < symbol.getStartLine() || symbol.getEndLine() > count) {
                    throw new IOException("Indexed symbol has an invalid source range.");
                }
                boundaries.add(symbol.getStartLine());
                boundaries.add(symbol.getEndLine() + 1);
            }
            String header = "File: " + file.getRelativePath() + "\n";
            int capacity = MAX_DOCUMENT_BYTES - bytes(header) - bytes(LocalEmbedding.Purpose.DOCUMENT.prefix());
            if (capacity < 4) throw new IOException("Indexed file path is too long for an embedding chunk.");
            List<Integer> points = List.copyOf(boundaries);
            int ordinal = 0;
            for (int region = 0; region + 1 < points.size(); region++) {
                StringBuilder content = new StringBuilder();
                int contentBytes = 0;
                int start = -1;
                int end = -1;
                for (int line = points.get(region); line < points.get(region + 1); line++) {
                    checkInterrupted();
                    String text = lines[line - 1] + ((line < count || source.endsWith("\n")) ? "\n" : "");
                    int lineBytes = bytes(text);
                    if (start != -1 && (contentBytes + lineBytes > capacity || line - start >= MAX_LINES)) {
                        add(result, project, file, header, content.toString(), start, end, ordinal++);
                        content.setLength(0);
                        contentBytes = 0;
                        start = -1;
                    }
                    if (lineBytes > capacity) {
                        int offset = 0;
                        while (offset < text.length()) {
                            checkInterrupted();
                            int next = offset;
                            int size = 0;
                            while (next < text.length()) {
                                int codePoint = text.codePointAt(next);
                                int length = Character.charCount(codePoint);
                                int encoded = codePoint <= 0x7f ? 1 : codePoint <= 0x7ff ? 2
                                    : codePoint <= 0xffff ? 3 : 4;
                                if (size + encoded > capacity) break;
                                size += encoded;
                                next += length;
                            }
                            if (next == offset) throw new IOException("A source character cannot fit in a chunk.");
                            add(result, project, file, header, text.substring(offset, next), line, line, ordinal++);
                            offset = next;
                        }
                    } else {
                        if (start == -1) start = line;
                        end = line;
                        content.append(text);
                        contentBytes += lineBytes;
                    }
                }
                if (start != -1) add(result, project, file, header, content.toString(), start, end, ordinal++);
            }
        }
        return List.copyOf(result);
    }

    private void add(List<SourceChunk> result, IndexedProject project, IndexedFile file, String header,
                     String text, int start, int end, int ordinal) {
        EmbeddingStore.Chunk chunk = new EmbeddingStore.Chunk(file.getId(), file.getHash(),
            "lines-" + start + "-" + end + "-" + ordinal, VERSION, start, end);
        result.add(new SourceChunk(project.getId(), file.getRelativePath(), chunk, header + text));
    }

    private static int bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Source chunking was interrupted.");
    }
}
