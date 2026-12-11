package io.explainit.inference;

import java.net.URI;
import java.util.Map;
import java.util.regex.Pattern;

public final class CloudConfiguration {
    private static final Pattern MODEL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/-]{0,255}");
    private final URI base;
    private final String key;
    private final String chatModel;
    private final String embeddingModel;

    public CloudConfiguration(String base, String key, String chatModel, String embeddingModel) {
        try {
            URI value = URI.create(base);
            boolean localHttp = "http".equalsIgnoreCase(value.getScheme())
                && "127.0.0.1".equals(value.getHost());
            if ((!localHttp && !"https".equalsIgnoreCase(value.getScheme())) || value.getHost() == null
                || value.getUserInfo() != null || value.getQuery() != null || value.getFragment() != null
                || value.getPort() > 65535) throw new IllegalArgumentException();
            this.base = URI.create(value.toString().endsWith("/") ? value.toString() : value + "/");
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new IllegalArgumentException("Cloud base URL must be HTTPS, without credentials, query, or fragment.");
        }
        if (key != null && (key.length() > 4096
            || (!key.isBlank() && key.chars().anyMatch(value -> value < 33 || value > 126))
            || (!key.isBlank() && this.base.toString().contains(key)))) {
            throw new IllegalArgumentException("Cloud API key or base URL is invalid.");
        }
        this.key = key == null || key.isBlank() ? null : key;
        this.chatModel = chatModel;
        this.embeddingModel = embeddingModel;
    }

    static CloudConfiguration from(Map<String, String> env) {
        return new CloudConfiguration(env.get("EXPLAINIT_CLOUD_BASE_URL"), env.get("EXPLAINIT_CLOUD_API_KEY"),
            env.get("EXPLAINIT_CLOUD_MODEL"), env.get("EXPLAINIT_CLOUD_EMBEDDING_MODEL"));
    }

    static String validModel(String value, String kind) {
        if (value == null || !MODEL.matcher(value).matches()) {
            throw new IllegalArgumentException("Configure a valid cloud " + kind + " model.");
        }
        return value;
    }

    URI base() { return base; }
    String key() { return key; }
    String chatModel() { return chatModel; }
    String embeddingModel() { return embeddingModel; }
}
