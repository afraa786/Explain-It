package io.explainit.inference;

import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

public interface LocalInference extends ChatInference {
    int MAX_PROMPT_UTF8_BYTES = 6000;
    Pattern MODEL_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]*(?::[A-Za-z0-9][A-Za-z0-9._-]*)?");
    Pattern CLOUD_NAME = Pattern.compile("(^|[-:._/])cloud($|[-:._/])");

    record Model(String name, boolean local, String digest) {
        public Model {
            Objects.requireNonNull(name, "name");
        }

        public Model(String name, boolean local) {
            this(name, local, null);
        }
    }

    enum Role { SYSTEM, USER, ASSISTANT }

    record Message(Role role, String content) {
        public Message {
            Objects.requireNonNull(role, "role");
            if (content == null || content.isBlank()) {
                throw new IllegalArgumentException("Message content must not be empty.");
            }
        }
    }

    List<Model> listModels() throws InferenceException, InterruptedException;

    String complete(String model, List<Message> messages) throws InferenceException, InterruptedException;

    default String completeJson(String model, List<Message> messages)
        throws InferenceException, InterruptedException {
        return complete(model, messages);
    }

    default String completeJson(String model, List<Message> messages, double temperature)
        throws InferenceException, InterruptedException {
        throw new InferenceException(InferenceException.Reason.UNAVAILABLE,
            "The local inference client does not support a retry temperature.");
    }

    default String completeJson(String model, List<Message> messages, Map<String, Object> schema)
        throws InferenceException, InterruptedException {
        return completeJson(model, messages);
    }

    default String completeJson(String model, List<Message> messages, double temperature, Map<String, Object> schema)
        throws InferenceException, InterruptedException {
        return completeJson(model, messages, temperature);
    }

    @Override
    default ChatInference.Reply retryJson(String model, List<Message> messages, double temperature)
        throws InferenceException, InterruptedException {
        return new ChatInference.Reply(completeJson(model, messages, temperature), "local");
    }

    @Override
    default ChatInference.Reply inferJson(String model, List<Message> messages)
        throws InferenceException, InterruptedException {
        return new ChatInference.Reply(completeJson(model, messages), "local");
    }

    static String validateModelName(String value) {
        if (value == null || value.isBlank() || !MODEL_NAME.matcher(value).matches()
            || CLOUD_NAME.matcher(value.toLowerCase(Locale.ROOT)).find()) {
            throw new IllegalArgumentException("Select a valid local model name; cloud models are not supported.");
        }
        return value;
    }
}
