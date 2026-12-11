package io.explainit.inference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledIfSystemProperty(named = "explainit.realEmbeddings", matches = "true")
class RealEmbeddingSmokeIT {
    @Test
    void embedsWithConfiguredAlreadyInstalledModel() throws Exception {
        EmbeddingConfiguration config = EmbeddingConfiguration.fromEnvironment();
        OllamaClient models = new OllamaClient();
        assumeTrue(models.listModels().stream().anyMatch(model ->
            model.local() && OllamaClient.matchesModel(config.model(), model.name())),
            "The configured embedding model is not installed locally.");
        LocalEmbedding.Result result = new OllamaEmbeddingClient(config)
            .embed(LocalEmbedding.Purpose.DOCUMENT, "class Example { void run() {} }");
        assertEquals(config.dimensions(), result.vectors().get(0).size());
        assertTrue(result.vectors().get(0).stream().allMatch(Float::isFinite));
    }
}
