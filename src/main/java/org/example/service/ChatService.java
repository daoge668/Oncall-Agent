package org.example.service;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

@Service
public class ChatService {
    private static final Logger logger = LoggerFactory.getLogger(ChatService.class);

    private final AgentToolRegistry agentToolRegistry;
    private final LangGraphAgentService langGraphAgentService;

    @Value("${spring.ai.dashscope.api-key}")
    private String dashScopeApiKey;

    public ChatService(AgentToolRegistry agentToolRegistry,
                       LangGraphAgentService langGraphAgentService) {
        this.agentToolRegistry = agentToolRegistry;
        this.langGraphAgentService = langGraphAgentService;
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

    public String buildSystemPrompt(ChatHistoryService.PromptContext context) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("你是一个专业的智能 OnCall 助手，可以获取当前时间、搜索内部文档、查询 Prometheus 活动告警，并通过 MCP 工具查询外部日志系统。\n");
        prompt.append("当用户询问时间相关问题时，使用 getCurrentDateTime 工具。\n");
        prompt.append("当用户需要查询公司内部文档、流程、最佳实践或技术指南时，使用 queryInternalDocs 工具。\n");
        prompt.append("当用户需要查询 Prometheus 告警、监控指标或系统告警状态时，使用 queryPrometheusAlerts 工具；该工具直接调用真实 Prometheus API，不使用 mock 数据。\n");
        prompt.append("当用户需要查询腾讯云 CLS 或其他日志时，使用 MCP 提供的日志工具，不要使用本地 mock 日志工具。\n\n");

        if (context.summary() != null && !context.summary().isBlank()) {
            prompt.append("--- 压缩背景信息 ---\n");
            prompt.append(context.summary()).append("\n");
            prompt.append("--- 压缩背景信息结束 ---\n\n");
            prompt.append("压缩背景信息是较早对话的长期背景；最近原始对话优先级更高，如二者冲突，以最近原始对话为准。\n\n");
        }

        List<Map<String, String>> history = context.recentMessages();
        if (!history.isEmpty()) {
            prompt.append("--- 对话历史 ---\n");
            for (Map<String, String> msg : history) {
                String role = msg.get("role");
                String content = msg.get("content");
                if ("user".equals(role)) {
                    prompt.append("用户: ").append(content).append("\n");
                } else if ("assistant".equals(role)) {
                    prompt.append("助手: ").append(content).append("\n");
                } else if (LangGraphAgentService.TRACE_ROLE_TOOL_CALL.equals(role)) {
                    prompt.append("工具调用: ").append(content).append("\n");
                } else if (LangGraphAgentService.TRACE_ROLE_TOOL_RESULT.equals(role)) {
                    prompt.append("工具返回: ").append(content).append("\n");
                }
            }
            prompt.append("--- 对话历史结束 ---\n\n");
        }

        prompt.append("请基于以上对话历史，回答用户的新问题。");
        return prompt.toString();
    }

    public String summarizeContext(String previousSummary, List<Map<String, String>> messages, int maxToken) throws Exception {
        DashScopeApi dashScopeApi = createDashScopeApi();
        DashScopeChatModel summaryModel = createChatModel(dashScopeApi, 0.2, maxToken, 0.8);
        return langGraphAgentService.run(
                        summaryModel,
                        buildSummarySystemPrompt(),
                        buildSummaryUserPrompt(previousSummary, messages),
                        List.of())
                .answer();
    }

    private String buildSummarySystemPrompt() {
        return """
                你负责维护聊天会话的滚动背景摘要。请把旧摘要与新增对话合并为一份精炼摘要。
                必须保留：用户目标和偏好、已确认事实、账号/系统/服务名等关键上下文、已执行排查步骤和结论、未解决问题和待办、工具调用得到的重要结果。
                必须剔除：寒暄、重复解释、临时措辞、与后续决策无关的长篇原文。
                输出要求：只输出摘要正文；使用中文；结构清晰；不要编造未出现的信息；如果新增对话没有有效长期信息，保留旧摘要即可。
                """
                + "\n工具轨迹压缩要求：tool_call/tool_result 只保留由工具结果支持的结论、关键工具名、关键查询目标和失败原因；不要保留完整 JSON、长日志或大段原文。\n";
    }

    private String buildSummaryUserPrompt(String previousSummary, List<Map<String, String>> messages) {
        StringBuilder builder = new StringBuilder();
        builder.append("旧摘要：\n");
        builder.append(previousSummary == null || previousSummary.isBlank() ? "（无）" : previousSummary).append("\n\n");
        builder.append("本次需要压缩进摘要的对话：\n");
        for (Map<String, String> message : messages) {
            builder.append(summaryRoleLabel(message.get("role"))).append(": ").append(message.get("content")).append("\n");
        }
        builder.append("\n请输出合并后的新摘要。");
        return builder.toString();
    }

    private String summaryRoleLabel(String role) {
        if (LangGraphAgentService.TRACE_ROLE_TOOL_CALL.equals(role)) {
            return "tool_call";
        }
        if (LangGraphAgentService.TRACE_ROLE_TOOL_RESULT.equals(role)) {
            return "tool_result";
        }
        return role;
    }

    public ToolCallback[] getToolCallbacks() {
        return agentToolRegistry.allToolCallbacks();
    }

    public void logAvailableTools() {
        ToolCallback[] toolCallbacks = getToolCallbacks();
        logger.info("Available agent tools:");
        for (ToolCallback toolCallback : toolCallbacks) {
            logger.info(">>> {}", toolCallback.getToolDefinition().name());
        }
    }

    public LangGraphAgentService.AgentRunResult executeChat(DashScopeChatModel chatModel,
                                                            String systemPrompt,
                                                            String question) throws Exception {
        logger.info("Executing LangGraph chat graph");
        LangGraphAgentService.AgentRunResult result = langGraphAgentService
                .run(chatModel, systemPrompt, question, agentToolRegistry.allTools());
        logger.info("LangGraph chat completed, answer length: {}", result.answer().length());
        return result;
    }

    public String streamChat(DashScopeChatModel chatModel,
                             String systemPrompt,
                             String question,
                             Consumer<String> contentConsumer,
                             Consumer<String> statusConsumer) throws Exception {
        return streamChat(chatModel, systemPrompt, question, contentConsumer, statusConsumer, trace -> {
        });
    }

    public String streamChat(DashScopeChatModel chatModel,
                             String systemPrompt,
                             String question,
                             Consumer<String> contentConsumer,
                             Consumer<String> statusConsumer,
                             Consumer<LangGraphAgentService.ToolTraceMessage> traceConsumer) throws Exception {
        logger.info("Executing LangGraph streaming chat graph");
        return langGraphAgentService.stream(
                chatModel,
                systemPrompt,
                question,
                agentToolRegistry.allTools(),
                contentConsumer,
                statusConsumer,
                traceConsumer);
    }
}
