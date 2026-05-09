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

    List<ChatMessage> findBySessionIdOrderBySequenceNoDesc(@Param("sessionId") String sessionId, @Param("limit") int limit);

    List<ChatMessage> findRecentUncompressedMessages(
            @Param("sessionId") String sessionId,
            @Param("summaryUptoSequenceNo") long summaryUptoSequenceNo,
            @Param("limit") int limit);

    List<ChatMessage> findCompressibleMessages(
            @Param("sessionId") String sessionId,
            @Param("fromSequenceNo") long fromSequenceNo,
            @Param("toSequenceNo") long toSequenceNo);

    int insert(ChatMessage message);

    default ChatMessage save(ChatMessage message) {
        message.prePersist();
        insert(message);
        return message;
    }
}
