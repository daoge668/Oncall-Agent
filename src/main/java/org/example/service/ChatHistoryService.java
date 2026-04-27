package org.example.service;

import org.example.entity.ChatMessage;
import org.example.entity.ChatSession;
import org.example.entity.User;
import org.example.repository.ChatMessageRepository;
import org.example.repository.ChatSessionRepository;
import org.example.repository.UserRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class ChatHistoryService {
    private static final int MAX_WINDOW_SIZE = 6;

    private final UserRepository userRepository;
    private final ChatSessionRepository sessionRepository;
    private final ChatMessageRepository messageRepository;

    public ChatHistoryService(UserRepository userRepository,
                              ChatSessionRepository sessionRepository,
                              ChatMessageRepository messageRepository) {
        this.userRepository = userRepository;
        this.sessionRepository = sessionRepository;
        this.messageRepository = messageRepository;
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
    public List<Map<String, String>> loadPromptHistory(String sessionId) {
        List<ChatMessage> recent = messageRepository.findBySessionIdOrderBySequenceNoDesc(
                sessionId,
                PageRequest.of(0, MAX_WINDOW_SIZE * 2));
        return recent.stream()
                .sorted(Comparator.comparing(ChatMessage::getSequenceNo))
                .map(message -> Map.of("role", message.getRole(), "content", message.getContent()))
                .toList();
    }

    @Transactional
    public void appendExchange(ChatSession session, String question, String answer) {
        long next = messageRepository.findMaxSequenceNo(session.getId()) + 1;
        messageRepository.save(newMessage(session, "user", question, next));
        messageRepository.save(newMessage(session, "assistant", answer == null ? "" : answer, next + 1));
        session.setTitle(buildTitle(question));
        sessionRepository.save(session);
    }

    @Transactional
    public void clearSession(Long userId, String sessionId) {
        ChatSession session = requireSession(userId, sessionId);
        messageRepository.deleteBySessionId(session.getId());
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
        return sessionRepository.save(session);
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

    public record SessionInfoResponse(String sessionId, int messagePairCount, long createTime, String title) {
    }

    public record SessionSummary(String id, String title, String createdAt, String updatedAt, long messageCount) {
    }

    public record MessageResponse(Long id, String role, String content, String createdAt, Long sequenceNo) {
    }
}
