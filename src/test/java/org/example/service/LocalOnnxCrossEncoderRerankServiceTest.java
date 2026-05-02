package org.example.service;

import org.example.config.RagRerankProperties;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LocalOnnxCrossEncoderRerankServiceTest {

    @Test
    void reranksWithInstalledOnnxModel() throws Exception {
        Path modelDir = Path.of("models/rerank/ms-marco-MiniLM-L-6-v2");
        assumeTrue(Files.isRegularFile(modelDir.resolve("model.onnx")));
        assumeTrue(Files.isRegularFile(modelDir.resolve("tokenizer.json")));

        RagRerankProperties properties = new RagRerankProperties();
        properties.getLocal().setModelDir(modelDir.toString());
        properties.getLocal().setMaxLength(128);

        LocalOnnxCrossEncoderRerankService service = new LocalOnnxCrossEncoderRerankService(properties);
        service.init();
        try {
            List<VectorSearchService.SearchResult> results = service.rerank(
                    "how to troubleshoot prometheus alerts",
                    List.of(
                            candidate("1", "Prometheus alert troubleshooting and service health checks"),
                            candidate("2", "Redis cache TTL configuration"),
                            candidate("3", "MySQL schema migration guide")),
                    2);

            assertThat(results).hasSize(2);
            assertThat(results)
                    .allSatisfy(result -> {
                        assertThat(result.getRerankProvider()).isEqualTo("local-onnx");
                        assertThat(result.getRerankScore()).isNotNull();
                    });
        } finally {
            service.close();
        }
    }

    private VectorSearchService.SearchResult candidate(String id, String content) {
        VectorSearchService.SearchResult result = new VectorSearchService.SearchResult();
        result.setId(id);
        result.setContent(content);
        return result;
    }
}
