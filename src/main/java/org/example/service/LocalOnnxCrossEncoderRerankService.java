package org.example.service;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.example.config.RagRerankProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
@ConditionalOnProperty(prefix = "rag.rerank", name = "provider", havingValue = "local-onnx")
public class LocalOnnxCrossEncoderRerankService implements RerankService {
    private static final Logger logger = LoggerFactory.getLogger(LocalOnnxCrossEncoderRerankService.class);
    private static final String PROVIDER = "local-onnx";

    private final RagRerankProperties properties;
    private OrtEnvironment environment;
    private OrtSession session;
    private HuggingFaceTokenizer tokenizer;

    public LocalOnnxCrossEncoderRerankService(RagRerankProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void init() throws IOException, OrtException {
        Path modelDir = Path.of(properties.getLocal().getModelDir());
        Path modelPath = modelDir.resolve("model.onnx");
        Path tokenizerPath = modelDir.resolve("tokenizer.json");

        if (!Files.isRegularFile(modelPath)) {
            throw new IllegalStateException("Local rerank ONNX model not found: " + modelPath);
        }
        if (!Files.isRegularFile(tokenizerPath)) {
            throw new IllegalStateException("Local rerank tokenizer not found: " + tokenizerPath);
        }

        environment = OrtEnvironment.getEnvironment();
        session = environment.createSession(modelPath.toString(), new OrtSession.SessionOptions());
        tokenizer = HuggingFaceTokenizer.newInstance(tokenizerPath);
        logger.info("Local ONNX rerank model loaded from {}", modelDir);
    }

    @PreDestroy
    public void close() throws OrtException {
        if (tokenizer != null) {
            tokenizer.close();
        }
        if (session != null) {
            session.close();
        }
    }

    @Override
    public List<VectorSearchService.SearchResult> rerank(
            String query,
            List<VectorSearchService.SearchResult> candidates,
            int topN) {
        if (candidates.isEmpty()) {
            return candidates;
        }

        List<VectorSearchService.SearchResult> scored = new ArrayList<>(candidates.size());
        for (VectorSearchService.SearchResult candidate : candidates) {
            try {
                float score = score(query, candidate.getContent());
                candidate.setRerankScore(score);
                candidate.setRerankProvider(PROVIDER);
                scored.add(candidate);
            } catch (Exception e) {
                throw new RuntimeException("Local ONNX rerank failed for candidate " + candidate.getId(), e);
            }
        }

        return scored.stream()
                .sorted(Comparator.comparing(
                        VectorSearchService.SearchResult::getRerankScore,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(topN)
                .toList();
    }

    private float score(String query, String document) throws OrtException {
        Encoding encoding = tokenizer.encode(query, document == null ? "" : document);
        long[] inputIds = truncate(encoding.getIds());
        long[] attentionMask = truncate(encoding.getAttentionMask());
        long[] typeIds = truncate(encoding.getTypeIds());

        Map<String, OnnxTensor> inputs = new HashMap<>();
        try {
            addTensorIfExpected(inputs, "input_ids", inputIds);
            addTensorIfExpected(inputs, "attention_mask", attentionMask);
            addTensorIfExpected(inputs, "token_type_ids", typeIds);

            try (OrtSession.Result result = session.run(inputs)) {
                if (result.size() == 0) {
                    throw new IllegalStateException("Local ONNX rerank returned no outputs");
                }
                return extractScore(result.get(0));
            }
        } finally {
            for (OnnxTensor tensor : inputs.values()) {
                tensor.close();
            }
        }
    }

    private void addTensorIfExpected(Map<String, OnnxTensor> inputs, String name, long[] values) throws OrtException {
        if (!session.getInputNames().contains(name)) {
            return;
        }
        inputs.put(name, OnnxTensor.createTensor(environment, new long[][]{values}));
    }

    private long[] truncate(long[] values) {
        int maxLength = properties.getLocal().getMaxLength();
        if (maxLength <= 0 || values.length <= maxLength) {
            return values;
        }

        long[] truncated = new long[maxLength];
        System.arraycopy(values, 0, truncated, 0, maxLength);
        return truncated;
    }

    private float extractScore(OnnxValue value) throws OrtException {
        Object rawValue = value.getValue();
        if (rawValue instanceof float[][] scores) {
            return scores[0][scores[0].length - 1];
        }
        if (rawValue instanceof float[] scores) {
            return scores[scores.length - 1];
        }
        if (rawValue instanceof double[][] scores) {
            return (float) scores[0][scores[0].length - 1];
        }
        if (rawValue instanceof double[] scores) {
            return (float) scores[scores.length - 1];
        }
        if (rawValue instanceof Number score) {
            return score.floatValue();
        }
        throw new IllegalStateException("Unsupported ONNX rerank output type: " + rawValue.getClass().getName());
    }
}
