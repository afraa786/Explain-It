package io.explainit.cli;

import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInference;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Asks the local model to say the facts in plain sentences. The result is optional and is never
 * presented as verified: it is dropped whole if it names anything the facts do not.
 */
final class ModelRewrite {
    static final String HEADING = "Plain-language summary by the model (not verified; the facts above are):";
    private static final int MAX_FACT_BYTES = 3800;
    private static final String SYSTEM = """
        Rewrite the facts as at most 4 short plain sentences, under 700 characters, for a developer. Use only what the facts
        say. Name no language, framework, technology or class that the facts do not name. Start every
        sentence with "The", "It" or "This". No preamble, no lists, no headings, no file paths, no line
        numbers.""";
    private static final Pattern NAME = Pattern.compile(
        "(?<![\\w$])(?:[A-Z][\\w$]*|[a-z][\\w$]*[A-Z][\\w$]*)(?![\\w$])");
    private static final Pattern TECHNOLOGY = Pattern.compile("(?i)(?<![\\w$])(java|javascript|typescript|python"
        + "|kotlin|golang|rust|ruby|php|react|vue|angular|svelte|astro|spring|django|flask|express|node|nodejs|maven"
        + "|gradle|npm|docker|kubernetes|sqlite|mysql|postgres|postgresql|mongodb|redis|ollama|openai|picocli|vite"
        + "|tailwind|aws|azure|graphql|kafka)(?![\\w$])");
    private static final java.util.Set<String> PLAIN = java.util.Set.of("The", "This", "These", "That", "It", "Its",
        "In", "For", "From", "When", "If", "As", "A", "An", "There", "Each", "Also", "Then", "Finally", "First",
        "Second", "Next", "Together", "To", "They", "Here", "Other", "Another", "Both", "After", "Before",
        "Users", "Code", "Project", "Overall", "Additionally", "Several", "Some", "One", "Two", "Main", "Core");

    private ModelRewrite() { }

    /** @param summary the accepted sentences or null; {@code status} says in a few words what happened */
    record Outcome(String summary, String status) {
        static Outcome skipped(String why) {
            return new Outcome(null, "skipped: " + why);
        }
    }

    /** More than this cannot be summarized fairly by cutting it short. */
    private static final int TOO_LARGE = 4 * MAX_FACT_BYTES;

    static Outcome of(String facts, LocalInference model, String name, java.time.Duration limit)
        throws InterruptedException {
        // The list of sources is for the reader; it says nothing the model should repeat.
        int sources = facts.indexOf("\n\n" + AnswerLayout.SOURCES);
        String body = sources < 0 ? facts : facts.substring(0, sources);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > TOO_LARGE) return Outcome.skipped("too large");
        String shortened = bytes.length <= MAX_FACT_BYTES ? body
            : body.substring(0, Math.min(body.length(), MAX_FACT_BYTES * body.length() / bytes.length));
        String reply;
        try {
            reply = model.complete(name, List.of(
                new LocalInference.Message(LocalInference.Role.SYSTEM, SYSTEM),
                new LocalInference.Message(LocalInference.Role.USER, shortened)));
        } catch (InferenceException e) {
            return Outcome.skipped(switch (e.reason()) {
                case TIMEOUT -> "timed out after " + limit.toSeconds() + "s";
                case CONTEXT_LIMIT -> "too large";
                default -> "model unavailable";
            });
        } catch (IllegalArgumentException e) {
            return Outcome.skipped("model unavailable");
        }
        String accepted = accept(reply, facts);
        if (accepted == null) return Outcome.skipped("rejected (" + refusal(reply, facts) + ")");
        return adds(accepted, facts) ? new Outcome(accepted, "added")
            : Outcome.skipped("rejected (only repeats the facts)");
    }

    /** Why {@link #accept} said no, in the order it checks. */
    private static String refusal(String reply, String facts) {
        String text = reply == null ? "" : reply.replaceAll("\\p{Cntrl}+", " ").strip();
        if (text.isEmpty()) return "empty reply";
        if (text.length() > 1200 || text.split("(?<=[.!?])\\s+").length > 5) return "reply too long";
        if (!text.matches(".*[.!?]$")) return "unfinished sentence";
        String known = facts.toLowerCase(Locale.ROOT);
        Matcher technology = TECHNOLOGY.matcher(text);
        while (technology.find()) {
            if (!Pattern.compile("(?<![a-z])" + technology.group().toLowerCase(Locale.ROOT) + "(?![a-z])")
                .matcher(known).find()) return "mentions technology not in the facts: " + technology.group();
        }
        Matcher names = NAME.matcher(text);
        while (names.find()) {
            if (!PLAIN.contains(names.group()) && !known.contains(names.group().toLowerCase(Locale.ROOT))) {
                return "names something not in the facts: " + names.group();
            }
        }
        return "not accepted";
    }

    /** Words that only join names, as in "A uses B". */
    private static final java.util.Set<String> JOINING = java.util.Set.of("the", "a", "an", "and", "also", "then",
        "it", "its", "this", "that", "which", "to", "on", "with", "of", "in", "is", "are", "use", "uses", "using",
        "used", "by", "call", "calls", "depend", "depends", "rely", "relies", "connect", "connects", "class",
        "classes", "both", "service", "turn");

    /** True when some sentence is neither copied from the facts nor a restatement of their links. */
    static boolean adds(String reply, String facts) {
        String all = " " + String.join(" ", words(facts)) + " ";
        java.util.Set<String> linked = new java.util.HashSet<>();
        facts.lines().filter(line -> line.contains("->")).forEach(line -> linked.addAll(words(line)));
        for (String sentence : reply.split("(?<=[.!?])\\s+")) {
            List<String> words = words(sentence);
            if (words.isEmpty() || all.contains(" " + String.join(" ", words) + " ")) continue;
            if (words.stream().allMatch(word -> JOINING.contains(word) || linked.contains(word))) continue;
            return true;
        }
        return false;
    }

    /** Lower-case words, without citation numbers. */
    private static List<String> words(String text) {
        return java.util.Arrays.stream(text.replaceAll("\\[\\d+\\]", " ").toLowerCase(Locale.ROOT)
            .split("[^a-z0-9_$]+")).filter(word -> !word.isEmpty()).toList();
    }

    static String accept(String reply, String facts) {
        if (reply == null) return null;
        String text = reply.replaceAll("\\p{Cntrl}+", " ").strip();
        if (text.isEmpty() || text.length() > 1200) return null;
        List<String> sentences = List.of(text.split("(?<=[.!?])\\s+"));
        if (sentences.size() > 5 || !text.matches(".*[.!?]$")) return null;
        String known = facts.toLowerCase(Locale.ROOT);
        Matcher technology = TECHNOLOGY.matcher(text);
        while (technology.find()) {
            if (!Pattern.compile("(?<![a-z])" + technology.group().toLowerCase(Locale.ROOT) + "(?![a-z])")
                .matcher(known).find()) return null;
        }
        Matcher names = NAME.matcher(text);
        while (names.find()) {
            if (!PLAIN.contains(names.group()) && !known.contains(names.group().toLowerCase(Locale.ROOT))) return null;
        }
        return String.join("\n", sentences);
    }
}
