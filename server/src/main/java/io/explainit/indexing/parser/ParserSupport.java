package io.explainit.indexing.parser;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ParserSupport {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");

    private ParserSupport() {
    }

    static String[] lines(String content) {
        return content.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
    }

    static String maskCommentsAndStrings(String line) {
        return maskCommentsAndStrings(new String[]{line}, false, true)[0];
    }

    static String[] maskCommentsAndStrings(
        String[] lines,
        boolean hashComments,
        boolean slashComments
    ) {
        String[] result = new String[lines.length];
        boolean blockComment = false;
        boolean singleQuoted = false;
        boolean doubleQuoted = false;
        boolean tripleSingle = false;
        boolean tripleDouble = false;
        boolean template = false;

        for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
            String line = lines[lineIndex];
            StringBuilder masked = new StringBuilder(line.length());
            for (int i = 0; i < line.length(); i++) {
                char current = line.charAt(i);
                char next = i + 1 < line.length() ? line.charAt(i + 1) : '\0';
                char next2 = i + 2 < line.length() ? line.charAt(i + 2) : '\0';

                if (blockComment) {
                    if (slashComments && current == '*' && next == '/') {
                        masked.append("  ");
                        i++;
                        blockComment = false;
                    } else {
                        masked.append(' ');
                    }
                    continue;
                }
                if (tripleSingle) {
                    if (current == '\'' && next == '\'' && next2 == '\'') {
                        masked.append("   ");
                        i += 2;
                        tripleSingle = false;
                    } else {
                        masked.append(' ');
                    }
                    continue;
                }
                if (tripleDouble) {
                    if (current == '"' && next == '"' && next2 == '"') {
                        masked.append("   ");
                        i += 2;
                        tripleDouble = false;
                    } else {
                        masked.append(' ');
                    }
                    continue;
                }
                if (template) {
                    if (current == '\\') {
                        masked.append(' ');
                        if (i + 1 < line.length()) {
                            masked.append(' ');
                            i++;
                        }
                    } else if (current == '`') {
                        masked.append(' ');
                        template = false;
                    } else {
                        masked.append(' ');
                    }
                    continue;
                }
                if (singleQuoted || doubleQuoted) {
                    if (current == '\\') {
                        masked.append(' ');
                        if (i + 1 < line.length()) {
                            masked.append(' ');
                            i++;
                        }
                    } else if ((singleQuoted && current == '\'')
                        || (doubleQuoted && current == '"')) {
                        masked.append(' ');
                        singleQuoted = false;
                        doubleQuoted = false;
                    } else {
                        masked.append(' ');
                    }
                    continue;
                }

                if (slashComments && current == '/' && next == '/') {
                    masked.append("  ");
                    i++;
                    break;
                }
                if (slashComments && current == '/' && next == '*') {
                    masked.append("  ");
                    i++;
                    blockComment = true;
                    continue;
                }
                if (hashComments && current == '#') {
                    masked.append(' ');
                    for (int remaining = i + 1; remaining < line.length(); remaining++) {
                        masked.append(' ');
                    }
                    break;
                }
                if (current == '\'' && next == '\'' && next2 == '\'') {
                    masked.append("   ");
                    i += 2;
                    tripleSingle = true;
                } else if (current == '"' && next == '"' && next2 == '"') {
                    masked.append("   ");
                    i += 2;
                    tripleDouble = true;
                } else if (current == '`') {
                    masked.append(' ');
                    template = true;
                } else if (current == '\'') {
                    masked.append(' ');
                    singleQuoted = true;
                } else if (current == '"') {
                    masked.append(' ');
                    doubleQuoted = true;
                } else {
                    masked.append(current);
                }
            }
            result[lineIndex] = masked.toString();
            if (!tripleSingle && !tripleDouble && !template) {
                singleQuoted = false;
                doubleQuoted = false;
            }
        }
        return result;
    }

    /**
     * Delimiter check for the brace languages (Java, Kotlin, C#, Go). Comments and literals are
     * skipped as whole tokens. Anything ambiguous is treated as balanced: a false "malformed"
     * report is worse than a missed one.
     */
    static boolean balanced(String content) {
        int braces = 0;
        int brackets = 0;
        int parentheses = 0;
        int length = content.length();
        for (int i = 0; i < length; i++) {
            char current = content.charAt(i);
            if (content.startsWith("//", i)) {
                int end = content.indexOf('\n', i);
                i = end < 0 ? length : end;
            } else if (content.startsWith("/*", i)) {
                int end = content.indexOf("*/", i + 2);
                if (end < 0) return false;
                i = end + 1;
            } else if (content.startsWith("\"\"\"", i)) {
                // Java text block, or a Kotlin/C# raw string.
                int end = i + 3;
                while (end < length && !content.startsWith("\"\"\"", end)) {
                    end += content.charAt(end) == '\\' ? 2 : 1;
                }
                if (end >= length) return false;
                i = end + 2;
            } else if (content.startsWith("@\"", i)) {
                // C# verbatim string: a doubled quote is a literal quote.
                int end = i + 2;
                while (end < length && (content.charAt(end) != '"' || content.startsWith("\"\"", end))) {
                    end += content.charAt(end) == '"' ? 2 : 1;
                }
                i = end;
            } else if (current == '`') {
                int end = content.indexOf('`', i + 1);
                i = end < 0 ? length : end;
            } else if (current == '"' || current == '\'') {
                int end = i + 1;
                while (end < length && content.charAt(end) != current && content.charAt(end) != '\n') {
                    end += content.charAt(end) == '\\' ? 2 : 1;
                }
                i = end;
            } else if (current == '\\' && i + 1 < length && content.charAt(i + 1) == 'u') {
                // A unicode escape in code can stand for any delimiter.
                return true;
            } else if (current == '{') {
                braces++;
            } else if (current == '}') {
                braces--;
            } else if (current == '[') {
                brackets++;
            } else if (current == ']') {
                brackets--;
            } else if (current == '(') {
                parentheses++;
            } else if (current == ')') {
                parentheses--;
            }
            if (braces < 0 || brackets < 0 || parentheses < 0) {
                return false;
            }
        }
        return braces == 0 && brackets == 0 && parentheses == 0;
    }

    static int braceDepth(String[] lines, int lineIndex) {
        String[] masked = maskCommentsAndStrings(lines, false, true);
        int depth = 0;
        for (int i = 0; i < lineIndex; i++) {
            String code = masked[i];
            depth += count(code, '{') - count(code, '}');
        }
        return depth;
    }

    static int matchingBraceLine(String[] lines, int startLine) {
        String[] masked = maskCommentsAndStrings(lines, false, true);
        if (startLine < 0 || startLine >= masked.length) {
            return startLine + 1;
        }
        if (!masked[startLine].contains("{")) {
            int next = startLine + 1;
            if (next >= masked.length) {
                return startLine + 1;
            }
            String nextLine = masked[next].trim();
            boolean continuation = nextLine.startsWith("{")
                || nextLine.startsWith("extends ")
                || nextLine.startsWith("implements ")
                || nextLine.startsWith("where ")
                || nextLine.startsWith(":")
                || nextLine.startsWith(",")
                || nextLine.startsWith("throws ");
            if (!continuation) {
                return startLine + 1;
            }
        }
        int depth = 0;
        boolean started = false;
        for (int i = startLine; i < lines.length; i++) {
            String code = masked[i];
            for (int j = 0; j < code.length(); j++) {
                char current = code.charAt(j);
                if (current == '{') {
                    depth++;
                    started = true;
                } else if (current == '}') {
                    depth--;
                    if (started && depth == 0) {
                        return i + 1;
                    }
                }
            }
        }
        return startLine + 1;
    }

    static int count(String value, char target) {
        int count = 0;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == target) count++;
        }
        return count;
    }

    static String moduleStem(String relativePath) {
        int slash = relativePath.lastIndexOf('/');
        String filename = slash < 0 ? relativePath : relativePath.substring(slash + 1);
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? filename : filename.substring(0, dot);
    }

    static String packagePrefix(String relativePath) {
        int slash = relativePath.lastIndexOf('/');
        if (slash < 0) return "";
        return relativePath.substring(0, slash).replace('/', '.');
    }

    static List<String> identifiers(String value) {
        List<String> result = new ArrayList<>();
        Matcher matcher = IDENTIFIER.matcher(value);
        while (matcher.find()) {
            result.add(matcher.group());
        }
        return result;
    }

    public static String normalizeModule(String value) {
        return value.trim().replace('\\', '/').toLowerCase(Locale.ROOT);
    }
}
