package org.example.service;

import org.example.config.RagRerankProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class RerankProcessor {
    private static final Logger logger = LoggerFactory.getLogger(RerankProcessor.class);

    private final RerankService rerankService;
    private final RagRerankProperties properties;

    public RerankProcessor(RerankService rerankService, RagRerankProperties properties) {
        this.rerankService = rerankService;
        this.properties = properties;
    }

    public List<VectorSearchService.SearchResult> rerank(
            String query,
            List<VectorSearchService.SearchResult> results,
            int topK) {
        if (topK <= 0 || results.isEmpty()) {
            return List.of();
        }

        try {
            return rerankService.rerank(query, results, topK);
        } catch (Exception e) {
            if (!properties.isFailOpen()) {
                throw e;
            }
            logger.warn("Rerank failed, falling back to original vector order: {}", e.getMessage());
            return results.stream().limit(topK).toList();
        }
    }
}
