package io.explainit.cli;

import static io.explainit.cli.QuestionUnderstanding.Intent.*;

import io.explainit.cli.QuestionUnderstanding.Intent;
import java.util.ArrayList;
import java.util.List;

/**
 * Two sets of questions nothing was tuned on. A was measured before the phrasings and rules were
 * changed and again after; B was written at the same time as A and first run only afterwards.
 */
final class FreshQuestions {
    private FreshQuestions() { }

    private static void add(List<IntentQuestions.Case> cases, Intent intent, String... questions) {
        for (String question : questions) cases.add(new IntentQuestions.Case(question, intent));
    }

    static List<IntentQuestions.Case> a() {
        List<IntentQuestions.Case> cases = new ArrayList<>();
        add(cases, PROJECT_OVERVIEW, "so what exactly is this thing", "yeh app kis kaam ka hai",
            "gimme a quick rundown", "wht does ths softwear do", "is project mein hota kya hai",
            "can you tell me in simple words what the whole thing is meant to accomplish");
        add(cases, ARCHITECTURE, "draw me the big picture of the modules", "iska structure samjhao",
            "which layer calls which", "how is evrything connected");
        add(cases, ENTRY_POINTS, "shuru kahan se karu padhna", "what gets executed at launch",
            "first file to read?", "startng point of the code");
        add(cases, HOW_TO_RUN, "isko chalane ka tareeka batao", "steps to boot it up on my laptop",
            "how 2 run", "localhost pe kaise start karu", "i want to see it working, what do i type");
        add(cases, TECH_STACK, "konsi language mein bana hai", "any particular framwork here",
            "what's under the hood tech wise", "react hai kya isme");
        add(cases, EXPLAIN_FILE_OR_SYMBOL, "background.js kya karta hai", "give me the lowdown on feature.py",
            "FeatureExtraction samjha do", "whats the deal with analyzer.js");
        add(cases, FIND_SYMBOL, "threat_intel kahan use hua hai", "show every caller of scoreMessage",
            "kis file mein FeatureExtraction likha hai");
        add(cases, DEPENDENCIES, "kaun kaun si libraries lagi hain", "3rd party stuff it relies on",
            "what do i need to have installed beforehand");
        add(cases, COMPARE_PROJECTS, "maine kis project mein flask use kiya", "where have i worked with javascript the most");
        add(cases, LIST_PROJECTS, "mere saare projects dikhao", "what all is sitting in this directory");
        add(cases, SMALLTALK, "namaste", "shukriya yaar");
        add(cases, UNKNOWN, "mmmm idk lol");
        return cases;
    }

    static List<IntentQuestions.Case> b() {
        List<IntentQuestions.Case> cases = new ArrayList<>();
        add(cases, PROJECT_OVERVIEW, "what's this repo all about then", "iska main kaam kya hai",
            "elevator pitch please", "explane the projct to me", "kya banaya gaya hai yahan",
            "i have five minutes, help me understand what the software is for");
        add(cases, ARCHITECTURE, "give me the lay of the land, module wise", "code kaise organise kiya hai",
            "what talks to what", "overall desing of the system");
        add(cases, ENTRY_POINTS, "kaunsi file se code shuru hota hai", "where is the front door of this codebase",
            "which script boots everything", "entrypoint?");
        add(cases, HOW_TO_RUN, "chalu kaise karte hain ise", "how do i fire this up",
            "need the run commnd", "build aur test kaise karu", "can you walk me through getting it working on a new machine");
        add(cases, TECH_STACK, "kis tech pe bana hai ye", "languge used?",
            "is there a database behind this", "which frontend framework did they pick");
        add(cases, EXPLAIN_FILE_OR_SYMBOL, "analyzer.js ke baare mein batao", "what is feature.py responsible for",
            "help me grok background.js", "expalin the brower extension folder");
        add(cases, FIND_SYMBOL, "scoreMessage kahan defined hai", "which places import threat_intel",
            "locate FeatureExtraction for me");
        add(cases, DEPENDENCIES, "isme kaunse packages chahiye", "external libs?",
            "what would pip pull down");
        add(cases, COMPARE_PROJECTS, "out of everything i built, which ones have typescript", "meri sabse strong skill kya hai");
        add(cases, LIST_PROJECTS, "kitne projects hain yahan", "enumerate the codebases you can see");
        add(cases, SMALLTALK, "yo what's up", "bahut badhiya thanks");
        add(cases, UNKNOWN, "zzz qq 77x");
        return cases;
    }

    /** Vague on purpose; any of the listed intents would be a sensible reading. */
    static List<List<String>> ambiguous() {
        return List.of(
            List.of("what's the deal with this", "PROJECT_OVERVIEW"),
            List.of("how does it all fit", "ARCHITECTURE"),
            List.of("walk me through it", "PROJECT_OVERVIEW FOLLOW_UP"),
            List.of("where would a newcomer even look", "ENTRY_POINTS"),
            List.of("make it go", "HOW_TO_RUN"),
            List.of("what am i dealing with here", "PROJECT_OVERVIEW TECH_STACK"),
            List.of("what's inside the box", "PROJECT_OVERVIEW ARCHITECTURE TECH_STACK"),
            List.of("what would break if i touched things", "ARCHITECTURE UNKNOWN"),
            List.of("anything i should know", "PROJECT_OVERVIEW SMALLTALK UNKNOWN"),
            List.of("is this any good", "UNKNOWN PROJECT_OVERVIEW"));
    }
}
