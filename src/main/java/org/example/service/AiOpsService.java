package org.example.service;

import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncEdgeAction;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

@Service
public class AiOpsService {
    private static final Logger logger = LoggerFactory.getLogger(AiOpsService.class);

    private static final String NODE_PLANNER = "planner";
    private static final String NODE_ROUTER = "router";
    private static final String NODE_EXECUTOR = "executor";
    private static final int MAX_ITERATIONS = 8;
    private static final int MAX_TOOL_FAILURES = 3;

    private final AgentToolRegistry agentToolRegistry;
    private final LangGraphAgentService langGraphAgentService;

    public AiOpsService(AgentToolRegistry agentToolRegistry,
                        LangGraphAgentService langGraphAgentService) {
        this.agentToolRegistry = agentToolRegistry;
        this.langGraphAgentService = langGraphAgentService;
    }

    public Optional<AiOpsState> executeAiOpsAnalysis(DashScopeChatModel chatModel) throws Exception {
        logger.info("开始执行 LangGraph4j AI Ops 多 Agent 协作流程");
        CompiledGraph<AgentState> graph = buildAiOpsGraph(chatModel);
        Optional<AgentState> finalState = graph.invoke(Map.of(
                "input", buildTaskPrompt(),
                "planner_plan", "",
                "executor_feedback", "",
                "final_report", "",
                "iteration_count", 0,
                "tool_failures", Map.<String, Integer>of(),
                "decision", "EXECUTE"));
        return finalState.map(state -> new AiOpsState(state.data()));
    }

    public Optional<String> extractFinalReport(AiOpsState state) {
        Object report = state.data().get("final_report");
        if (report instanceof String text && !text.isBlank()) {
            return Optional.of(text);
        }
        Object plannerPlan = state.data().get("planner_plan");
        if (plannerPlan instanceof String text && !text.isBlank()) {
            return Optional.of(text);
        }
        return Optional.empty();
    }

    private CompiledGraph<AgentState> buildAiOpsGraph(DashScopeChatModel chatModel) throws GraphStateException {
        Map<String, Channel<?>> channels = new HashMap<>();
        channels.put("input", Channels.base(() -> ""));
        channels.put("planner_plan", Channels.base(() -> ""));
        channels.put("executor_feedback", Channels.base(() -> ""));
        channels.put("final_report", Channels.base(() -> ""));
        channels.put("iteration_count", Channels.base(() -> 0));
        channels.put("tool_failures", Channels.base((Supplier<Map<String, Integer>>) Map::of));
        channels.put("decision", Channels.base(() -> "EXECUTE"));

        StateGraph<AgentState> graph = new StateGraph<>(channels, AgentState::new);
        graph.addNode(NODE_PLANNER, AsyncNodeAction.node_async(state -> runPlanner(chatModel, state)));
        graph.addNode(NODE_ROUTER, AsyncNodeAction.node_async(state -> Map.of()));
        graph.addNode(NODE_EXECUTOR, AsyncNodeAction.node_async(state -> runExecutor(chatModel, state)));
        graph.addEdge(GraphDefinition.START, NODE_PLANNER);
        graph.addEdge(NODE_PLANNER, NODE_ROUTER);
        graph.addConditionalEdges(
                NODE_ROUTER,
                AsyncEdgeAction.edge_async(this::routeAfterPlanner),
                Map.of(NODE_EXECUTOR, NODE_EXECUTOR, GraphDefinition.END, GraphDefinition.END));
        graph.addEdge(NODE_EXECUTOR, NODE_PLANNER);
        CompiledGraph<AgentState> compiled = graph.compile();
        compiled.setMaxIterations(MAX_ITERATIONS * 3);
        return compiled;
    }

    private Map<String, Object> runPlanner(DashScopeChatModel chatModel, AgentState state) throws Exception {
        int iteration = state.value("iteration_count", 0) + 1;
        if (iteration > MAX_ITERATIONS) {
            return Map.of(
                    "iteration_count", iteration,
                    "decision", "FINISH",
                    "final_report", buildFallbackReport("达到最大分析轮次，已停止继续排查。", state));
        }

        String prompt = """
                当前任务：
                %s

                最新执行反馈：
                %s

                当前轮次：%d/%d

                请输出下一步规划。如果需要继续执行工具查询，输出包含 decision=EXECUTE 的计划；如果证据足够或无法继续，直接输出完整 Markdown《告警分析报告》并包含 decision=FINISH。
                """.formatted(
                state.value("input", buildTaskPrompt()),
                state.value("executor_feedback", "暂无"),
                iteration,
                MAX_ITERATIONS);
        LangGraphAgentService.AgentRunResult result = langGraphAgentService.run(
                chatModel,
                buildPlannerPrompt(),
                prompt,
                agentToolRegistry.allTools());
        String plannerOutput = result.answer();
        String decision = determineDecision(plannerOutput);
        Map<String, Object> updates = new HashMap<>();
        updates.put("iteration_count", iteration);
        updates.put("planner_plan", plannerOutput);
        updates.put("decision", decision);
        if ("FINISH".equals(decision)) {
            updates.put("final_report", ensureMarkdownReport(plannerOutput, state));
        }
        return updates;
    }

    private Map<String, Object> runExecutor(DashScopeChatModel chatModel, AgentState state) throws Exception {
        String prompt = """
                Planner 最新计划：
                %s

                只执行计划中的第一步。必须优先调用真实工具收集证据，不能编造数据。执行完成后用 JSON 或结构化文本返回 status、summary、evidence、nextHint。
                """.formatted(state.value("planner_plan", ""));
        LangGraphAgentService.AgentRunResult result = langGraphAgentService.run(
                chatModel,
                buildExecutorPrompt(),
                prompt,
                agentToolRegistry.allTools());
        String feedback = result.answer();
        Map<String, Integer> failures = updateFailureCount(state, feedback);
        return Map.of(
                "executor_feedback", feedback,
                "tool_failures", failures);
    }

    private String routeAfterPlanner(AgentState state) {
        String report = state.value("final_report", "");
        String decision = state.value("decision", "EXECUTE");
        int iteration = state.value("iteration_count", 0);
        int failures = maxFailureCount(state);
        if (!report.isBlank() || "FINISH".equals(decision) || iteration >= MAX_ITERATIONS || failures >= MAX_TOOL_FAILURES) {
            return GraphDefinition.END;
        }
        return NODE_EXECUTOR;
    }

    private String determineDecision(String output) {
        if (output == null || output.isBlank()) {
            return "EXECUTE";
        }
        String upper = output.toUpperCase();
        if (upper.contains("DECISION=FINISH") || upper.contains("\"DECISION\":\"FINISH\"")
                || upper.contains("\"decision\":\"FINISH\"") || output.contains("# 告警分析报告")) {
            return "FINISH";
        }
        return "EXECUTE";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Integer> updateFailureCount(AgentState state, String feedback) {
        Map<String, Integer> current = state.<Map<String, Integer>>value("tool_failures").orElseGet(Map::of);
        Map<String, Integer> next = new HashMap<>(current);
        String lower = feedback == null ? "" : feedback.toLowerCase();
        boolean failed = lower.contains("failed")
                || lower.contains("error")
                || lower.contains("no_results")
                || lower.contains("失败")
                || lower.contains("无数据");
        next.put("executor", failed ? next.getOrDefault("executor", 0) + 1 : 0);
        return next;
    }

    @SuppressWarnings("unchecked")
    private int maxFailureCount(AgentState state) {
        return state.<Map<String, Integer>>value("tool_failures")
                .orElseGet(Map::of)
                .values()
                .stream()
                .mapToInt(Integer::intValue)
                .max()
                .orElse(0);
    }

    private String ensureMarkdownReport(String plannerOutput, AgentState state) {
        if (plannerOutput != null && plannerOutput.contains("# 告警分析报告")) {
            return plannerOutput;
        }
        return buildFallbackReport("Planner 已结束分析，但未输出标准 Markdown 报告。", state)
                + "\n\n## Planner 原始输出\n\n" + (plannerOutput == null ? "" : plannerOutput);
    }

    private String buildFallbackReport(String reason, AgentState state) {
        return """
                # 告警分析报告

                ---

                ## 活跃告警清单

                本次流程未能生成完整告警清单。

                ## 告警根因分析

                %s

                ## 已执行的排查步骤

                %s

                ## 结论

                当前无法给出确定根因。请检查 Prometheus、内部文档或 MCP 日志工具是否可用，并基于已有反馈继续人工排查。
                """.formatted(reason, state.value("executor_feedback", "暂无可用执行反馈。"));
    }

    private String buildTaskPrompt() {
        return "你是企业级 SRE，接到了自动化告警排查任务。请结合工具调用，执行规划、执行、再规划闭环，并最终按照固定模板输出《告警分析报告》。禁止编造虚假数据，如连续多次查询失败需诚实反馈无法完成的原因。";
    }

    private String buildPlannerPrompt() {
        return """
                你是 Planner Agent，同时承担 Replanner 角色。
                职责：
                1. 分析 Prometheus 告警、日志、内部文档等信息。
                2. 如果还需要证据，输出 decision=EXECUTE，并给出下一步只包含一个可执行动作的计划。
                3. 如果证据足够或无法继续，输出 decision=FINISH，并直接给出完整 Markdown 报告。
                4. 所有结论必须基于工具返回的真实内容；缺少证据时必须说明缺口。

                最终报告必须以 "# 告警分析报告" 开头，并包含：活跃告警清单、症状描述、证据、根因结论、处理建议、风险评估。
                """;
    }

    private String buildExecutorPrompt() {
        return """
                你是 Executor Agent。
                职责：
                1. 只执行 Planner 最新计划中的第一步。
                2. 按需调用 Prometheus、内部文档或 MCP 工具收集证据。
                3. 工具失败或无数据时如实返回失败原因、请求参数和下一步建议。
                4. 不要编造日志、指标、告警或文档内容。
                """;
    }

    public record AiOpsState(Map<String, Object> data) {
    }
}
