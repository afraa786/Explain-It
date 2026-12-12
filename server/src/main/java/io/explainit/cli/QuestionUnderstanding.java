package io.explainit.cli;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maps a question to what is being asked and about what. Tried in order: exact rules, similarity to
 * example phrasings, a local chat model for the unclear rest, and weighted keywords. Nothing here
 * writes an answer.
 */
final class QuestionUnderstanding {
    enum Intent {
        PROJECT_OVERVIEW, ARCHITECTURE, ENTRY_POINTS, HOW_TO_RUN, TECH_STACK, EXPLAIN_FILE_OR_SYMBOL, FIND_SYMBOL,
        DEPENDENCIES, COMPARE_PROJECTS, LIST_PROJECTS, FOLLOW_UP, SMALLTALK, UNKNOWN
    }

    /** Ordered by how much a name of that kind says about what was meant. */
    enum Kind { PART, FOLDER, FILE, CLASS, FUNCTION }

    /** Something in the folder a question can name. */
    record Target(Kind kind, String name, String path) { }

    /**
     * @param target what the question names, or null
     * @param words  the words that name the subject, kept when nothing in the folder has that name
     * @param method which step decided: rule, embedding, model, keywords or none
     */
    record Result(Intent intent, Target target, String words, double confidence, String method) { }

    /** Vectors for texts, or null when no embedding model can answer in time. */
    interface Embedder {
        List<float[]> embed(List<String> texts, boolean examples) throws InterruptedException;
    }

    /** A chat model's "INTENT target", or null when there is none or it is too slow. */
    interface Chooser {
        Result choose(String question) throws InterruptedException;
    }

    static final double SIMILAR = 0.72;
    /** Good enough when there is no chat model to ask and the only other answer is "unclear". */
    static final double LIKELY = 0.66;
    static final double MARGIN = 0.015;

    private final Embedder embedder;
    private final Chooser chooser;
    private volatile Map<Intent, List<float[]>> examples;

    QuestionUnderstanding(Embedder embedder, Chooser chooser) {
        this.embedder = embedder;
        this.chooser = chooser;
    }

    static final Map<Intent, List<String>> EXAMPLES = examplePhrasings();

    private static Map<Intent, List<String>> examplePhrasings() {
        Map<Intent, List<String>> all = new EnumMap<>(Intent.class);
        all.put(Intent.PROJECT_OVERVIEW, List.of("what is this project", "what does this project do",
            "what is this about", "explain this project", "give me an overview", "what is the logic of this project",
            "how does it work", "what is the main logic", "summarize the codebase", "what is the purpose of this",
            "walk me through this repository", "what problem does this solve", "describe this application",
            "give me a quick summary", "in simple words what is this for", "what does this software do",
            "what exactly is this thing", "what is this meant to accomplish", "tell me what the app is for"));
        all.put(Intent.ARCHITECTURE, List.of("what is the architecture", "how is the code organized",
            "how is this project structured", "show me the structure", "what are the main components",
            "how do the parts fit together", "which modules talk to each other", "explain the design",
            "what is the folder layout", "how are the pieces connected", "give the big picture of the code",
            "how do the modules depend on each other", "what are the layers and how do they call each other",
            "how is everything linked together"));
        all.put(Intent.ENTRY_POINTS, List.of("where do i start", "what are the entry points",
            "where does execution begin", "which file runs first", "where is the main function",
            "where should i start reading the code", "what is the starting point", "where does the program start",
            "which file is the entry point", "what runs when it is launched", "which code executes first",
            "which file should i read first"));
        all.put(Intent.HOW_TO_RUN, List.of("how do i run it", "how to run this project", "how can i start the app",
            "what command starts the server", "how do i install and run", "how to build this", "how do i test it",
            "steps to launch the application", "how to set this up locally", "how do i boot it on my computer",
            "what do i type to try it out", "how do i see it working on localhost"));
        all.put(Intent.TECH_STACK, List.of("what tech stack is used", "what technologies are used",
            "which languages is this written in", "what frameworks does it use", "what tools are used here",
            "what is this built with", "which database does it use", "list the programming languages",
            "what tech is used", "what is used under the hood", "is there a particular framework",
            "does it use react"));
        all.put(Intent.EXPLAIN_FILE_OR_SYMBOL, List.of("explain this file", "what does this file do",
            "what is this class for", "describe this function", "explain the module",
            "what is in this folder", "walk me through this file", "what is the job of this component",
            "tell me about this script", "how does this function work", "give me the details on this file",
            "what is this file all about"));
        all.put(Intent.FIND_SYMBOL, List.of("where is this defined", "where is this function used",
            "who calls this method", "find the class", "which files use this", "where is it declared",
            "show me references to this", "where is this implemented", "who imports this module",
            "show all callers of this function", "in which file is this written"));
        all.put(Intent.DEPENDENCIES, List.of("what are the dependencies", "which libraries does it depend on",
            "what packages are installed", "list the third party libraries", "what does it import from outside",
            "show the requirements", "which npm packages are used", "what external modules are needed",
            "what third party things does it rely on", "what must be installed first"));
        all.put(Intent.COMPARE_PROJECTS, List.of("which of my projects use react", "what do i know best",
            "which projects are written in python", "compare my projects", "what are my strongest skills",
            "do any of my projects use docker", "which project uses a database", "what languages do i use the most",
            "where have i used this language", "in which of my work did i use this"));
        all.put(Intent.LIST_PROJECTS, List.of("list my projects", "what projects are in this folder",
            "what are my projects about", "show all projects", "how many projects do i have",
            "which projects are here", "name the projects", "what is in this directory",
            "show me every project here"));
        all.put(Intent.FOLLOW_UP, List.of("tell me more", "why", "explain it", "and what about that one",
            "go on", "more details please", "what do you mean", "can you expand on that", "show me the second one"));
        all.put(Intent.SMALLTALK, List.of("hello", "hi there", "thanks", "what can you do", "help me",
            "who are you", "what can i ask you", "good morning", "thank you so much", "namaste"));
        return all;
    }

    /** Loads the example vectors ahead of the first question; false when there is no embedding model. */
    boolean prepare() throws InterruptedException {
        if (examples != null) return true;
        if (embedder == null) return false;
        List<String> texts = EXAMPLES.values().stream().flatMap(List::stream).toList();
        List<float[]> vectors = embedder.embed(texts, true);
        if (vectors == null || vectors.size() != texts.size()) return false;
        Map<Intent, List<float[]>> built = new EnumMap<>(Intent.class);
        int at = 0;
        for (var entry : EXAMPLES.entrySet()) {
            built.put(entry.getKey(), vectors.subList(at, at + entry.getValue().size()));
            at += entry.getValue().size();
        }
        examples = built;
        return true;
    }

    // ---- the four steps ----

    Result understand(String question, List<Target> targets) throws InterruptedException {
        String text = gloss(normalize(question));
        Named named = named(text, targets);
        Result rule = rules(question, text, named);
        if (rule != null) return rule;

        Result similar = similarity(named);
        Result keywords = keywords(text, named);
        if (similar != null && similar.confidence() >= SIMILAR) {
            // Clear words outrank a near tie between two sets of examples.
            if (keywords != null && keywords.confidence() >= 0.8 && keywords.intent() != similar.intent()) {
                return keywords;
            }
            return similar;
        }
        if (keywords != null) return keywords;
        boolean worthAsking = text.split(" ").length >= 2;
        if (chooser != null && worthAsking) {
            Result chosen = chooser.choose(question);
            Target target = chosen == null || chosen.words() == null ? named.target()
                : named(normalize(chosen.words()), targets).target();
            // The model may name "it" or "the box"; only a real file or name counts.
            boolean nothingNamed = target == null && named.target() == null && named.identifier() == null;
            if (chosen != null && !(nothingNamed && (chosen.intent() == Intent.EXPLAIN_FILE_OR_SYMBOL
                || chosen.intent() == Intent.FIND_SYMBOL))) {
                return new Result(chosen.intent(), target != null ? target : named.target(), named.words(),
                    chosen.confidence(), "model");
            }
        }
        if (chooser == null && worthAsking && similar != null && similar.confidence() >= LIKELY) return similar;
        return new Result(Intent.UNKNOWN, named.target(), named.words(),
            similar == null ? 0 : similar.confidence(), "none");
    }

    private Result similarity(Named named) throws InterruptedException {
        Map<Intent, List<float[]>> known = examples;
        if (known == null || embedder == null) return null;
        // A project's own names would pull the question towards nothing in particular.
        List<float[]> asked = embedder.embed(List.of(named.masked()), false);
        if (asked == null || asked.isEmpty()) return null;
        double best = -1;
        double second = -1;
        Intent intent = Intent.UNKNOWN;
        for (var entry : known.entrySet()) {
            double first = -1;
            double next = -1;
            for (float[] example : entry.getValue()) {
                double value = cosine(asked.get(0), example);
                if (value > first) {
                    next = first;
                    first = value;
                } else if (value > next) {
                    next = value;
                }
            }
            // Mostly the closest phrasing, steadied by the runner-up of the same intent.
            double score = next < 0 ? first : 0.75 * first + 0.25 * next;
            if (score > best) {
                second = best;
                best = score;
                intent = entry.getKey();
            } else if (score > second) {
                second = score;
            }
        }
        if (best - second < MARGIN) return null;
        return new Result(intent, named.target(), named.words(), best, "embedding");
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        double left = 0;
        double right = 0;
        for (int i = 0; i < a.length && i < b.length; i++) {
            dot += a[i] * b[i];
            left += a[i] * a[i];
            right += b[i] * b[i];
        }
        return left == 0 || right == 0 ? 0 : dot / Math.sqrt(left * right);
    }

    // ---- (a) rules ----

    private static final Pattern NUMBER = Pattern.compile("^\\[?(\\d{1,2})\\]?$");
    private static final Pattern MORE = Pattern.compile("^(?:(?:can you |please )?(?:tell me more|more|more details?|"
        + "more info|go on|continue|expand(?: on)?(?: that| it)?|elaborate)(?: (?:about|on) (?:it|that|this))?"
        + "|why(?: is that| so)?|and\\??|what do you mean|how so|show me(?: it| that)?|open it)$");
    private static final Pattern IT = Pattern.compile("^(?:(?:explain|describe|what is|what does|tell me about)? ?"
        + "(?:it|that|that one|this one)(?: do| mean)?|(?:explain|describe) this|walk me through (?:it|this|that))$");
    private static final Pattern ABOUT = Pattern.compile("^(?:and )?(?:what|how) about (?:the )?(.+)$");
    private static final Pattern HELLO = Pattern.compile("^(?:hi|hey|hello|yo|thanks|thank you|thx|good (?:morning"
        + "|evening|afternoon)|help|help me|what can you do|what can i ask(?: you)?|who are you|namaste|namaskar"
        + "|shukriya|dhanyavaad)(?: there| yaar| bhai| ji)?$");
    private static final Pattern COMPARE = Pattern.compile("\\bwhich (?:of )?(?:my |the |these )?projects?\\b"
        + "|\\bwhat (?:do i|am i) (?:know|use|good|experienced|familiar|skilled)\\b|\\bmy (?:skills|strengths|strongest)\\b"
        + "|\\b(?:do|does) any (?:of )?(?:my |the )?projects?\\b|\\bcompare (?:my |the )?projects\\b"
        + "|\\bwhich (?:use|uses|are written in|is written in)\\b|\\b(?:languages?|technolog\\w+) do i use\\b");
    private static final Pattern LIST = Pattern.compile("^(?:(?:list|show|name|describe|summari[sz]e)(?: me)?(?: all)?"
        + "(?: of)?(?: my| the| these)? projects|what are (?:all )?(?:my|the|these) projects(?: about| for)?"
        + "|what (?:do )?(?:my|these) projects(?: do)?|what projects (?:are (?:here|there|in this folder)|do i have)"
        + "|how many projects.*|my projects)$");
    private static final Pattern FIND = Pattern.compile("^(?:where(?: is| are| does| do|s)? .*\\b(?:used|defined|declared"
        + "|called|imported|referenced|implemented|created|done|handled|located)\\b.*|(?:who|what) (?:uses|calls|imports)"
        + " .+|which files? (?:use|uses|import|imports|call|calls) .+|find .+|where is .+|where are .+"
        + "|(?:references|usages?) (?:of|to) .+)$");
    private static final Pattern EXPLAIN = Pattern.compile("^(?:(?:please |can you )?(?:explain|describe|summari[sz]e"
        + "|walk me through|break down|tell me about|open)\\b.+|what(?: is|s)? (?:in )?.+ (?:for|do|does)|what does .+ do"
        + "|what(?: is|s) (?:in )?(?:the )?.+|how does .+ work)$");

    private static Result result(Intent intent, Named named) {
        return new Result(intent, named.target(), named.words(), 1.0, "rule");
    }

    private Result rules(String question, String text, Named named) {
        Matcher number = NUMBER.matcher(question.strip());
        if (number.matches()) return new Result(Intent.FOLLOW_UP, null, number.group(1), 1.0, "rule");
        if (text.isEmpty()) return result(Intent.UNKNOWN, named);
        if (HELLO.matcher(text).matches()) return result(Intent.SMALLTALK, named);
        if (MORE.matcher(text).matches() || IT.matcher(text).matches()) {
            return new Result(Intent.FOLLOW_UP, null, text, 1.0, "rule");
        }
        Matcher about = ABOUT.matcher(text);
        if (about.matches()) return new Result(Intent.FOLLOW_UP, named.target(), "about " + about.group(1), 1.0, "rule");
        if (COMPARE.matcher(text).find()) return result(Intent.COMPARE_PROJECTS, named);
        if (LIST.matcher(text).matches()) return result(Intent.LIST_PROJECTS, named);
        // Naming a file, class or folder settles what "where is" and "explain" are about.
        if ((named.target() != null || named.identifier() != null)
            && text.matches(".*\\b(?:explain$|what does it do\\b).*")) {
            return result(Intent.EXPLAIN_FILE_OR_SYMBOL, named);
        }
        if (named.target() != null) {
            if (FIND.matcher(text).matches()) return result(Intent.FIND_SYMBOL, named);
            if (text.matches("^(?:how (?:do|can|to) .*\\b(?:run|start|build|test|install)\\b.*)")) {
                return result(Intent.HOW_TO_RUN, named);
            }
            if (EXPLAIN.matcher(text).matches() || text.split(" ").length == 1) {
                return result(Intent.EXPLAIN_FILE_OR_SYMBOL, named);
            }
        } else if (named.identifier() != null) {
            if (FIND.matcher(text).matches()) return result(Intent.FIND_SYMBOL, named);
            if (EXPLAIN.matcher(text).matches() || text.split(" ").length == 1) {
                return result(Intent.EXPLAIN_FILE_OR_SYMBOL, named);
            }
        }
        if (io.explainit.qa.RunCommands.asks(question)) return result(Intent.HOW_TO_RUN, named);
        FileAnswers.Topic topic = FileAnswers.topic(question);
        if (topic == FileAnswers.Topic.TECHNOLOGIES) return result(Intent.TECH_STACK, named);
        if (topic == FileAnswers.Topic.STRENGTHS || topic == FileAnswers.Topic.PROJECTS_USING) {
            return result(Intent.COMPARE_PROJECTS, named);
        }
        if (topic == FileAnswers.Topic.ABOUT) return result(Intent.LIST_PROJECTS, named);
        if (named.target() == null && topic == FileAnswers.Topic.OVERVIEW) {
            return result(text.matches(".*\\b(?:architecture|structure|layout)\\b.*")
                ? Intent.ARCHITECTURE : Intent.PROJECT_OVERVIEW, named);
        }
        if (named.target() == null && topic == FileAnswers.Topic.LOGIC) return result(Intent.PROJECT_OVERVIEW, named);
        if (text.matches("^where (?:do|should|can|to|does)\\b.*\\b(?:start|starts|begin|begins|kicks? off)\\b.*")) {
            return result(Intent.ENTRY_POINTS, named);
        }
        if (named.target() == null && text.matches(".*\\b(?:main|key|core) (?:parts|components|modules|pieces)\\b.*")) {
            return result(Intent.ARCHITECTURE, named);
        }
        if (topic == FileAnswers.Topic.HOW) {
            return result(text.startsWith("where") ? Intent.FIND_SYMBOL : Intent.EXPLAIN_FILE_OR_SYMBOL, named);
        }
        if (io.explainit.qa.ProjectFactsAnswerer.handles(question)) {
            return result(text.contains("entry") ? Intent.ENTRY_POINTS
                : text.startsWith("how") ? Intent.HOW_TO_RUN : Intent.DEPENDENCIES, named);
        }
        return null;
    }

    // ---- (d) keywords ----

    private record Cue(Intent intent, double weight, Pattern pattern) { }

    private static Cue cue(Intent intent, double weight, String pattern) {
        return new Cue(intent, weight, Pattern.compile(pattern));
    }

    private static final List<Cue> CUES = List.of(
        cue(Intent.PROJECT_OVERVIEW, 3, "\\b(?:about|overview|purpose|summar\\w+|logic)\\b"),
        cue(Intent.PROJECT_OVERVIEW, 3, "\\bwhat (?:is|s|does) (?:this|it|the|my) ?(?:project|repo\\w*|codebase|app"
            + "|application|code|thing)?(?: do| for)?$"),
        cue(Intent.PROJECT_OVERVIEW, 3, "\\bhow (?:does )?(?:it|this|the (?:project|app|code|system|tool)) ?works?\\b"
            + "|\\bhow it works?\\b"),
        cue(Intent.PROJECT_OVERVIEW, 2, "\\b(?:explain|describe|understand)\\b.*\\b(?:project|repo\\w*|codebase|app"
            + "|application|code)\\b|\\bproblem\\b.*\\bsolve\\b|\\bwhat am i looking at\\b"),
        cue(Intent.ARCHITECTURE, 4, "\\b(?:architecture|structured?|layout|organi[sz]\\w+|components?|design\\w*|wired"
            + "|diagram)\\b|\\b(?:fit|fits) together\\b|\\bconnected\\b|\\b(?:parts|modules|pieces)\\b.*\\b(?:talk|connect"
            + "|relate|interact)\\w*"),
        cue(Intent.ENTRY_POINTS, 4, "\\bentry ?points?\\b|\\bwhere (?:do|should|can|to) (?:i )?(?:start|begin)\\b"
            + "|\\bstarting point\\b|\\b(?:runs?|read) first\\b|\\bwhere\\b.*\\b(?:starts?|begins?)\\b|\\bmain "
            + "(?:function|method|file)\\b"),
        cue(Intent.HOW_TO_RUN, 4, "\\bhow (?:do|can|should|would)? ?(?:i|we|you)? ?(?:to )?(?:run|start|launch|build"
            + "|test|install|deploy|execute|set ?up)\\b|\\bcommands?\\b.*\\b(?:run|start|build|test)\\w*|\\b(?:run|setup"
            + "|install) instructions\\b|\\bget (?:it|this) running\\b"),
        cue(Intent.TECH_STACK, 4, "\\b(?:tech|stack|technolog\\w+|frameworks?|languages?|databases?|tooling)\\b"
            + "|\\b(?:built|written|made|coded) (?:with|in|using)\\b|\\bcoded\\b"),
        cue(Intent.TECH_STACK, 2, "\\btools?\\b"),
        cue(Intent.DEPENDENCIES, 4, "\\b(?:dependenc\\w+|librar\\w+|packages?|requirements?|third ?party)\\b"),
        cue(Intent.EXPLAIN_FILE_OR_SYMBOL, 3, "^(?:explain|describe|walk me through|tell me about)\\b"
            + "(?!.*\\b(?:project|repo\\w*|codebase|app|application|architecture|structure|logic)\\b)"),
        cue(Intent.EXPLAIN_FILE_OR_SYMBOL, 3, "\\bwhat does (?!(?:this|it) do$).+ do$|\\bhow does (?!(?:it|this|the (?:project|app|code"
            + "|system|tool)) ).+ work\\b|\\b(?:this|the) (?:file|class|function|method|module|script|folder)\\b"),
        cue(Intent.FIND_SYMBOL, 3, "\\bwhere\\b.*\\b(?:is|are)\\b|\\bwho (?:uses|calls|imports|relies on|depends on)\\b|\\b(?:defined"
            + "|declared|referenced|usages?)\\b|^find\\b"),
        cue(Intent.COMPARE_PROJECTS, 4, "\\bwhich projects?\\b|\\bhave i (?:used|ever)\\b|\\bmy (?:skills|experience|strengths)\\b"),
        cue(Intent.LIST_PROJECTS, 4, "\\b(?:list|how many|all)\\b.*\\bprojects\\b"),
        cue(Intent.SMALLTALK, 3, "^(?:hi|hello|hey|thanks|thank you)\\b|\\bwhat can (?:you|i)\\b"));

    private Result keywords(String text, Named named) {
        Map<Intent, Double> scores = new EnumMap<>(Intent.class);
        for (Cue cue : CUES) {
            if (cue.pattern().matcher(text).find()) scores.merge(cue.intent(), cue.weight(), Double::sum);
        }
        if (named.target() != null || named.identifier() != null) {
            scores.computeIfPresent(Intent.EXPLAIN_FILE_OR_SYMBOL, (key, value) -> value + 2);
            scores.computeIfPresent(Intent.FIND_SYMBOL, (key, value) -> value + 2);
        } else {
            // "where is the validation done" asks for a place in the code even without a known name.
            scores.computeIfPresent(Intent.FIND_SYMBOL, (key, value) -> value
                + (text.matches(".*\\b(?:done|handled|implemented|checked|validated|stored)\\b.*") ? 1 : 0));
        }
        var ranked = scores.entrySet().stream()
            .sorted(Map.Entry.<Intent, Double>comparingByValue(Comparator.reverseOrder())).toList();
        if (ranked.isEmpty() || ranked.get(0).getValue() < 2) return null;
        double best = ranked.get(0).getValue();
        double second = ranked.size() > 1 ? ranked.get(1).getValue() : 0;
        if (best - second < 0.5) return null;
        return new Result(ranked.get(0).getKey(), named.target(), named.words(), Math.min(1.0, (best - second) / 4),
            "keywords");
    }

    // ---- words and names ----

    /** Words questions are made of; a near miss of one of them is read as that word. */
    private static final List<String> VOCABULARY = List.of("about", "architecture", "project", "projects", "structure",
        "explain", "describe", "overview", "where", "which", "what", "tech", "stack", "technology", "technologies",
        "languages", "language", "framework", "frameworks", "dependencies", "libraries", "entry", "points", "start",
        "logic", "work", "works", "does", "used", "defined", "install", "build", "test", "folder", "file", "function",
        "class", "purpose", "summary", "code", "list", "more", "tools", "database", "requirements", "packages");

    private static final Set<String> REAL_WORDS = Set.of("word", "words", "where", "there", "here", "wat", "then",
        "than", "they", "them", "that", "this", "with", "from", "want", "when", "were", "have", "show", "look", "like",
        "make", "made", "main", "name", "tell", "take", "part", "parts", "port", "most", "best", "each", "some",
        "page", "user", "data", "model", "models", "server", "client", "see", "use", "uses", "run", "runs", "its",
        "how", "who", "why", "are", "can", "the", "and", "for", "you", "all", "any", "get", "set", "new", "one",
        "two", "app", "not", "but", "now", "way", "own", "may", "did", "had", "has", "her", "his", "our", "out",
        "start", "starts", "stars", "state", "tech", "list", "lists", "last", "cost", "core", "call", "calls",
        "load", "find", "file", "files", "fine", "line", "lines", "link", "links", "test", "tests", "text", "next");

    /** Words that only a romanised Hindi question has, so that English is never rewritten. */
    private static final Pattern HINDI = Pattern.compile("\\b(?:kya|kaise|kahan|kahaan|kidhar|kaun|kaunsi|kaunse|konsi"
        + "|konsa|hai|hain|batao|samjhao|samjha|dikhao|karu|karte|karta|chalu|chalau|chalana|chalane|shuru|mere|meri"
        + "|isme|iska|isko|kitne|yeh|kis|maine|kiya|mein)\\b");

    /** Phrases first, then single words; the result reads like terse English. */
    private static final String[][] GLOSS = {
        {"kya karta hai|kya karti hai|kya karte hain|hota kya hai|kya hota hai", "what does it do"}, {"ke ba+re m(?:ein|e) batao", "explain"},
        {"samjha do|samjhao|samajhao|samjha|batao", "explain"}, {"dikhao", "show"},
        {"chalu|chalau|chalaun|chalana|chalane|chalaye", "run"}, {"kaise", "how"},
        {"kahan|kahaan|kidhar", "where"}, {"kaun kaun si|kaun kaun se|kaunsi|kaunse|konsi|konsa|kaun|kis", "which"},
        {"kya", "what"}, {"kitne|kitni", "how many"}, {"mere|meri|mera|maine", "my"}, {"saare|sare|sab", "all"},
        {"isme|ismein|is mein|is me", "in this"}, {"iska|iski|isko|ise|yeh|ye", "this"},
        {"hai|hain|hua|hota|hoti|hoga", "is"}, {"shuru", "start"}, {"padhna|padhu|padhun", "read"},
        {"likha|bana|banaya", "written"}, {"chahiye", "needed"}, {"ba+re", "about"}, {"mein", "in"}, {"aur", "and"},
        {"sabse", "most"}, {"kaam", "purpose"}, {"tareeka|tarika", "way"}, {"kiya|kiye", "did"}, {"karu|karun|karen|karte|karna|karta", "do"},
        {"yahan|yaha", "here"}, {"wala|pe|se|ka|ke|ki|gaya|gayi", ""}};

    static String gloss(String text) {
        if (!HINDI.matcher(text).find()) return text;
        String result = text;
        for (String[] pair : GLOSS) {
            result = result.replaceAll("(?<![\\w-])(?:" + pair[0] + ")(?![\\w.-])", pair[1]);
        }
        return result.replaceAll("\\s+", " ").strip();
    }

    static String normalize(String question) {
        String text = question.toLowerCase(Locale.ROOT).replace("’", "'")
            .replaceAll("\\bwhat's\\b|\\bwhats\\b", "what is").replaceAll("\\bwhere's\\b|\\bwheres\\b", "where is")
            .replaceAll("\\bhow's\\b", "how is").replaceAll("\\bproj\\b", "project")
            .replaceAll("[^a-z0-9_./\\\\$ -]+", " ").replaceAll("[.]+(?=\\s|$)", " ")
            .replaceAll("\\s+", " ").strip();
        StringBuilder result = new StringBuilder();
        for (String word : text.split(" ")) {
            if (!result.isEmpty()) result.append(' ');
            result.append(correct(word));
        }
        return result.toString();
    }

    private static String correct(String word) {
        if (word.length() < 4 || VOCABULARY.contains(word) || REAL_WORDS.contains(word)
            || !word.matches("[a-z]+")) return word;
        for (String known : VOCABULARY) {
            if (distance(word, known) == 1) return known;
        }
        return word;
    }

    /** Edits between two words, a swap of neighbours counting as one; at most a few are of interest. */
    static int distance(String a, String b) {
        if (Math.abs(a.length() - b.length()) > 2) return 3;
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[a.length()][b.length()];
    }

    /** Words that are part of the question, never the name of something in the folder. */
    private static final Set<String> NOT_NAMES = Set.of("a", "an", "the", "is", "are", "was", "be", "do", "does", "did",
        "i", "me", "my", "we", "you", "it", "its", "this", "that", "these", "those", "of", "in", "on", "to", "for",
        "with", "and", "or", "about", "what", "which", "where", "how", "who", "why", "when", "can", "should", "would",
        "please", "tell", "show", "give", "explain", "describe", "summarize", "walk", "through", "find", "list", "open",
        "project", "projects", "repo", "repository", "codebase", "code", "application", "app", "folder", "file",
        "files", "class", "function", "method", "module", "script", "logic", "work", "works", "working", "use", "used",
        "uses", "using", "define", "defined", "declared", "called", "run", "start", "build", "test", "tests",
        "install", "main", "entry", "point", "points", "tech", "stack", "technology", "technologies", "language",
        "languages", "framework", "frameworks", "tool", "tools", "database", "dependencies", "libraries", "overview",
        "architecture", "structure", "purpose", "more", "one", "all", "here", "there", "part", "parts", "any",
        "have", "has", "from", "get", "set", "new", "name", "done", "handled", "implemented", "first", "best",
        "know", "made", "built", "written", "not", "out", "up", "so", "if", "as", "by", "at");

    /** @param masked the question with the name replaced, so names do not sway the classification */
    private record Named(Target target, String words, String identifier, String masked) { }

    private static final Pattern IDENTIFIER = Pattern.compile(
        "[A-Za-z_$][\\w$]*_[\\w$]+|[a-z]+[A-Z][\\w$]*|[A-Z][a-z0-9]+[A-Z][\\w$]*|[\\w-]+\\.[a-z]{1,5}");

    private static Named named(String text, List<Target> targets) {
        List<String> words = List.of(text.split(" "));
        Target best = null;
        String matched = null;
        int strength = 0;
        for (String word : words) {
            if (word.isEmpty() || NOT_NAMES.contains(word)) continue;
            for (Target target : targets) {
                int score = match(word.replace('\\', '/'), target);
                if (score > strength || score == strength && score > 0
                    && target.kind().compareTo(best.kind()) < 0) {
                    strength = score;
                    best = target;
                    matched = word;
                }
            }
        }
        Set<String> subject = new LinkedHashSet<>();
        for (String word : words) if (!NOT_NAMES.contains(word) && !word.isEmpty()) subject.add(word);
        String identifier = null;
        for (String word : words) {
            if (word.matches("[a-z0-9_]+_[a-z0-9_]+|[\\w-]+\\.(java|kt|js|jsx|ts|tsx|py|go|cs|rs|json|md|html)")) {
                identifier = word;
            }
        }
        String masked = matched == null ? text : text.replaceAll("(?<![\\w-])" + Pattern.quote(matched)
            + "(?![\\w-])", "this");
        return new Named(best, subject.isEmpty() ? null : String.join(" ", subject), identifier, masked);
    }

    /** How sure it is that the word means this target; 0 for no match. */
    private static int match(String word, Target target) {
        String name = target.name().toLowerCase(Locale.ROOT);
        String path = target.path().toLowerCase(Locale.ROOT);
        String stem = name.contains(".") && target.kind() == Kind.FILE ? name.substring(0, name.lastIndexOf('.')) : name;
        if (word.equals(name) || word.equals(path)) return 100;
        if (word.equals(stem)) return 90;
        if (word.length() > 3 && path.endsWith("/" + word)) return 90;
        // A function is only meant when its whole name is written.
        if (target.kind() == Kind.FUNCTION) return 0;
        boolean folder = target.kind() == Kind.PART || target.kind() == Kind.FOLDER;
        if (folder) {
            for (String part : name.split("[-_ ]+")) {
                if (part.equals(word) && word.length() > 2) return 80;
                if (part.length() > 4 && word.length() > 4 && distance(part, word) == 1) return 60;
            }
        }
        if (word.length() >= 5 && stem.length() >= 5 && distance(word, stem) <= (word.length() >= 8 ? 2 : 1)) {
            return 70;
        }
        if (word.length() >= 4 && (word + "s").equals(stem) || word.equals(stem + "s")) return 70;
        return 0;
    }

    /** The names of a folder's parts, directories, files, classes and functions. */
    static List<Target> targets(List<String> parts, List<String> directories, io.explainit.qa.ProjectMap map,
                                List<String> otherFiles) {
        Map<String, Target> found = new LinkedHashMap<>();
        List<Target> all = new ArrayList<>();
        parts.forEach(path -> all.add(new Target(Kind.PART, path.substring(path.lastIndexOf('/') + 1), path)));
        directories.forEach(path -> all.add(new Target(Kind.FOLDER, path.substring(path.lastIndexOf('/') + 1), path)));
        for (var source : map.sources()) {
            String file = source.path().substring(source.path().lastIndexOf('/') + 1);
            all.add(new Target(Kind.FILE, file, source.path()));
            if (source.typeLine() > 1 || !file.startsWith(source.type())) {
                all.add(new Target(Kind.CLASS, source.type(), source.path()));
            }
            source.methods().stream().filter(method -> method.name().length() >= 4)
                .forEach(method -> all.add(new Target(Kind.FUNCTION, method.name(), source.path())));
        }
        otherFiles.forEach(path -> all.add(new Target(Kind.FILE, path.substring(path.lastIndexOf('/') + 1), path)));
        all.forEach(target -> found.putIfAbsent(target.kind() + "|" + target.path() + "|" + target.name(), target));
        return List.copyOf(found.values());
    }
}
