package org.example.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.example.config.RagRerankProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Service
@ConditionalOnProperty(prefix = "rag.rerank", name = "provider", havingValue = "dashscope")
public class DashScopeRerankService implements RerankService {
    private static final Logger logger = LoggerFactory.getLogger(DashScopeRerankService.class);
    private static final String RERANK_URL = "https://dashscope.aliyuncs.com/compatible-api/v1/reranks";

    private final RestClient restClient;
    private final RagRerankProperties properties;
    private final String apiKey;

    public DashScopeRerankService(RestClient.Builder restClientBuilder,
                                  RagRerankProperties properties,
                                  @Value("${dashscope.api.key}") String apiKey) {
        this.restClient = restClientBuilder.build();
        this.properties = properties;
        this.apiKey = apiKey;
    }

    @Override
    public List<VectorSearchService.SearchResult> rerank(
            String query,
            List<VectorSearchService.SearchResult> candidates,
            int topN) {
        if (candidates.isEmpty()) {
            return candidates;
        }

        List<String> documents = candidates.stream()
                .map(VectorSearchService.SearchResult::getContent)
                .toList();

        DashScopeRerankRequest request = new DashScopeRerankRequest(
                properties.getDashscope().getModel(),
                query,
                documents,
                Math.min(topN, documents.size()),
                properties.getDashscope().getInstruct());

        DashScopeRerankResponse response = restClient.post()
                .uri(RERANK_URL)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> headers.setBearerAuth(apiKey))
                .body(request)
                .retrieve()
                .body(DashScopeRerankResponse.class);

        if (response == null || response.results() == null) {
            throw new IllegalStateException("DashScope rerank response is empty");
        }

        List<VectorSearchService.SearchResult> reranked = new ArrayList<>();
        for (DashScopeRerankResult result : response.results()) {
            Integer index = result.index();
            if (index == null || index < 0 || index >= candidates.size()) {
                logger.warn("Ignore DashScope rerank result with invalid index: {}", index);
                continue;
            }

            VectorSearchService.SearchResult searchResult = candidates.get(index);
            searchResult.setRerankScore(result.relevanceScore() == null ? null : result.relevanceScore().floatValue());
            searchResult.setRerankProvider("dashscope");
            reranked.add(searchResult);
        }

        return reranked.stream()
                .sorted(Comparator.comparing(
                        VectorSearchService.SearchResult::getRerankScore,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(topN)
                .toList();
    }

    record DashScopeRerankRequest(
            String model,
            String query,
            List<String> documents,
            @JsonProperty("top_n") int topN,
            String instruct) {
    }

    record DashScopeRerankResponse(List<DashScopeRerankResult> results) {
    }

    record DashScopeRerankResult(
            Integer index,
            @JsonProperty("relevance_score") Double relevanceScore) {
    }
}
