package org.example.service;

import org.example.agent.tool.DateTimeTools;
import org.example.agent.tool.InternalDocsTools;
import org.example.agent.tool.QueryMetricsTools;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.function.FunctionToolCallback;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class AgentToolRegistryTest {

    @Test
    void mergesLocalAndMcpTools() {
        ToolCallback mcpTool = FunctionToolCallback
                .builder("mcpEcho", () -> "ok")
                .description("mcp echo")
                .build();
        AgentToolRegistry registry = new AgentToolRegistry(
                new DateTimeTools(),
                new InternalDocsTools(mock(VectorSearchService.class)),
                new QueryMetricsTools(),
                ToolCallbackProvider.from(mcpTool));

        List<String> names = registry.allTools().stream()
                .map(callback -> callback.getToolDefinition().name())
                .toList();

        assertThat(names).contains("getCurrentDateTime", "queryInternalDocs", "queryPrometheusAlerts", "mcpEcho");
    }

    @Test
    void worksWhenMcpHasNoTools() {
        AgentToolRegistry registry = new AgentToolRegistry(
                new DateTimeTools(),
                new InternalDocsTools(mock(VectorSearchService.class)),
                new QueryMetricsTools(),
                ToolCallbackProvider.from());

        assertThat(registry.allTools())
                .extracting(callback -> callback.getToolDefinition().name())
                .containsExactlyInAnyOrder("getCurrentDateTime", "queryInternalDocs", "queryPrometheusAlerts");
    }
}
