package org.example.service;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import com.alibaba.cloud.ai.graph.exception.GraphRunnerException;
import org.example.agent.tool.DateTimeTools;
import org.example.agent.tool.InternalDocsTools;
import org.example.agent.tool.QueryMetricsTools;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class ChatService {
    private static final Logger logger = LoggerFactory.getLogger(ChatService.class);

    private final InternalDocsTools internalDocsTools;
    private final DateTimeTools dateTimeTools;
    private final QueryMetricsTools queryMetricsTools;
    private final ToolCallbackProvider tools;

    @Value("${spring.ai.dashscope.api-key}")
    private String dashScopeApiKey;

    public ChatService(InternalDocsTools internalDocsTools,
                       DateTimeTools dateTimeTools,
                       QueryMetricsTools queryMetricsTools,
                       ToolCallbackProvider tools) {
        this.internalDocsTools = internalDocsTools;
        this.dateTimeTools = dateTimeTools;
        this.queryMetricsTools = queryMetricsTools;
        this.tools = tools;
    }

    public DashScopeApi createDashScopeApi() {
        return DashScopeApi.builder()
                .apiKey(dashScopeApiKey)
                .build();
    }

    public DashScopeChatModel createChatModel(DashScopeApi dashScopeApi, double temperature, int maxToken, double topP) {
        return DashScopeChatModel.builder()
                .dashScopeApi(dashScopeApi)
                .defaultOptions(DashScopeChatOptions.builder()
                        .withModel(DashScopeChatModel.DEFAULT_MODEL_NAME)
                        .withTemperature(temperature)
                        .withMaxToken(maxToken)
                        .withTopP(topP)
                        .build())
                .build();
    }

    public DashScopeChatModel createStandardChatModel(DashScopeApi dashScopeApi) {
        return createChatModel(dashScopeApi, 0.7, 2000, 0.9);
    }

    public String buildSystemPrompt(List<Map<String, String>> history) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("你是一个专业的智能 OnCall 助手，可以获取当前时间、搜索内部文档、查询 Prometheus 活动告警，并通过 MCP 工具查询外部日志系统。\n");
        prompt.append("当用户询问时间相关问题时，使用 getCurrentDateTime 工具。\n");
        prompt.append("当用户需要查询公司内部文档、流程、最佳实践或技术指南时，使用 queryInternalDocs 工具。\n");
        prompt.append("当用户需要查询 Prometheus 告警、监控指标或系统告警状态时，使用 queryPrometheusAlerts 工具；该工具直接调用真实 Prometheus API，不使用 mock 数据。\n");
        prompt.append("当用户需要查询腾讯云 CLS 或其他日志时，使用 MCP 提供的日志工具，不要使用本地 mock 日志工具。\n\n");

        if (!history.isEmpty()) {
            prompt.append("--- 对话历史 ---\n");
            for (Map<String, String> msg : history) {
                String role = msg.get("role");
                String content = msg.get("content");
                if ("user".equals(role)) {
                    prompt.append("用户: ").append(content).append("\n");
                } else if ("assistant".equals(role)) {
                    prompt.append("助手: ").append(content).append("\n");
                }
            }
            prompt.append("--- 对话历史结束 ---\n\n");
        }

        prompt.append("请基于以上对话历史，回答用户的新问题。");
        return prompt.toString();
    }

    public Object[] buildMethodToolsArray() {
        return new Object[]{dateTimeTools, internalDocsTools, queryMetricsTools};
    }

    public ToolCallback[] getToolCallbacks() {
        return tools.getToolCallbacks();
    }

    public void logAvailableTools() {
        ToolCallback[] toolCallbacks = tools.getToolCallbacks();
        logger.info("Available MCP tools:");
        for (ToolCallback toolCallback : toolCallbacks) {
            logger.info(">>> {}", toolCallback.getToolDefinition().name());
        }
    }

    public ReactAgent createReactAgent(DashScopeChatModel chatModel, String systemPrompt) {
        return ReactAgent.builder()
                .name("intelligent_assistant")
                .model(chatModel)
                .systemPrompt(systemPrompt)
                .methodTools(buildMethodToolsArray())
                .tools(getToolCallbacks())
                .build();
    }

    public String executeChat(ReactAgent agent, String question) throws GraphRunnerException {
        logger.info("Executing ReactAgent.call()");
        AssistantMessage response = agent.call(question);
        String answer = response.getText();
        logger.info("ReactAgent chat completed, answer length: {}", answer.length());
        return answer;
    }
}
