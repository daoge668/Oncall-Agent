package org.example.controller;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import com.alibaba.cloud.ai.graph.NodeOutput;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import com.alibaba.cloud.ai.graph.streaming.OutputType;
import com.alibaba.cloud.ai.graph.streaming.StreamingOutput;
import lombok.Getter;
import lombok.Setter;
import org.example.common.ApiResponse;
import org.example.entity.ChatSession;
import org.example.security.CurrentUser;
import org.example.service.AiOpsService;
import org.example.service.ChatHistoryService;
import org.example.service.ChatService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@RestController
@RequestMapping("/api")
public class ChatController {
    private static final Logger logger = LoggerFactory.getLogger(ChatController.class);

    private final AiOpsService aiOpsService;
    private final ChatService chatService;
    private final ChatHistoryService chatHistoryService;
    private final ToolCallbackProvider tools;
    private final ExecutorService executor = Executors.newCachedThreadPool();

    public ChatController(AiOpsService aiOpsService,
                          ChatService chatService,
                          ChatHistoryService chatHistoryService,
                          ToolCallbackProvider tools) {
        this.aiOpsService = aiOpsService;
        this.chatService = chatService;
        this.chatHistoryService = chatHistoryService;
        this.tools = tools;
    }

    @PostMapping("/chat")
    public ResponseEntity<ApiResponse<ChatResponse>> chat(@AuthenticationPrincipal CurrentUser currentUser,
                                                          @RequestBody ChatRequest request) {
        try {
            if (request.getQuestion() == null || request.getQuestion().trim().isEmpty()) {
                return ResponseEntity.ok(ApiResponse.success(ChatResponse.error("问题内容不能为空")));
            }

            ChatSession session = chatHistoryService.getOrCreateSession(currentUser.id(), request.getId(), request.getQuestion());
            ChatHistoryService.PromptContext promptContext = chatHistoryService.loadPromptContext(session.getId());

            DashScopeApi dashScopeApi = chatService.createDashScopeApi();
            DashScopeChatModel chatModel = chatService.createStandardChatModel(dashScopeApi);
            chatService.logAvailableTools();

            String systemPrompt = chatService.buildSystemPrompt(promptContext);
            ReactAgent agent = chatService.createReactAgent(chatModel, systemPrompt);
            String fullAnswer = chatService.executeChat(agent, request.getQuestion());

            chatHistoryService.appendExchange(session, request.getQuestion(), fullAnswer);
            return ResponseEntity.ok(ApiResponse.success(ChatResponse.success(session.getId(), fullAnswer)));
        } catch (Exception e) {
            logger.error("对话失败", e);
            return ResponseEntity.ok(ApiResponse.success(ChatResponse.error(e.getMessage())));
        }
    }

    @PostMapping(value = "/chat_stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter chatStream(@AuthenticationPrincipal CurrentUser currentUser, @RequestBody ChatRequest request) {
        SseEmitter emitter = new SseEmitter(300000L);
        if (request.getQuestion() == null || request.getQuestion().trim().isEmpty()) {
            sendAndComplete(emitter, SseMessage.error("问题内容不能为空"));
            return emitter;
        }

        executor.execute(() -> {
            try {
                ChatSession session = chatHistoryService.getOrCreateSession(currentUser.id(), request.getId(), request.getQuestion());
                emitter.send(SseEmitter.event()
                        .name("message")
                        .data(SseMessage.session(session.getId()), MediaType.APPLICATION_JSON));

                ChatHistoryService.PromptContext promptContext = chatHistoryService.loadPromptContext(session.getId());
                DashScopeApi dashScopeApi = chatService.createDashScopeApi();
                DashScopeChatModel chatModel = chatService.createStandardChatModel(dashScopeApi);
                chatService.logAvailableTools();

                String systemPrompt = chatService.buildSystemPrompt(promptContext);
                ReactAgent agent = chatService.createReactAgent(chatModel, systemPrompt);
                StringBuilder fullAnswerBuilder = new StringBuilder();
                Set<String> announcedTools = new HashSet<>();
                Flux<NodeOutput> stream = agent.stream(request.getQuestion());

                stream.subscribe(
                        output -> handleStreamOutput(emitter, output, fullAnswerBuilder, announcedTools),
                        error -> {
                            logger.error("ReactAgent 流式对话失败", error);
                            try {
                                emitter.send(SseEmitter.event()
                                        .name("message")
                                        .data(SseMessage.error(error.getMessage()), MediaType.APPLICATION_JSON));
                            } catch (IOException ex) {
                                logger.error("发送错误消息失败", ex);
                            }
                            emitter.completeWithError(error);
                        },
                        () -> {
                            try {
                                String fullAnswer = fullAnswerBuilder.toString();
                                chatHistoryService.appendExchange(
                                        session,
                                        request.getQuestion(),
                                        fullAnswer,
                                        status -> sendStatus(emitter, status));
                                emitter.send(SseEmitter.event()
                                        .name("message")
                                        .data(SseMessage.done(session.getId()), MediaType.APPLICATION_JSON));
                                emitter.complete();
                            } catch (Exception e) {
                                logger.error("保存流式对话失败", e);
                                emitter.completeWithError(e);
                            }
                        });
            } catch (Exception e) {
                logger.error("ReactAgent 对话初始化失败", e);
                try {
                    emitter.send(SseEmitter.event()
                            .name("message")
                            .data(SseMessage.error(e.getMessage()), MediaType.APPLICATION_JSON));
                } catch (IOException ex) {
                    logger.error("发送错误消息失败", ex);
                }
                emitter.completeWithError(e);
            }
        });

        return emitter;
    }

    @PostMapping("/chat/clear")
    public ResponseEntity<ApiResponse<String>> clearChatHistory(@AuthenticationPrincipal CurrentUser currentUser,
                                                                @RequestBody ClearRequest request) {
        try {
            if (request.getId() == null || request.getId().isEmpty()) {
                return ResponseEntity.ok(ApiResponse.error("会话ID不能为空"));
            }
            chatHistoryService.clearSession(currentUser.id(), request.getId());
            return ResponseEntity.ok(ApiResponse.success("会话历史已清空"));
        } catch (Exception e) {
            logger.error("清空会话历史失败", e);
            return ResponseEntity.ok(ApiResponse.error(e.getMessage()));
        }
    }

    @GetMapping("/chat/session/{sessionId}")
    public ResponseEntity<ApiResponse<ChatHistoryService.SessionInfoResponse>> getSessionInfo(
            @AuthenticationPrincipal CurrentUser currentUser,
            @PathVariable String sessionId) {
        try {
            return ResponseEntity.ok(ApiResponse.success(chatHistoryService.getSessionInfo(currentUser.id(), sessionId)));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(e.getMessage()));
        }
    }

    @GetMapping("/chat/sessions")
    public ResponseEntity<ApiResponse<List<ChatHistoryService.SessionSummary>>> listSessions(
            @AuthenticationPrincipal CurrentUser currentUser) {
        return ResponseEntity.ok(ApiResponse.success(chatHistoryService.listSessions(currentUser.id())));
    }

    @GetMapping("/chat/sessions/{sessionId}/messages")
    public ResponseEntity<ApiResponse<List<ChatHistoryService.MessageResponse>>> listMessages(
            @AuthenticationPrincipal CurrentUser currentUser,
            @PathVariable String sessionId) {
        try {
            return ResponseEntity.ok(ApiResponse.success(chatHistoryService.listMessages(currentUser.id(), sessionId)));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(e.getMessage()));
        }
    }

    @DeleteMapping("/chat/sessions/{sessionId}")
    public ResponseEntity<ApiResponse<String>> deleteSession(@AuthenticationPrincipal CurrentUser currentUser,
                                                             @PathVariable String sessionId) {
        try {
            chatHistoryService.deleteSession(currentUser.id(), sessionId);
            return ResponseEntity.ok(ApiResponse.success("会话已删除"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(e.getMessage()));
        }
    }

    @PostMapping(value = "/ai_ops", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter aiOps() {
        SseEmitter emitter = new SseEmitter(600000L);
        executor.execute(() -> {
            try {
                DashScopeApi dashScopeApi = chatService.createDashScopeApi();
                DashScopeChatModel chatModel = DashScopeChatModel.builder()
                        .dashScopeApi(dashScopeApi)
                        .defaultOptions(DashScopeChatOptions.builder()
                                .withModel(DashScopeChatModel.DEFAULT_MODEL_NAME)
                                .withTemperature(0.3)
                                .withMaxToken(8000)
                                .withTopP(0.9)
                                .build())
                        .build();

                ToolCallback[] toolCallbacks = tools.getToolCallbacks();
                emitter.send(SseEmitter.event().name("message").data(SseMessage.content("正在读取告警并拆解任务...\n")));
                Optional<OverAllState> stateOptional = aiOpsService.executeAiOpsAnalysis(chatModel, toolCallbacks);
                if (stateOptional.isEmpty()) {
                    emitter.send(SseEmitter.event().name("message")
                            .data(SseMessage.error("多 Agent 编排未获取到有效结果"), MediaType.APPLICATION_JSON));
                    emitter.complete();
                    return;
                }

                Optional<String> reportOptional = aiOpsService.extractFinalReport(stateOptional.get());
                if (reportOptional.isPresent()) {
                    String report = reportOptional.get();
                    emitter.send(SseEmitter.event().name("message")
                            .data(SseMessage.content("\n\n" + "=".repeat(60) + "\n"), MediaType.APPLICATION_JSON));
                    emitter.send(SseEmitter.event().name("message")
                            .data(SseMessage.content("**告警分析报告**\n\n"), MediaType.APPLICATION_JSON));
                    int chunkSize = 50;
                    for (int i = 0; i < report.length(); i += chunkSize) {
                        emitter.send(SseEmitter.event().name("message")
                                .data(SseMessage.content(report.substring(i, Math.min(i + chunkSize, report.length()))),
                                        MediaType.APPLICATION_JSON));
                    }
                    emitter.send(SseEmitter.event().name("message")
                            .data(SseMessage.content("\n" + "=".repeat(60) + "\n\n"), MediaType.APPLICATION_JSON));
                } else {
                    emitter.send(SseEmitter.event().name("message")
                            .data(SseMessage.content("多 Agent 流程已完成，但未能生成最终报告。"), MediaType.APPLICATION_JSON));
                }

                emitter.send(SseEmitter.event().name("message").data(SseMessage.done(), MediaType.APPLICATION_JSON));
                emitter.complete();
            } catch (Exception e) {
                logger.error("AI Ops 多 Agent 协作失败", e);
                try {
                    emitter.send(SseEmitter.event().name("message")
                            .data(SseMessage.error("AI Ops 流程失败: " + e.getMessage()), MediaType.APPLICATION_JSON));
                } catch (IOException ex) {
                    logger.error("发送错误消息失败", ex);
                }
                emitter.completeWithError(e);
            }
        });
        return emitter;
    }

    private void handleStreamOutput(SseEmitter emitter,
                                    NodeOutput output,
                                    StringBuilder fullAnswerBuilder,
                                    Set<String> announcedTools) {
        try {
            if (output instanceof StreamingOutput streamingOutput) {
                OutputType type = streamingOutput.getOutputType();
                if (type == OutputType.AGENT_MODEL_STREAMING) {
                    String chunk = streamingOutput.message().getText();
                    if (chunk != null && !chunk.isEmpty()) {
                        fullAnswerBuilder.append(chunk);
                        emitter.send(SseEmitter.event()
                                .name("message")
                                .data(SseMessage.content(chunk), MediaType.APPLICATION_JSON));
                    }
                } else if (type == OutputType.AGENT_TOOL_STREAMING) {
                    String toolName = readableNodeName(output);
                    if (announcedTools.add(toolName)) {
                        sendStatus(emitter, "正在调用工具: " + toolName);
                    }
                } else if (type == OutputType.AGENT_TOOL_FINISHED) {
                    String toolName = readableNodeName(output);
                    logger.info("工具调用完成: {}", output.node());
                    sendStatus(emitter, "工具调用完成: " + toolName);
                }
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private String readableNodeName(NodeOutput output) {
        String node = String.valueOf(output.node());
        if (node == null || node.isBlank() || "null".equals(node)) {
            return "外部工具";
        }
        return node.length() > 80 ? node.substring(0, 80) + "..." : node;
    }

    private void sendStatus(SseEmitter emitter, String status) {
        try {
            emitter.send(SseEmitter.event()
                    .name("message")
                    .data(SseMessage.status(status), MediaType.APPLICATION_JSON));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void sendAndComplete(SseEmitter emitter, SseMessage message) {
        try {
            emitter.send(SseEmitter.event().name("message").data(message, MediaType.APPLICATION_JSON));
            emitter.complete();
        } catch (IOException e) {
            emitter.completeWithError(e);
        }
    }

    @Setter
    @Getter
    public static class ChatRequest {
        @com.fasterxml.jackson.annotation.JsonProperty(value = "Id")
        @com.fasterxml.jackson.annotation.JsonAlias({"id", "ID"})
        private String Id;

        @com.fasterxml.jackson.annotation.JsonProperty(value = "Question")
        @com.fasterxml.jackson.annotation.JsonAlias({"question", "QUESTION"})
        private String Question;
    }

    @Setter
    @Getter
    public static class ClearRequest {
        @com.fasterxml.jackson.annotation.JsonProperty(value = "Id")
        @com.fasterxml.jackson.annotation.JsonAlias({"id", "ID"})
        private String Id;
    }

    @Setter
    @Getter
    public static class ChatResponse {
        private boolean success;
        private String sessionId;
        private String answer;
        private String errorMessage;

        public static ChatResponse success(String sessionId, String answer) {
            ChatResponse response = new ChatResponse();
            response.setSuccess(true);
            response.setSessionId(sessionId);
            response.setAnswer(answer);
            return response;
        }

        public static ChatResponse error(String errorMessage) {
            ChatResponse response = new ChatResponse();
            response.setSuccess(false);
            response.setErrorMessage(errorMessage);
            return response;
        }
    }

    @Setter
    @Getter
    public static class SseMessage {
        private String type;
        private String data;

        public static SseMessage content(String data) {
            SseMessage message = new SseMessage();
            message.setType("content");
            message.setData(data);
            return message;
        }

        public static SseMessage session(String sessionId) {
            SseMessage message = new SseMessage();
            message.setType("session");
            message.setData(sessionId);
            return message;
        }

        public static SseMessage error(String errorMessage) {
            SseMessage message = new SseMessage();
            message.setType("error");
            message.setData(errorMessage);
            return message;
        }

        public static SseMessage status(String status) {
            SseMessage message = new SseMessage();
            message.setType("status");
            message.setData(status);
            return message;
        }

        public static SseMessage done() {
            return done(null);
        }

        public static SseMessage done(String sessionId) {
            SseMessage message = new SseMessage();
            message.setType("done");
            message.setData(sessionId);
            return message;
        }
    }
}
