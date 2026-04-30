package org.example.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Setter
@Getter
@Configuration
@ConfigurationProperties(prefix = "rag.rerank")
public class RagRerankProperties {
    private Provider provider = Provider.NONE;
    private int candidateTopK = 50;
    private boolean failOpen = true;
    private Local local = new Local();
    private DashScope dashscope = new DashScope();

    public boolean isEnabled() {
        return provider != Provider.NONE;
    }

    public enum Provider {
        NONE,
        LOCAL_ONNX,
        DASHSCOPE
    }

    @Setter
    @Getter
    public static class Local {
        private String modelDir = "";
        private int maxLength = 512;
    }

    @Setter
    @Getter
    public static class DashScope {
        private String model = "qwen3-rerank";
        private String instruct = "Given a web search query, retrieve relevant passages that answer the query.";
    }
}
