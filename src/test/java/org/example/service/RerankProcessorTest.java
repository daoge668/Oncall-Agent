package org.example.service;

import org.example.config.RagRerankProperties;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RerankProcessorTest {

    @Test
    void rerankSortsByRerankScoreAndTruncates() {
        RagRerankProperties properties = new RagRerankProperties();
        RerankProcessor processor = new RerankProcessor((query, candidates, topN) -> candidates.stream()
                .peek(candidate -> candidate.setRerankScore(scoreFor(candidate.getId())))
                .sorted(Comparator.comparing(
                        VectorSearchService.SearchResult::getRerankScore,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(topN)
                .toList(), properties);

        List<VectorSearchService.SearchResult> results = processor.rerank(
                "query",
                List.of(result("a"), result("b"), result("c")),
                2);

        assertThat(results).extracting(VectorSearchService.SearchResult::getId)
                .containsExactly("b", "c");
    }

    @Test
    void rerankFallsBackToVectorOrderWhenFailOpen() {
        RagRerankProperties properties = new RagRerankProperties();
        properties.setFailOpen(true);
        RerankProcessor processor = new RerankProcessor(failingService(), properties);

        List<VectorSearchService.SearchResult> results = processor.rerank(
                "query",
                List.of(result("a"), result("b"), result("c")),
                2);

        assertThat(results).extracting(VectorSearchService.SearchResult::getId)
                .containsExactly("a", "b");
    }

    @Test
    void rerankThrowsWhenFailClosed() {
        RagRerankProperties properties = new RagRerankProperties();
        properties.setFailOpen(false);
        RerankProcessor processor = new RerankProcessor(failingService(), properties);

        assertThatThrownBy(() -> processor.rerank("query", List.of(result("a")), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");
    }

    private RerankService failingService() {
        return (query, candidates, topN) -> {
            throw new IllegalStateException("boom");
        };
    }

    private Float scoreFor(String id) {
        return switch (id) {
            case "b" -> 0.9f;
            case "c" -> 0.7f;
            default -> 0.1f;
        };
    }

    private VectorSearchService.SearchResult result(String id) {
        VectorSearchService.SearchResult result = new VectorSearchService.SearchResult();
        result.setId(id);
        result.setContent(id + " content");
        return result;
    }
}
