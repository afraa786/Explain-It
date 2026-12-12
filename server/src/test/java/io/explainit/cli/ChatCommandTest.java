package io.explainit.cli;

import io.explainit.qa.QuestionAnswerer;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import static org.junit.jupiter.api.Assertions.*;

class ChatCommandTest {
    @Test
    void answersEachLineUntilExit() {
        StringWriter out = new StringWriter();
        CommandLine command = new CommandLine(new ChatCommand(() -> new QuestionAnswerer() {
            @Override
            public Answer answer(java.nio.file.Path project, String question) {
                return new Answer(Status.ANSWERED, "reply to " + question);
            }

            @Override
            public Answer answer(java.nio.file.Path project, String question, java.util.List<Turn> history) {
                return answer(project, question);
            }
        }, new StringReader("first\n\nsecond\n/exit\nignored\n")));
        command.setOut(new PrintWriter(out, true));
        assertEquals(0, command.execute("."));
        assertTrue(out.toString().contains("reply to first"));
        assertTrue(out.toString().contains("reply to second"));
        assertFalse(out.toString().contains("ignored"));
    }
}
