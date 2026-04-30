package org.example.service;

import io.milvus.client.MilvusServiceClient;
import io.milvus.grpc.SearchResults;
import io.milvus.param.R;
import io.milvus.param.dml.SearchParam;
import io.milvus.response.SearchResultsWrapper;
import lombok.Getter;
import lombok.Setter;
import org.example.config.RagRerankProperties;
import org.example.constant.MilvusConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Service
public class VectorSearchService {

    private static final Logger logger = LoggerFactory.getLogger(VectorSearchService.class);

    @Autowired
    private MilvusServiceClient milvusClient;

    @Autowired
    private VectorEmbeddingService embeddingService;

    @Autowired
    private RerankProcessor rerankProcessor;

    @Autowired
    private RagRerankProperties rerankProperties;

    public List<SearchResult> searchSimilarDocuments(String query, int topK) {
        try {
            int finalTopK = Math.max(topK, 0);
            if (finalTopK == 0) {
                return List.of();
            }
            int searchTopK = rerankProperties.isEnabled()
                    ? Math.max(finalTopK, rerankProperties.getCandidateTopK())
                    : finalTopK;
            logger.info("Start vector search, query: {}, topK: {}, searchTopK: {}, rerankProvider: {}",
                    query, finalTopK, searchTopK, rerankProperties.getProvider());

            List<Float> queryVector = embeddingService.generateQueryVector(query);
            logger.debug("Query vector generated, dimension: {}", queryVector.size());

            SearchParam searchParam = SearchParam.newBuilder()
                    .withCollectionName(MilvusConstants.MILVUS_COLLECTION_NAME)
                    .withVectorFieldName("vector")
                    .withVectors(Collections.singletonList(queryVector))
                    .withTopK(searchTopK)
                    .withMetricType(io.milvus.param.MetricType.L2)
                    .withOutFields(List.of("id", "content", "metadata"))
                    .withParams("{\"nprobe\":10}")
                    .build();

            R<SearchResults> searchResponse = milvusClient.search(searchParam);
            if (searchResponse.getStatus() != 0) {
                throw new RuntimeException("Vector search failed: " + searchResponse.getMessage());
            }

            SearchResultsWrapper wrapper = new SearchResultsWrapper(searchResponse.getData().getResults());
            List<SearchResult> results = new ArrayList<>();

            for (int i = 0; i < wrapper.getRowRecords(0).size(); i++) {
                SearchResult result = new SearchResult();
                result.setId((String) wrapper.getIDScore(0).get(i).get("id"));
                result.setContent((String) wrapper.getFieldData("content", 0).get(i));
                result.setScore(wrapper.getIDScore(0).get(i).getScore());

                Object metadataObj = wrapper.getFieldData("metadata", 0).get(i);
                if (metadataObj != null) {
                    result.setMetadata(metadataObj.toString());
                }

                results.add(result);
            }

            List<SearchResult> finalResults = rerankProcessor.rerank(query, results, finalTopK);
            logger.info("Vector search completed, candidates: {}, returned: {}",
                    results.size(), finalResults.size());
            return finalResults;
        } catch (Exception e) {
            logger.error("Search similar documents failed", e);
            throw new RuntimeException("Search failed: " + e.getMessage(), e);
        }
    }

    @Setter
    @Getter
    public static class SearchResult {
        private String id;
        private String content;
        private float score;
        private String metadata;
        private Float rerankScore;
        private String rerankProvider;
    }
}
