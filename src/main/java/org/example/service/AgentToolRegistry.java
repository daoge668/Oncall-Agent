package org.example.service;

import org.example.agent.tool.DateTimeTools;
import org.example.agent.tool.InternalDocsTools;
import org.example.agent.tool.QueryMetricsTools;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Service
public class AgentToolRegistry {
    private final DateTimeTools dateTimeTools;
    private final InternalDocsTools internalDocsTools;
    private final QueryMetricsTools queryMetricsTools;
    private final ToolCallbackProvider mcpTools;

    public AgentToolRegistry(DateTimeTools dateTimeTools,
                             InternalDocsTools internalDocsTools,
                             QueryMetricsTools queryMetricsTools,
                             ToolCallbackProvider mcpTools) {
        this.dateTimeTools = dateTimeTools;
        this.internalDocsTools = internalDocsTools;
        this.queryMetricsTools = queryMetricsTools;
        this.mcpTools = mcpTools;
    }

    public List<ToolCallback> allTools() {
        List<ToolCallback> callbacks = new ArrayList<>();
        callbacks.addAll(Arrays.asList(localTools()));
        if (mcpTools != null) {
            callbacks.addAll(Arrays.asList(mcpTools.getToolCallbacks()));
        }
        return callbacks;
    }

    public ToolCallback[] allToolCallbacks() {
        return allTools().toArray(ToolCallback[]::new);
    }

    public ToolCallback[] localTools() {
        return ToolCallbacks.from(dateTimeTools, internalDocsTools, queryMetricsTools);
    }
}
