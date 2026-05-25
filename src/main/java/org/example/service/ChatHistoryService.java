package org.example.service;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.example.entity.ChatMessage;
import org.example.entity.ChatSession;
import org.example.entity.User;
import org.example.repository.ChatMessageRepository;
import org.example.repository.ChatSessionRepository;
import org.example.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

@Service
public class ChatHistoryService {
    private final UserRepository userRepository;
    private final ChatSessionRepository sessionRepository;
    private final ChatMessageRepository messageRepository;
    private final ChatService chatService;

    @Value("${chat.context.compress-threshold-messages}")
    private int compressThresholdMessages;

    @Value("${chat.context.summary-max-token}")
    private int summaryMaxToken;

    @Value("${chat.context.summary-enabled}")
    private boolean summaryEnabled;

    public ChatHistoryService(UserRepository userRepository,
                              ChatSessionRepository sessionRepository,
                              ChatMessageRepository messageRepository,
                              ChatService chatService) {
        this.userRepository = userRepository;
        this.sessionRepository = sessionRepository;
        this.messageRepository = messageRepository;
        this.chatService = chatService;
    }

    @Transactional
    public ChatSession getOrCreateSession(Long userId, String sessionId, String firstQuestion) {
        if (sessionId != null && !sessionId.isBlank()) {
            return sessionRepository.findByIdAndUserId(sessionId, userId)
                    .orElseGet(() -> createSession(userId, sessionId, firstQuestion));
        }
        return createSession(userId, "session_" + UUID.randomUUID(), firstQuestion);
    }

    @Transactional(readOnly = true)
    public PromptContext loadPromptContext(String sessionId) {
        ChatSession session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("Session not found"));
        long summaryUpto = summaryEnabled && session.getSummaryUptoSequenceNo() != null
                ? session.getSummaryUptoSequenceNo()
                : 0L;
        List<ChatMessage> recent = summaryEnabled
                ? messageRepository.findUncompressedMessages(sessionId, summaryUpto)
                : messageRepository.findBySessionIdAndSequenceNoGreaterThanOrderBySequenceNoAsc(sessionId, 0L);
        List<Map<String, String>> recentMessages = recent.stream()
                .map(message -> Map.of("role", message.getRole(), "content", message.getContent()))
                .toList();
        return new PromptContext(summaryEnabled ? session.getSummary() : null, recentMessages);
    }

    @Transactional
    public void appendExchange(ChatSession session, String question, String answer) {
        appendExchange(session, question, answer, List.of(), null);
    }

    @Transactional
    public void appendExchange(ChatSession session, String question, String answer, Consumer<String> statusConsumer) {
        appendExchange(session, question, answer, List.of(), statusConsumer);
    }

    @Transactional
    public void appendExchange(ChatSession session,
                               String question,
                               String answer,
                               List<LangGraphAgentService.ToolTraceMessage> toolTraceMessages,
                               Consumer<String> statusConsumer) {
        long next = messageRepository.findMaxSequenceNo(session.getId()) + 1;
        messageRepository.save(newMessage(session, "user", question, next++));
        for (LangGraphAgentService.ToolTraceMessage traceMessage : toolTraceMessages) {
            if (traceMessage == null || traceMessage.role() == null || traceMessage.content() == null) {
                continue;
            }
            messageRepository.save(newMessage(session, traceMessage.role(), traceMessage.content(), next++));
        }
        messageRepository.save(newMessage(session, "assistant", answer == null ? "" : answer, next));
        session.setTitle(buildTitle(question));
        sessionRepository.save(session);
        compressSessionContextIfNeeded(session.getId(), statusConsumer);
    }

    @Transactional
    public void clearSession(Long userId, String sessionId) {
        ChatSession session = requireSession(userId, sessionId);
        messageRepository.deleteBySessionId(session.getId());
        session.setSummary(null);
        session.setSummaryUptoSequenceNo(0L);
        sessionRepository.save(session);
    }

    @Transactional(readOnly = true)
    public SessionInfoResponse getSessionInfo(Long userId, String sessionId) {
        ChatSession session = requireSession(userId, sessionId);
        return new SessionInfoResponse(
                session.getId(),
                (int) (messageRepository.countBySessionId(sessionId) / 2),
                session.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                session.getTitle());
    }

    @Transactional(readOnly = true)
    public List<SessionSummary> listSessions(Long userId) {
        return sessionRepository.findByUserIdOrderByUpdatedAtDesc(userId).stream()
                .map(session -> new SessionSummary(
                        session.getId(),
                        session.getTitle(),
                        session.getCreatedAt().toString(),
                        session.getUpdatedAt().toString(),
                        messageRepository.countBySessionId(session.getId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<MessageResponse> listMessages(Long userId, String sessionId) {
        requireSession(userId, sessionId);
        return messageRepository.findBySessionIdOrderBySequenceNoAsc(sessionId).stream()
                .map(message -> new MessageResponse(
                        message.getId(),
                        message.getRole(),
                        message.getContent(),
                        message.getCreatedAt().toString(),
                        message.getSequenceNo()))
                .toList();
    }

    @Transactional
    public void deleteSession(Long userId, String sessionId) {
        ChatSession session = requireSession(userId, sessionId);
        messageRepository.deleteBySessionId(session.getId());
        sessionRepository.delete(session);
    }

    private ChatSession createSession(Long userId, String sessionId, String firstQuestion) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        ChatSession session = new ChatSession();
        session.setId(sessionId);
        session.setUser(user);
        session.setTitle(buildTitle(firstQuestion));
        session.setSummaryUptoSequenceNo(0L);
        return sessionRepository.save(session);
    }

    private void compressSessionContextIfNeeded(String sessionId, Consumer<String> statusConsumer) {
        if (!summaryEnabled || compressThresholdMessages <= 0) {
            return;
        }

        try {
            ChatSession session = sessionRepository.findById(sessionId)
                    .orElseThrow(() -> new IllegalArgumentException("Session not found"));
            long summaryUpto = session.getSummaryUptoSequenceNo() == null ? 0 : session.getSummaryUptoSequenceNo();
            List<ChatMessage> uncompressedMessages = messageRepository.findUncompressedMessages(sessionId, summaryUpto);

            while (uncompressedMessages.size() >= compressThresholdMessages) {
                List<ChatMessage> candidates = completeTurnsToCompressByMessageThreshold(
                        uncompressedMessages,
                        compressThresholdMessages);
                if (candidates.isEmpty()) {
                    return;
                }

                List<Map<String, String>> messagesToSummarize = candidates.stream()
                        .map(message -> Map.of("role", message.getRole(), "content", message.getContent()))
                        .toList();
                notifyStatus(statusConsumer, String.format(
                        "Context window reached; compressing %d completed messages.",
                        candidates.size()));
                String newSummary = chatService.summarizeContext(session.getSummary(), messagesToSummarize, summaryMaxToken);
                if (newSummary == null || newSummary.isBlank()) {
                    notifyStatus(statusConsumer, "Context compression produced no valid summary; this reply was saved.");
                    return;
                }

                long lastCompressedSequence = candidates.get(candidates.size() - 1).getSequenceNo();
                session.setSummary(newSummary.trim());
                session.setSummaryUptoSequenceNo(lastCompressedSequence);
                sessionRepository.save(session);
                notifyStatus(statusConsumer, String.format(
                        "Context compression completed through message %d.",
                        lastCompressedSequence));

                uncompressedMessages = messageRepository.findUncompressedMessages(sessionId, lastCompressedSequence);
            }
        } catch (Exception e) {
            notifyStatus(statusConsumer, "Context compression failed; this reply was saved and compression will retry later.");
            org.slf4j.LoggerFactory.getLogger(ChatHistoryService.class)
                    .warn("Failed to compress chat context for session {}", sessionId, e);
        }
    }

    private void notifyStatus(Consumer<String> statusConsumer, String message) {
        if (statusConsumer != null) {
            statusConsumer.accept(message);
        }
    }

    private List<ChatMessage> completeTurnsToCompressByMessageThreshold(List<ChatMessage> messages, int threshold) {
        int lastUserIndex = lastUserIndex(messages);
        if (lastUserIndex <= 0) {
            return List.of();
        }
        List<ChatMessage> completedMessages = messages.subList(0, lastUserIndex);
        if (completedMessages.size() < threshold) {
            return List.of();
        }
        int endExclusive = completedTurnEndAtOrAfter(completedMessages, threshold);
        return new ArrayList<>(completedMessages.subList(0, endExclusive));
    }

    private int lastUserIndex(List<ChatMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if ("user".equals(messages.get(i).getRole())) {
                return i;
            }
        }
        return -1;
    }

    private int completedTurnEndAtOrAfter(List<ChatMessage> completedMessages, int threshold) {
        int start = Math.max(1, threshold);
        for (int i = start; i < completedMessages.size(); i++) {
            if ("user".equals(completedMessages.get(i).getRole())) {
                return i;
            }
        }
        return completedMessages.size();
    }

    private ChatSession requireSession(Long userId, String sessionId) {
        return sessionRepository.findByIdAndUserId(sessionId, userId)
                .orElseThrow(() -> new IllegalArgumentException("Session not found"));
    }

    private ChatMessage newMessage(ChatSession session, String role, String content, long sequenceNo) {
        ChatMessage message = new ChatMessage();
        message.setSession(session);
        message.setRole(role);
        message.setContent(content);
        message.setSequenceNo(sequenceNo);
        return message;
    }

    private String buildTitle(String question) {
        if (question == null || question.isBlank()) {
            return "New chat";
        }
        String clean = question.trim().replaceAll("\\s+", " ");
        return clean.length() > 30 ? clean.substring(0, 30) + "..." : clean;
    }

    @Getter
    @AllArgsConstructor
    public static class SessionInfoResponse {
        private final String sessionId;
        private final int messagePairCount;
        private final long createTime;
        private final String title;

        public String sessionId() {
            return sessionId;
        }

        public int messagePairCount() {
            return messagePairCount;
        }

        public long createTime() {
            return createTime;
        }

        public String title() {
            return title;
        }
    }

    @Getter
    @AllArgsConstructor
    public static class SessionSummary {
        private final String id;
        private final String title;
        private final String createdAt;
        private final String updatedAt;
        private final long messageCount;

        public String id() {
            return id;
        }

        public String title() {
            return title;
        }

        public String createdAt() {
            return createdAt;
        }

        public String updatedAt() {
            return updatedAt;
        }

        public long messageCount() {
            return messageCount;
        }
    }

    @Getter
    @AllArgsConstructor
    public static class MessageResponse {
        private final Long id;
        private final String role;
        private final String content;
        private final String createdAt;
        private final Long sequenceNo;

        public Long id() {
            return id;
        }

        public String role() {
            return role;
        }

        public String content() {
            return content;
        }

        public String createdAt() {
            return createdAt;
        }

        public Long sequenceNo() {
            return sequenceNo;
        }
    }

    @Getter
    @AllArgsConstructor
    public static class PromptContext {
        private final String summary;
        private final List<Map<String, String>> recentMessages;

        public String summary() {
            return summary;
        }

        public List<Map<String, String>> recentMessages() {
            return recentMessages;
        }
    }
}
