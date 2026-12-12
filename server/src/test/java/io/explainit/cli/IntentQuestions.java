package io.explainit.cli;

import static io.explainit.cli.QuestionUnderstanding.Intent.*;

import io.explainit.cli.QuestionUnderstanding.Intent;
import java.util.ArrayList;
import java.util.List;

/** Questions and what they ask for. */
final class IntentQuestions {
    record Case(String question, Intent intent) { }

    private IntentQuestions() { }

    private static void add(List<Case> cases, Intent intent, String... questions) {
        for (String question : questions) cases.add(new Case(question, intent));
    }

    static List<Case> main() {
        List<Case> cases = new ArrayList<>();
        add(cases, PROJECT_OVERVIEW, "whats this project about", "what is this project", "tell me the logic",
            "what is the logic about this project", "how does it work", "how it works?", "what does this do",
            "explain this project", "give me an overview", "what is the main logic written",
            "summarize this codebase", "what is the purpose of this app", "waht is this projcet about");
        add(cases, ARCHITECTURE, "what is the architecture", "how is the code organized",
            "how is this structured", "show me the folder structure", "what are the main components",
            "how do the parts fit together", "architecure of this repo");
        add(cases, ENTRY_POINTS, "where do i start", "what are the entry points", "where does execution begin",
            "where should i start reading", "which file runs first", "what is the entry point",
            "where do I strat");
        add(cases, HOW_TO_RUN, "how to run", "how do i run it", "how do i run this project", "how can i start the app",
            "how to build this", "how do i test it", "how to install", "how to set up this project",
            "what command do i use to run it");
        add(cases, TECH_STACK, "what tech stack", "what tech is used", "what technologies are used",
            "which languages is this written in", "what frameworks are used", "what is this built with",
            "list the tools", "which database does it use", "tehc stack?");
        add(cases, EXPLAIN_FILE_OR_SYMBOL, "explain analyzer", "what does feature.py do", "explain background.js",
            "describe FeatureExtraction", "what is threat_intel for", "walk me through app.py",
            "explain the models folder", "what is in the frontend", "explian analyzer");
        add(cases, FIND_SYMBOL, "where is threat_intel used", "where is scoreMessage defined",
            "who calls evaluate", "which files use FeatureExtraction", "where is getDomain",
            "find checkMail", "usages of scanUrl");
        add(cases, DEPENDENCIES, "what are the dependencies", "which libraries does it use",
            "what packages does it need", "list the dependencies", "show me the requirements",
            "what third party libraries are there");
        add(cases, COMPARE_PROJECTS, "which of my projects use react", "which projects use flask",
            "what do i know best", "what are my skills", "do any of my projects use docker",
            "which of my projects are written in python");
        add(cases, LIST_PROJECTS, "list my projects", "what are my projects about", "what projects are in this folder",
            "how many projects do i have", "show all projects");
        add(cases, FOLLOW_UP, "why", "2", "more", "tell me more", "explain it", "what about the models folder",
            "go on", "and what about that");
        add(cases, SMALLTALK, "hello", "hi there", "thanks", "what can you do", "help");
        add(cases, UNKNOWN, "asdfgh", "qwerty zxcv", "purple zebra");
        return cases;
    }

    /** Written before any tuning, and only measured against the real embedding model. */
    static List<Case> heldOut() {
        List<Case> cases = new ArrayList<>();
        add(cases, PROJECT_OVERVIEW, "give me the gist of this", "what problem is this solving",
            "i just cloned this, what am i looking at");
        add(cases, ARCHITECTURE, "how are things wired up", "what is the overall design");
        add(cases, ENTRY_POINTS, "where does the program kick off", "which file should i open first");
        add(cases, HOW_TO_RUN, "how do i get this running locally", "commands to launch the server");
        add(cases, TECH_STACK, "what is it coded in", "is this a javascript or python thing");
        add(cases, EXPLAIN_FILE_OR_SYMBOL, "what is the role of background.js", "can you break down feature.py");
        add(cases, FIND_SYMBOL, "who relies on threat_intel", "where does scoreMessage get called");
        add(cases, DEPENDENCIES, "what external stuff does it pull in", "which pip packages are required");
        add(cases, COMPARE_PROJECTS, "have i used flask anywhere", "which language am i best at");
        add(cases, LIST_PROJECTS, "what have i got in here", "name every project you found");
        add(cases, SMALLTALK, "hey, who am i talking to");
        add(cases, UNKNOWN, "blorp flibber", "the weather tomorrow");
        return cases;
    }
}
