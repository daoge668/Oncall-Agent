package org.example.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.example.entity.ChatMessage;

import java.util.List;

@Mapper
public interface ChatMessageRepository {
    List<ChatMessage> findBySessionIdOrderBySequenceNoAsc(String sessionId);

    long countBySessionId(String sessionId);

    void deleteBySessionId(String sessionId);

    long findMaxSequenceNo(String sessionId);

    List<ChatMessage> findBySessionIdAndSequenceNoGreaterThanOrderBySequenceNoAsc(
            @Param("sessionId") String sessionId,
            @Param("sequenceNo") long sequenceNo);

    List<ChatMessage> findUncompressedMessages(
            @Param("sessionId") String sessionId,
            @Param("summaryUptoSequenceNo") long summaryUptoSequenceNo);

    int insert(ChatMessage message);

    default ChatMessage save(ChatMessage message) {
        message.prePersist();
        insert(message);
        return message;
    }
}
