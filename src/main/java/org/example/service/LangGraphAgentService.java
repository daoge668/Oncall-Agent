package org.example.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncEdgeAction;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.spring.ai.serializer.jackson.SpringAIJacksonStateSerializer;
import org.bsc.langgraph4j.spring.ai.tool.SpringAIToolService;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Service
public class LangGraphAgentService {
    public static final String TRACE_ROLE_TOOL_CALL = "tool_call";
    public static final String TRACE_ROLE_TOOL_RESULT = "tool_result";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String NODE_MODEL = "call_model";
    private static final String NODE_TOOLS = "tools";
    private static final String STATE_MESSAGES = "messages";
    private static final String STATE_ANSWER = "answer";
    private static final String STATE_LAST_TOOL_NAME = "last_tool_name";

    public AgentRunResult run(ChatModel chatModel,
                              String systemPrompt,
                              String userPrompt,
                              List<ToolCallback> tools) throws Exception {
        CompiledGraph<AgentState> graph = buildReactGraph(chatModel, tools);
        Optional<AgentState> finalState = graph.invoke(initialInput(systemPrompt, userPrompt));
        String answer = finalState
                .flatMap(state -> state.<String>value(STATE_ANSWER))
                .orElse("");
        AgentState state = finalState.orElse(new AgentState(Map.of()));
        return new AgentRunResult(answer, state, extractToolTraceMessages(state));
    }

    public String stream(ChatModel chatModel,
                         String systemPrompt,
                         String userPrompt,
                         List<ToolCallback> tools,
                         Consumer<String> contentConsumer,
                         Consumer<String> statusConsumer) throws Exception {
        return stream(chatModel, systemPrompt, userPrompt, tools, contentConsumer, statusConsumer, trace -> {
        });
    }

    public String stream(ChatModel chatModel,
                         String systemPrompt,
                         String userPrompt,
                         List<ToolCallback> tools,
                         Consumer<String> contentConsumer,
                         Consumer<String> statusConsumer,
                         Consumer<ToolTraceMessage> traceConsumer) throws Exception {
        List<Message> messages = initialMessages(systemPrompt, userPrompt);
        SpringAIToolService toolService = new SpringAIToolService(tools);
        StringBuilder fullAnswer = new StringBuilder();

        for (int i = 0; i < 20; i++) {
            AssistantMessage assistantMessage = streamModelOnce(chatModel, messages, tools, contentConsumer, fullAnswer);
            messages.add(assistantMessage);
            if (!assistantMessage.hasToolCalls()) {
                return fullAnswer.toString();
            }

            List<AssistantMessage.ToolCall> toolCalls = assistantMessage.getToolCalls();
            toolCalls.forEach(toolCall -> acceptTrace(traceConsumer, toolCallTrace(toolCall)));
            String toolNames = toolCalls.stream()
                    .map(AssistantMessage.ToolCall::name)
                    .distinct()
                    .collect(Collectors.joining(", "));
            if (!toolNames.isBlank()) {
                statusConsumer.accept("正在调用工具: " + toolNames);
            }

            ToolResponseMessage toolResponseMessage = executeToolsSafely(toolService, toolCalls, Map.of());
            messages.add(toolResponseMessage);
            toolResponseMessage.getResponses()
                    .forEach(response -> acceptTrace(traceConsumer, toolResultTrace(response)));
            if (!toolNames.isBlank()) {
                statusConsumer.accept("工具调用完成: " + toolNames);
            }
        }

        if (fullAnswer.isEmpty()) {
            statusConsumer.accept("达到最大工具调用轮次，未生成最终回答。");
        }
        return fullAnswer.toString();
    }

    private AssistantMessage streamModelOnce(ChatModel chatModel,
                                             List<Message> messages,
                                             List<ToolCallback> tools,
                                             Consumer<String> contentConsumer,
                                             StringBuilder fullAnswer) {
        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(tools)
                .internalToolExecutionEnabled(false)
                .build();
        StringBuilder content = new StringBuilder();
        List<AssistantMessage.ToolCall> toolCalls = new ArrayList<>();

        chatModel.stream(new Prompt(messages, options))
                .doOnNext(response -> {
                    if (response == null || response.getResult() == null) {
                        return;
                    }
                    AssistantMessage chunk = response.getResult().getOutput();
                    if (chunk == null) {
                        return;
                    }
                    String text = chunk.getText();
                    if (text != null && !text.isEmpty()) {
                        content.append(text);
                        fullAnswer.append(text);
                        contentConsumer.accept(text);
                    }
                    if (chunk.hasToolCalls()) {
                        for (AssistantMessage.ToolCall toolCall : chunk.getToolCalls()) {
                            if (toolCalls.stream().noneMatch(existing -> sameToolCall(existing, toolCall))) {
                                toolCalls.add(toolCall);
                            }
                        }
                    }
                })
                .blockLast();

        return AssistantMessage.builder()
                .content(content.toString())
                .toolCalls(toolCalls)
                .build();
    }

    private boolean sameToolCall(AssistantMessage.ToolCall left, AssistantMessage.ToolCall right) {
        if (left.id() != null && right.id() != null) {
            return left.id().equals(right.id());
        }
        return Objects.equals(left.name(), right.name())
                && Objects.equals(left.arguments(), right.arguments());
    }

    private CompiledGraph<AgentState> buildReactGraph(ChatModel chatModel,
                                                      List<ToolCallback> tools) throws GraphStateException {
        Map<String, Channel<?>> channels = new HashMap<>();
        channels.put(STATE_MESSAGES, Channels.appender(ArrayList::new));
        channels.put(STATE_ANSWER, Channels.base(() -> ""));
        channels.put(STATE_LAST_TOOL_NAME, Channels.base(() -> ""));

        SpringAIToolService toolService = new SpringAIToolService(tools);
        StateGraph<AgentState> graph = new StateGraph<>(
                channels,
                new SpringAIJacksonStateSerializer<>(AgentState::new));
        graph.addNode(NODE_MODEL, AsyncNodeAction.node_async(state -> callModel(chatModel, tools, state)));
        graph.addNode(NODE_TOOLS, AsyncNodeAction.node_async(state -> callTools(toolService, state)));
        graph.addEdge(GraphDefinition.START, NODE_MODEL);
        graph.addConditionalEdges(
                NODE_MODEL,
                AsyncEdgeAction.edge_async(state -> lastAssistantMessage(state)
                        .filter(AssistantMessage::hasToolCalls)
                        .map(message -> NODE_TOOLS)
                        .orElse(GraphDefinition.END)),
                Map.of(NODE_TOOLS, NODE_TOOLS, GraphDefinition.END, GraphDefinition.END));
        graph.addEdge(NODE_TOOLS, NODE_MODEL);
        CompiledGraph<AgentState> compiled = graph.compile();
        compiled.setMaxIterations(100);
        return compiled;
    }

    private Map<String, Object> callModel(ChatModel chatModel,
                                          List<ToolCallback> tools,
                                          AgentState state) {
        List<Message> messages = messages(state);
        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(tools)
                .internalToolExecutionEnabled(false)
                .build();
        ChatResponse response = chatModel.call(new Prompt(messages, options));
        AssistantMessage assistantMessage = response.getResult().getOutput();
        Map<String, Object> updates = new HashMap<>();
        updates.put(STATE_MESSAGES, List.of(assistantMessage));
        if (!assistantMessage.hasToolCalls()) {
            updates.put(STATE_ANSWER, Objects.toString(assistantMessage.getText(), ""));
        }
        return updates;
    }

    private Map<String, Object> callTools(SpringAIToolService toolService, AgentState state) {
        AssistantMessage assistantMessage = lastAssistantMessage(state)
                .orElseThrow(() -> new IllegalStateException("No assistant tool call found"));
        List<AssistantMessage.ToolCall> toolCalls = assistantMessage.getToolCalls();
        ToolResponseMessage toolResponseMessage = executeToolsSafely(toolService, toolCalls, state.data());
        String toolName = toolCalls.isEmpty() ? "" : toolCalls.get(toolCalls.size() - 1).name();
        return Map.of(
                STATE_MESSAGES, List.of(toolResponseMessage),
                STATE_LAST_TOOL_NAME, toolName);
    }

    private ToolResponseMessage executeToolsSafely(SpringAIToolService toolService,
                                                   List<AssistantMessage.ToolCall> toolCalls,
                                                   Map<String, Object> toolContext) {
        try {
            SpringAIToolService.ExecuteFunctionsResult result = toolService
                    .executeFunctions(toolCalls, toolContext)
                    .join();
            return ToolResponseMessage.builder()
                    .responses(result.toolResponses())
                    .build();
        } catch (CompletionException e) {
            return toolFailureResponse(toolCalls, unwrap(e));
        } catch (Exception e) {
            return toolFailureResponse(toolCalls, e);
        }
    }

    private ToolResponseMessage toolFailureResponse(List<AssistantMessage.ToolCall> toolCalls, Throwable error) {
        List<ToolResponseMessage.ToolResponse> responses = toolCalls.stream()
                .map(toolCall -> new ToolResponseMessage.ToolResponse(
                        toolCall.id(),
                        toolCall.name(),
                        toolFailurePayload(toolCall, error)))
                .toList();
        return ToolResponseMessage.builder()
                .responses(responses)
                .build();
    }

    private String toolFailurePayload(AssistantMessage.ToolCall toolCall, Throwable error) {
        Map<String, Object> content = new HashMap<>();
        content.put("type", TRACE_ROLE_TOOL_RESULT);
        content.put("error", true);
        content.put("toolName", toolCall.name());
        content.put("message", errorMessage(error));
        return toJson(content);
    }

    private Throwable unwrap(CompletionException e) {
        return e.getCause() == null ? e : e.getCause();
    }

    private String errorMessage(Throwable error) {
        if (error == null) {
            return "Unknown tool execution error";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private Map<String, Object> initialInput(String systemPrompt, String userPrompt) {
        return Map.of(STATE_MESSAGES, initialMessages(systemPrompt, userPrompt));
    }

    private List<Message> initialMessages(String systemPrompt, String userPrompt) {
        List<Message> messages = new ArrayList<>();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.add(new SystemMessage(systemPrompt));
        }
        messages.add(new UserMessage(userPrompt));
        return messages;
    }

    @SuppressWarnings("unchecked")
    private List<Message> messages(AgentState state) {
        return state.<List<Message>>value(STATE_MESSAGES)
                .orElseGet(List::of);
    }

    private Optional<AssistantMessage> lastAssistantMessage(AgentState state) {
        List<Message> messages = messages(state);
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof AssistantMessage assistantMessage) {
                return Optional.of(assistantMessage);
            }
        }
        return Optional.empty();
    }

    private List<ToolTraceMessage> extractToolTraceMessages(AgentState state) {
        List<ToolTraceMessage> traces = new ArrayList<>();
        for (Message message : messages(state)) {
            if (message instanceof AssistantMessage assistantMessage && assistantMessage.hasToolCalls()) {
                assistantMessage.getToolCalls().stream()
                        .map(this::toolCallTrace)
                        .forEach(traces::add);
            } else if (message instanceof ToolResponseMessage toolResponseMessage) {
                toolResponseMessage.getResponses().stream()
                        .map(this::toolResultTrace)
                        .forEach(traces::add);
            }
        }
        return traces;
    }

    private ToolTraceMessage toolCallTrace(AssistantMessage.ToolCall toolCall) {
        Map<String, Object> content = new HashMap<>();
        content.put("type", TRACE_ROLE_TOOL_CALL);
        content.put("id", toolCall.id());
        content.put("toolName", toolCall.name());
        content.put("arguments", toolCall.arguments());
        return new ToolTraceMessage(TRACE_ROLE_TOOL_CALL, toJson(content));
    }

    private ToolTraceMessage toolResultTrace(ToolResponseMessage.ToolResponse response) {
        Map<String, Object> content = new HashMap<>();
        content.put("type", TRACE_ROLE_TOOL_RESULT);
        content.put("id", response.id());
        content.put("toolName", response.name());
        content.put("result", response.responseData());
        return new ToolTraceMessage(TRACE_ROLE_TOOL_RESULT, toJson(content));
    }

    private String toJson(Map<String, Object> content) {
        try {
            return OBJECT_MAPPER.writeValueAsString(content);
        } catch (JsonProcessingException e) {
            return content.toString();
        }
    }

    private void acceptTrace(Consumer<ToolTraceMessage> traceConsumer, ToolTraceMessage traceMessage) {
        if (traceConsumer != null) {
            traceConsumer.accept(traceMessage);
        }
    }

    public record AgentRunResult(String answer, AgentState state, List<ToolTraceMessage> toolTraceMessages) {
    }

    public record ToolTraceMessage(String role, String content) {
    }
}
