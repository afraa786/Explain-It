package io.explainit.qa;

import io.explainit.inference.InferenceException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

public interface QuestionAnswerer {
    enum Status { ANSWERED, INSUFFICIENT_EVIDENCE, REJECTED }

    record Answer(Status status, String text) { }

    record Turn(String question, String answer) {
        public Turn {
            Objects.requireNonNull(question, "question");
            Objects.requireNonNull(answer, "answer");
        }
    }

    Answer answer(Path projectDirectory, String question)
        throws IOException, InferenceException, InterruptedException;

    default Answer answer(Path projectDirectory, String question, List<Turn> history)
        throws IOException, InferenceException, InterruptedException {
        return answer(projectDirectory, question);
    }
}
