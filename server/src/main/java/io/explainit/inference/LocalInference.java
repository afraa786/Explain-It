package io.explainit.inference;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

public interface LocalInference {
    Pattern MODEL_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]*(?::[A-Za-z0-9][A-Za-z0-9._-]*)?");
    Pattern CLOUD_NAME = Pattern.compile("(^|[-:._/])cloud($|[-:._/])");

    record Model(String name, boolean local) {
        public Model {
            Objects.requireNonNull(name, "name");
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

    static String validateModelName(String value) {
        if (value == null || value.isBlank() || !MODEL_NAME.matcher(value).matches()
            || CLOUD_NAME.matcher(value.toLowerCase(Locale.ROOT)).find()) {
            throw new IllegalArgumentException("Select a valid local model name; cloud models are not supported.");
        }
        return value;
    }
}
