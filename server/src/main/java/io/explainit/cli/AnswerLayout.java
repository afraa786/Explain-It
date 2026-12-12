package io.explainit.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How an answer looks on screen: a headline, short lines, aligned rows, and numbered citations
 * listed once at the end. It only rearranges what it is given. Plain ASCII punctuation and at most
 * {@value #WIDTH} columns, so it reads the same in CMD.
 */
final class AnswerLayout {
    static final String SOURCES = "Sources (read from project files, no model):";
    static final int WIDTH = 96;
    /** "[path:from-to]", as every part of the application writes a citation. */
    private static final Pattern CITATION = Pattern.compile(
        "\\[((?:[^\\[\\]\\n:]|\\[[^\\[\\]\\n:]*\\])+):(\\d+)-(\\d+)\\]");

    private final Map<String, Integer> numbers = new LinkedHashMap<>();
    private final List<Set<Integer>> lines = new ArrayList<>();
    private final StringBuilder body = new StringBuilder();

    /** The same text with each citation replaced by the number of its file. */
    String number(String text) {
        Matcher match = CITATION.matcher(text);
        StringBuilder result = new StringBuilder();
        while (match.find()) {
            int number = numbers.computeIfAbsent(match.group(1), path -> {
                lines.add(new TreeSet<>());
                return lines.size();
            });
            lines.get(number - 1).add(Integer.parseInt(match.group(2)));
            match.appendReplacement(result, "[" + number + "]");
        }
        match.appendTail(result);
        return result.toString();
    }

    /** One sentence or note, wrapped. */
    AnswerLayout text(String value) {
        wrap(number(plain(value)), "");
        return this;
    }

    /** At most {@code max} screen lines of sentences, each starting on its own line. */
    AnswerLayout summary(List<String> sentences, int max) {
        int start = body.length();
        sentences.forEach(this::text);
        String[] wrapped = body.substring(start).split("\n");
        if (wrapped.length > max) {
            body.setLength(start);
            body.append(String.join("\n", List.of(wrapped).subList(0, max))).append('\n');
        }
        return this;
    }

    AnswerLayout gap() {
        if (!body.isEmpty()) body.append('\n');
        return this;
    }

    /** A titled block of rows. Every cell but the last is padded so that columns line up. */
    AnswerLayout section(String title, List<List<String>> rows) {
        if (rows.isEmpty()) return this;
        gap();
        body.append(title).append('\n');
        List<List<String>> cells = rows.stream()
            .map(row -> row.stream().map(cell -> number(ascii(cell))).toList()).toList();
        int columns = cells.stream().mapToInt(List::size).max().orElse(0);
        int[] widths = new int[columns];
        for (List<String> row : cells) {
            for (int c = 0; c < row.size() - 1; c++) widths[c] = Math.max(widths[c], row.get(c).length());
        }
        for (List<String> row : cells) {
            StringBuilder line = new StringBuilder("  ");
            for (int c = 0; c < row.size() - 1; c++) {
                line.append(row.get(c)).append(" ".repeat(widths[c] - row.get(c).length() + 3));
            }
            line.append(row.get(row.size() - 1));
            body.append(line.toString().stripTrailing()).append('\n');
        }
        return this;
    }

    /** A block that is already laid out line by line. */
    AnswerLayout block(String value) {
        // Only documentation carries Markdown; in code the same characters mean something.
        value.lines().forEach(line -> wrap(number(line.contains(".md:") ? plain(line) : ascii(line)), "    "));
        return this;
    }

    String build() {
        StringBuilder text = new StringBuilder(body.toString().stripTrailing());
        if (!numbers.isEmpty()) {
            text.append("\n\n").append(SOURCES);
            numbers.forEach((path, number) -> {
                List<Integer> at = List.copyOf(lines.get(number - 1));
                text.append("\n  [").append(number).append("] ").append(path).append(':')
                    .append(String.join(",", at.stream().limit(4).map(String::valueOf).toList()))
                    .append(at.size() > 4 ? ",..." : "");
            });
        }
        return text.toString();
    }

    private void wrap(String value, String indent) {
        String line = value.stripTrailing();
        while (line.length() > WIDTH) {
            int at = line.lastIndexOf(' ', WIDTH);
            // A citation stays on the line of the words it belongs to.
            if (at > 0 && line.startsWith("[", at + 1)) at = line.lastIndexOf(' ', at - 1);
            if (at <= indent.length()) break;
            body.append(line, 0, at).append('\n');
            line = indent + line.substring(at + 1).stripLeading();
        }
        body.append(line).append('\n');
    }

    /** Markdown marks and typographic characters that a Windows console cannot show are removed. */
    static String plain(String value) {
        return ascii(value.replaceAll("!\\[[^\\]]*\\]\\([^)]*\\)", "")
            .replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1")
            .replaceAll("\\*\\*|`", "")
            .replaceAll("(?<![\\w*])\\*(\\S[^*]*?)\\*(?![\\w*])", "$1")
            .replaceFirst("^(\\s*)(?:#{1,6}|>)\\s+", "$1"));
    }

    /** Typographic and control characters only, so that code is shown as written. */
    static String ascii(String value) {
        return value.replaceAll("[\\u2018\\u2019]", "'").replaceAll("[\\u201C\\u201D]", "\"")
            .replaceAll("[\\u2013\\u2014]", "-").replace("…", "...").replace("→", "->")
            .replaceAll("\\p{Cntrl}", " ");
    }
}
