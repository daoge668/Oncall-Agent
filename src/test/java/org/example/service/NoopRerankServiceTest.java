package org.example.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NoopRerankServiceTest {

    @Test
    void rerankKeepsOriginalOrderAndTruncates() {
        NoopRerankService service = new NoopRerankService();

        List<VectorSearchService.SearchResult> results = service.rerank(
                "query",
                List.of(result("a"), result("b"), result("c")),
                2);

        assertThat(results).extracting(VectorSearchService.SearchResult::getId)
                .containsExactly("a", "b");
    }

    private VectorSearchService.SearchResult result(String id) {
        VectorSearchService.SearchResult result = new VectorSearchService.SearchResult();
        result.setId(id);
        result.setContent(id + " content");
        return result;
    }
}
