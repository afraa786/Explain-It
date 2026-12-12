package io.explainit.indexing.parser;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;

final class JavaScriptDelimiterScanner {
    private static final Set<String> EXPRESSION_KEYWORDS = Set.of(
        "return", "throw", "case", "delete", "void", "typeof", "new", "in",
        "instanceof", "yield", "await", "else", "do", "of");

    private JavaScriptDelimiterScanner() { }

    static boolean balanced(String text) {
        return scan(text, 0, new ArrayDeque<>(), false, true, '\0', 8);
    }

    private static boolean scan(String text, int start, Deque<Character> delimiters,
                                boolean template, boolean expressionExpected, char previous, int alternatives) {
        for (int i = start; i < text.length(); i++) {
            char current = text.charAt(i);
            char next = i + 1 < text.length() ? text.charAt(i + 1) : '\0';
            if (template) {
                if (current == '\\') {
                    if (++i >= text.length()) return false;
                } else if (current == '`') {
                    template = false;
                    expressionExpected = false;
                    previous = '`';
                } else if (current == '$' && next == '{') {
                    delimiters.push('$');
                    template = false;
                    expressionExpected = true;
                    previous = '{';
                    i++;
                }
                continue;
            }
            if (Character.isWhitespace(current)) continue;
            if (current == '/' && next == '/') {
                while (i + 1 < text.length() && text.charAt(i + 1) != '\n'
                    && text.charAt(i + 1) != '\r') i++;
                continue;
            }
            if (current == '/' && next == '*') {
                int end = text.indexOf("*/", i + 2);
                if (end < 0) return false;
                i = end + 1;
                continue;
            }
            if (current == '\'' || current == '"') {
                char quote = current;
                boolean closed = false;
                while (++i < text.length()) {
                    current = text.charAt(i);
                    if (current == '\\') {
                        if (++i >= text.length()) return false;
                        if (text.charAt(i) == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                    } else if (current == quote) {
                        closed = true;
                        break;
                    } else if (current == '\n' || current == '\r') {
                        return false;
                    }
                }
                if (!closed) return false;
                expressionExpected = false;
                previous = quote;
                continue;
            }
            if (current == '`') {
                template = true;
                continue;
            }
            if (current == '/' && expressionExpected && previous != '<') {
                boolean closed = false;
                boolean characterClass = false;
                while (++i < text.length()) {
                    current = text.charAt(i);
                    if (current == '\\') {
                        if (++i >= text.length()) return false;
                    } else if (current == '\n' || current == '\r') {
                        break;
                    } else if (current == '[') {
                        characterClass = true;
                    } else if (current == ']' && characterClass) {
                        characterClass = false;
                    } else if (current == '/' && !characterClass) {
                        closed = true;
                        break;
                    }
                }
                if (!closed) return false;
                while (i + 1 < text.length() && Character.isLetter(text.charAt(i + 1))) i++;
                expressionExpected = false;
                previous = '/';
                continue;
            }
            if (current == '/') {
                if (previous == ')' || previous == '}') {
                    int end = regexEnd(text, i);
                    if (end >= 0 && alternatives > 0) {
                        if (scan(text, end + 1, new ArrayDeque<>(delimiters),
                            false, false, '/', alternatives - 1)) return true;
                    }
                }
                expressionExpected = true;
                previous = current;
                continue;
            }
            if (Character.isJavaIdentifierStart(current) || current == '$') {
                int wordStart = i;
                while (i + 1 < text.length()
                    && (Character.isJavaIdentifierPart(text.charAt(i + 1)) || text.charAt(i + 1) == '$')) i++;
                expressionExpected = EXPRESSION_KEYWORDS.contains(text.substring(wordStart, i + 1));
                previous = 'a';
                continue;
            }
            if (Character.isDigit(current)) {
                while (i + 1 < text.length()
                    && (Character.isLetterOrDigit(text.charAt(i + 1)) || text.charAt(i + 1) == '.'
                        || text.charAt(i + 1) == '_')) i++;
                expressionExpected = false;
                previous = '0';
                continue;
            }
            if (current == '(' || current == '[' || current == '{') {
                delimiters.push(current);
                expressionExpected = true;
            } else if (current == ')' || current == ']' || current == '}') {
                if (current == '}' && !delimiters.isEmpty() && delimiters.peek() == '$') {
                    delimiters.pop();
                    template = true;
                } else {
                    char expected = current == ')' ? '(' : current == ']' ? '[' : '{';
                    if (delimiters.isEmpty() || delimiters.pop() != expected) return false;
                }
                expressionExpected = false;
            } else if (current == '+' && next == '+' || current == '-' && next == '-') {
                i++;
                expressionExpected = false;
            } else {
                expressionExpected = current != '.';
            }
            previous = current;
        }
        return !template && delimiters.isEmpty();
    }

    private static int regexEnd(String text, int start) {
        boolean characterClass = false;
        for (int i = start + 1; i < text.length(); i++) {
            char current = text.charAt(i);
            if (current == '\\') {
                if (++i >= text.length()) return -1;
            } else if (current == '\n' || current == '\r') {
                return -1;
            } else if (current == '[') {
                characterClass = true;
            } else if (current == ']' && characterClass) {
                characterClass = false;
            } else if (current == '/' && !characterClass) {
                while (i + 1 < text.length() && Character.isLetter(text.charAt(i + 1))) i++;
                return i;
            }
        }
        return -1;
    }
}
