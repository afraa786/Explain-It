package io.explainit.inference;

import java.util.List;
import java.util.Objects;

public interface ChatInference {
    record Reply(String text, String provider) {
        public Reply {
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(provider, "provider");
        }
    }

    Reply inferJson(String localModel, List<LocalInference.Message> messages)
        throws InferenceException, InterruptedException;
}
