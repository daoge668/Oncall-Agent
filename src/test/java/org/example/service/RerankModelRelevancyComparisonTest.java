package org.example.service;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import org.example.config.RagRerankProperties;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.evaluation.RelevancyEvaluator;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.evaluation.EvaluationResponse;
import org.springframework.core.io.FileSystemResource;
import org.springframework.util.StringUtils;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.web.client.RestClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class RerankModelRelevancyComparisonTest {

    private static final String ENABLED_PROPERTY = "rerank.comparison.enabled";
    private static final String QUERY = "How should an on-call engineer troubleshoot a Prometheus alert for a service?";
    private static final String EXPECTED_RESPONSE = """
            Check the active Prometheus alert, identify the affected service, inspect service health,
            error rate and latency metrics, then use the runbook or internal documentation to decide
            the mitigation steps.
            """;

    @Test
    void compareRerankModelsWithSpringRelevancyEvaluator() throws Exception {
        assumeTrue(Boolean.getBoolean(ENABLED_PROPERTY),
                "Run manually with -D" + ENABLED_PROPERTY + "=true because this test can call external model APIs.");

        String apiKey = resolveDashScopeApiKey();
        assumeTrue(StringUtils.hasText(apiKey),
                "DashScope API key is required for Spring AI RelevancyEvaluator.");

        RelevancyEvaluator relevancyEvaluator = RelevancyEvaluator.builder()
                .chatClientBuilder(ChatClient.builder(evaluatorChatModel(apiKey)))
                .build();

        List<ModelEvaluation> evaluations = new ArrayList<>();
        evaluations.add(evaluate("none", new NoopRerankService(), relevancyEvaluator));

        Path localModelDir = Path.of("models/rerank/ms-marco-MiniLM-L-6-v2");
        if (Files.isRegularFile(localModelDir.resolve("model.onnx"))
                && Files.isRegularFile(localModelDir.resolve("tokenizer.json"))) {
            RagRerankProperties localProperties = new RagRerankProperties();
            localProperties.getLocal().setModelDir(localModelDir.toString());
            localProperties.getLocal().setMaxLength(256);

            LocalOnnxCrossEncoderRerankService localService = new LocalOnnxCrossEncoderRerankService(localProperties);
            localService.init();
            try {
                evaluations.add(evaluate("local-onnx", localService, relevancyEvaluator));
            } finally {
                localService.close();
            }
        }

        RagRerankProperties dashScopeProperties = new RagRerankProperties();
        dashScopeProperties.getDashscope().setModel("qwen3-rerank");
        dashScopeProperties.getDashscope()
                .setInstruct("Given a technical support query, retrieve relevant troubleshooting passages.");
        evaluations.add(evaluate("dashscope-qwen3-rerank",
                new DashScopeRerankService(RestClient.builder(), dashScopeProperties, apiKey),
                relevancyEvaluator));

        printComparison(evaluations);

        assertThat(evaluations).extracting(ModelEvaluation::model).contains("none");
        assertThat(evaluations.stream().filter(evaluation -> !"none".equals(evaluation.model())).count())
                .isGreaterThanOrEqualTo(1);
        assertThat(evaluations)
                .allSatisfy(evaluation -> assertThat(evaluation.topDocuments()).isNotEmpty());
    }

    private ModelEvaluation evaluate(
            String model,
            RerankService rerankService,
            RelevancyEvaluator relevancyEvaluator) {
        List<VectorSearchService.SearchResult> topDocuments = rerankService.rerank(QUERY, candidates(), 2);
        List<Document> contextDocuments = topDocuments.stream()
                .limit(1)
                .map(result -> new Document(result.getContent()))
                .toList();

        EvaluationResponse response = relevancyEvaluator.evaluate(
                new EvaluationRequest(QUERY, contextDocuments, EXPECTED_RESPONSE));

        return new ModelEvaluation(model, topDocuments, response.isPass(), response.getScore());
    }

    private DashScopeChatModel evaluatorChatModel(String apiKey) {
        return DashScopeChatModel.builder()
                .dashScopeApi(DashScopeApi.builder().apiKey(apiKey).build())
                .defaultOptions(DashScopeChatOptions.builder()
                        .withModel(DashScopeChatModel.DEFAULT_MODEL_NAME)
                        .withTemperature(0.0)
                        .withMaxToken(8)
                        .withTopP(0.1)
                        .build())
                .build();
    }

    private List<VectorSearchService.SearchResult> candidates() {
        return List.of(
                candidate("redis-cache", "Redis cache troubleshooting focuses on key expiration, TTL, memory eviction, and serialization issues."),
                candidate("prometheus-alert", "Prometheus alert troubleshooting starts by checking active alerts, affected service labels, service health, error rate, latency, and runbook mitigation steps."),
                candidate("mysql-schema", "MySQL schema migration guidance covers table changes, index backfills, transaction locks, and rollback plans."),
                candidate("internal-runbook", "Internal on-call runbooks describe how to combine monitoring evidence, service ownership, recent deployments, and incident notes before mitigation.")
        );
    }

    private VectorSearchService.SearchResult candidate(String id, String content) {
        VectorSearchService.SearchResult result = new VectorSearchService.SearchResult();
        result.setId(id);
        result.setContent(content);
        result.setScore(syntheticVectorScore(id));
        return result;
    }

    private float syntheticVectorScore(String id) {
        return switch (id) {
            case "redis-cache" -> 0.95f;
            case "prometheus-alert" -> 0.70f;
            case "mysql-schema" -> 0.60f;
            case "internal-runbook" -> 0.55f;
            default -> 0.0f;
        };
    }

    private String resolveDashScopeApiKey() {
        String apiKey = firstText(
                System.getProperty("dashscope.api.key"),
                System.getProperty("spring.ai.dashscope.api-key"),
                System.getenv("DASHSCOPE_API_KEY"));
        if (StringUtils.hasText(apiKey)) {
            return apiKey;
        }

        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource("src/main/resources/application.yml"));
        Properties properties = yaml.getObject();
        if (properties == null) {
            return "";
        }
        return firstText(
                properties.getProperty("dashscope.api.key"),
                properties.getProperty("spring.ai.dashscope.api-key"));
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return "";
    }

    private void printComparison(List<ModelEvaluation> evaluations) {
        System.out.println();
        System.out.println("Rerank relevancy comparison with Spring AI RelevancyEvaluator");
        evaluations.stream()
                .sorted(Comparator.comparing(ModelEvaluation::model))
                .forEach(evaluation -> {
                    String topIds = evaluation.topDocuments().stream()
                            .map(result -> "%s(score=%s,rerank=%s)".formatted(
                                    result.getId(),
                                    result.getScore(),
                                    result.getRerankScore()))
                            .toList()
                            .toString();
                    System.out.printf("- %s: pass=%s, evaluatorScore=%.1f, top=%s%n",
                            evaluation.model(), evaluation.pass(), evaluation.evaluatorScore(), topIds);
                });
    }

    private record ModelEvaluation(
            String model,
            List<VectorSearchService.SearchResult> topDocuments,
            boolean pass,
            float evaluatorScore) {
    }
}
