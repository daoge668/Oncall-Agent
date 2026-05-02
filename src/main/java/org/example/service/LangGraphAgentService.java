package org.example.service;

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
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Service
public class LangGraphAgentService {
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
        return new AgentRunResult(answer, finalState.orElse(new AgentState(Map.of())));
    }

    public String stream(ChatModel chatModel,
                         String systemPrompt,
                         String userPrompt,
                         List<ToolCallback> tools,
                         Consumer<String> contentConsumer,
                         Consumer<String> statusConsumer) throws Exception {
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
            String toolNames = toolCalls.stream()
                    .map(AssistantMessage.ToolCall::name)
                    .distinct()
                    .collect(Collectors.joining(", "));
            if (!toolNames.isBlank()) {
                statusConsumer.accept("正在调用工具: " + toolNames);
            }

            SpringAIToolService.ExecuteFunctionsResult result = toolService
                    .executeFunctions(toolCalls, Map.of())
                    .join();
            messages.add(ToolResponseMessage.builder()
                    .responses(result.toolResponses())
                    .build());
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
        compiled.setMaxIterations(20);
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
        SpringAIToolService.ExecuteFunctionsResult result = toolService
                .executeFunctions(toolCalls, state.data())
                .join();
        ToolResponseMessage toolResponseMessage = ToolResponseMessage.builder()
                .responses(result.toolResponses())
                .build();
        String toolName = toolCalls.isEmpty() ? "" : toolCalls.get(toolCalls.size() - 1).name();
        return Map.of(
                STATE_MESSAGES, List.of(toolResponseMessage),
                STATE_LAST_TOOL_NAME, toolName);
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

    public record AgentRunResult(String answer, AgentState state) {
    }
}
