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
import java.util.Comparator;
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

    @Value("${chat.context.recent-pairs}")
    private int recentPairs;

    @Value("${chat.context.compress-after-pairs}")
    private int compressAfterPairs;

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
                .orElseThrow(() -> new IllegalArgumentException("会话不存在"));
        long summaryUpto = summaryEnabled && session.getSummaryUptoSequenceNo() != null
                ? session.getSummaryUptoSequenceNo()
                : 0L;
        int recentMessageLimit = summaryEnabled ? Math.max(recentPairs * 2, recentPairs * 8) : recentPairs * 2;
        List<ChatMessage> recent = summaryEnabled
                ? messageRepository.findRecentUncompressedMessages(sessionId, summaryUpto, recentMessageLimit)
                : messageRepository.findBySessionIdOrderBySequenceNoDesc(sessionId, recentMessageLimit);
        List<Map<String, String>> recentMessages = recent.stream()
                .sorted(Comparator.comparing(ChatMessage::getSequenceNo))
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
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
        ChatSession session = new ChatSession();
        session.setId(sessionId);
        session.setUser(user);
        session.setTitle(buildTitle(firstQuestion));
        session.setSummaryUptoSequenceNo(0L);
        return sessionRepository.save(session);
    }

    private void compressSessionContextIfNeeded(String sessionId, Consumer<String> statusConsumer) {
        if (!summaryEnabled) {
            return;
        }

        try {
            ChatSession session = sessionRepository.findById(sessionId)
                    .orElseThrow(() -> new IllegalArgumentException("会话不存在"));
            long maxSequenceNo = messageRepository.findMaxSequenceNo(sessionId);
            long summaryUpto = session.getSummaryUptoSequenceNo() == null ? 0 : session.getSummaryUptoSequenceNo();
            List<ChatMessage> uncompressedMessages = messageRepository.findCompressibleMessages(
                    sessionId,
                    summaryUpto,
                    maxSequenceNo);
            long uncompressedPairCount = uncompressedMessages.stream()
                    .filter(message -> "user".equals(message.getRole()))
                    .count();

            if (uncompressedPairCount <= recentPairs || compressAfterPairs <= 0) {
                return;
            }

            List<ChatMessage> candidates = completeTurnsToCompress(uncompressedMessages, compressAfterPairs);
            if (candidates.isEmpty()) {
                return;
            }

            List<Map<String, String>> messagesToSummarize = candidates.stream()
                    .map(message -> Map.of("role", message.getRole(), "content", message.getContent()))
                    .toList();
            notifyStatus(statusConsumer, String.format(
                    "达到上下文窗口，正在压缩较早 %d 轮对话...",
                    compressAfterPairs));
            String newSummary = chatService.summarizeContext(session.getSummary(), messagesToSummarize, summaryMaxToken);
            if (newSummary == null || newSummary.isBlank()) {
                notifyStatus(statusConsumer, "背景信息压缩未生成有效摘要，本轮回复已保存。");
                return;
            }

            long lastCompressedSequence = candidates.get(candidates.size() - 1).getSequenceNo();
            session.setSummary(newSummary.trim());
            session.setSummaryUptoSequenceNo(lastCompressedSequence);
            sessionRepository.save(session);
            notifyStatus(statusConsumer, String.format(
                    "背景信息压缩完成，摘要已覆盖到第 %d 条消息。",
                    lastCompressedSequence));
        } catch (Exception e) {
            notifyStatus(statusConsumer, "背景信息压缩失败，本轮回复已保存，下一轮会继续尝试。");
            org.slf4j.LoggerFactory.getLogger(ChatHistoryService.class)
                    .warn("Failed to compress chat context for session {}", sessionId, e);
        }
    }

    private void notifyStatus(Consumer<String> statusConsumer, String message) {
        if (statusConsumer != null) {
            statusConsumer.accept(message);
        }
    }

    private List<ChatMessage> completeTurnsToCompress(List<ChatMessage> messages, int turnsToCompress) {
        List<ChatMessage> candidates = new ArrayList<>();
        int seenUserMessages = 0;
        boolean currentTurnHasUser = false;
        for (ChatMessage message : messages) {
            candidates.add(message);
            if ("user".equals(message.getRole())) {
                seenUserMessages++;
                currentTurnHasUser = true;
            }
            if (currentTurnHasUser
                    && "assistant".equals(message.getRole())
                    && seenUserMessages >= turnsToCompress) {
                return candidates;
            }
        }
        return List.of();
    }

    private ChatSession requireSession(Long userId, String sessionId) {
        return sessionRepository.findByIdAndUserId(sessionId, userId)
                .orElseThrow(() -> new IllegalArgumentException("会话不存在"));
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
            return "新对话";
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
