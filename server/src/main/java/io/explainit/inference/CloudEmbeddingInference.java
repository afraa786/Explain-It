package io.explainit.inference;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

public final class CloudEmbeddingInference implements EmbeddingInference {
    private final CloudConfiguration config;
    private final CloudTransport transport;
    private int dimensions;

    public CloudEmbeddingInference(CloudConfiguration config, CloudConsent consent, Duration connect, Duration timeout) {
        this.config = Objects.requireNonNull(config);
        CloudConfiguration.validModel(config.embeddingModel(), "embedding");
        this.transport = new CloudTransport(config, consent, connect, timeout);
    }

    @Override
    public synchronized LocalEmbedding.Identity identity() throws InferenceException {
        if (dimensions == 0) {
            throw new InferenceException(InferenceException.Reason.CONFIGURATION,
                "Cloud embedding dimensions are unknown until a query succeeds.");
        }
        return new LocalEmbedding.Identity("cloud/" + config.embeddingModel(), null, dimensions);
    }

    @Override
    public synchronized LocalEmbedding.Result embed(LocalEmbedding.Purpose purpose, List<String> texts)
        throws InferenceException, InterruptedException {
        if (purpose != LocalEmbedding.Purpose.QUERY) {
            throw new IllegalArgumentException("Cloud document embedding is disabled; project indexing remains local.");
        }
        if (texts == null || texts.isEmpty() || texts.size() > 16
            || texts.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("Cloud embedding input must contain 1 to 16 non-empty queries.");
        }
        JsonNode root = transport.post("embeddings",
            Map.of("model", config.embeddingModel(), "input", List.copyOf(texts)), String.join("\n", texts));
        JsonNode data = root.path("data");
        if (!root.path("model").isString() || !config.embeddingModel().equals(root.path("model").stringValue())
            || !data.isArray() || data.size() != texts.size()) throw CloudTransport.malformed();
        List<List<Float>> result = new ArrayList<>();
        int actual = -1;
        for (int i = 0; i < data.size(); i++) {
            JsonNode item = data.get(i);
            JsonNode vector = item.path("embedding");
            if (!item.path("index").isIntegralNumber() || item.path("index").intValue() != i
                || !vector.isArray() || vector.isEmpty() || vector.size() > 8192
                || (actual != -1 && actual != vector.size())) throw CloudTransport.malformed();
            actual = vector.size();
            List<Float> values = new ArrayList<>();
            for (JsonNode value : vector) {
                if (!value.isNumber() || !Double.isFinite(value.doubleValue())
                    || !Float.isFinite((float) value.doubleValue())) throw CloudTransport.malformed();
                values.add((float) value.doubleValue());
            }
            result.add(List.copyOf(values));
        }
        if (dimensions != 0 && dimensions != actual) throw CloudTransport.malformed();
        dimensions = actual;
        return new LocalEmbedding.Result("cloud/" + config.embeddingModel(), null, actual, result);
    }
}
