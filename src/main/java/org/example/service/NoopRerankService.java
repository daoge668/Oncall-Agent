package org.example.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@ConditionalOnProperty(prefix = "rag.rerank", name = "provider", havingValue = "none", matchIfMissing = true)
public class NoopRerankService implements RerankService {
    @Override
    public List<VectorSearchService.SearchResult> rerank(
            String query,
            List<VectorSearchService.SearchResult> candidates,
            int topN) {
        return candidates.stream().limit(topN).toList();
    }
}
