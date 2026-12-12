package io.explainit.indexing.parser;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class DelimiterBalanceTest {

    private static final String QUOTES = "\"\"\"";

    private static void ok(String code) {
        assertTrue(ParserSupport.balanced(code), code);
    }

    @Test
    void theFileThatWasReportedMalformedIsBalanced() throws IOException {
        ok(Files.readString(Path.of("src/test/java/io/explainit/cli/TechnologyProfileTest.java")));
    }

    @Test
    void textBlocks() {
        // The construct that tripped the old check: a URL in quotes inside a text block.
        ok("class A { String s = " + QUOTES + "\n  {\"a\":\"https://example.org\"}\n  " + QUOTES + "; }");
        ok("class A { String s = " + QUOTES + "\n  } ) ] \"unpaired /* \n  " + QUOTES + "; }");
        ok("class A { String s = " + QUOTES + "\n  \\" + QUOTES + " still inside {\n  " + QUOTES + "; }");
    }

    @Test
    void charAndStringLiterals() {
        ok("class A { char a = '{'; char b = '}'; char c = '\\''; char d = '\"'; char e = '\\\\'; }");
        ok("class A { String s = \"} \\\" ) // not a comment /* nor this\"; }");
    }

    @Test
    void commentsAnnotationsGenericsAndLambdas() {
        ok("// }\n/* ) \"*/\n@SuppressWarnings({\"a\", \"b\"}) class A<T extends Map<String, List<T>>> {\n"
            + " Runnable r = () -> { run(x -> \"'\"); }; // don't {\n }");
    }

    @Test
    void otherLanguageLiteralsAndUnicodeEscapes() {
        ok("var s = `{ not code \" `; func f() { }");
        ok("class A { string p = @\"C:\\dir\\\"; string q = @\"say \"\"}\"\"\"; }");
        ok("class A \\u007B }");
    }

    @Test
    void genuinelyUnbalancedCodeIsStillReported() {
        assertFalse(ParserSupport.balanced("class A { void f() { }"));
        assertFalse(ParserSupport.balanced("class A { } }"));
        assertFalse(ParserSupport.balanced("class A { int[] x = new int[2; }"));
        assertFalse(ParserSupport.balanced("class A { } /* never closed"));
        assertFalse(ParserSupport.balanced("class A { String s = " + QUOTES + "\n never closed }"));
    }
}
