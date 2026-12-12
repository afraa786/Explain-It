package io.explainit.inference;

import java.util.List;
import java.util.Map;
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

    default Reply inferJson(String localModel, List<LocalInference.Message> messages, Map<String, Object> schema)
        throws InferenceException, InterruptedException {
        return inferJson(localModel, messages);
    }

    default Reply retryJson(String localModel, List<LocalInference.Message> messages, double temperature)
        throws InferenceException, InterruptedException {
        throw new InferenceException(InferenceException.Reason.UNAVAILABLE,
            "The selected inference provider does not support a retry temperature.");
    }

    default Reply retryJson(String localModel, List<LocalInference.Message> messages, double temperature,
                            Map<String, Object> schema) throws InferenceException, InterruptedException {
        return retryJson(localModel, messages, temperature);
    }
}
