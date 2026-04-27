package org.example.repository;

import org.example.entity.ChatMessage;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ChatMessageRepository extends JpaRepository<ChatMessage, Long> {
    List<ChatMessage> findBySessionIdOrderBySequenceNoAsc(String sessionId);

    long countBySessionId(String sessionId);

    void deleteBySessionId(String sessionId);

    @Query("select coalesce(max(m.sequenceNo), 0) from ChatMessage m where m.session.id = :sessionId")
    long findMaxSequenceNo(String sessionId);

    List<ChatMessage> findBySessionIdOrderBySequenceNoDesc(String sessionId, Pageable pageable);

    @Query("""
            select m from ChatMessage m
            where m.session.id = :sessionId
              and m.sequenceNo > :summaryUptoSequenceNo
            order by m.sequenceNo desc
            """)
    List<ChatMessage> findRecentUncompressedMessages(
            @Param("sessionId") String sessionId,
            @Param("summaryUptoSequenceNo") long summaryUptoSequenceNo,
            Pageable pageable);

    @Query("""
            select m from ChatMessage m
            where m.session.id = :sessionId
              and m.sequenceNo > :fromSequenceNo
              and m.sequenceNo <= :toSequenceNo
            order by m.sequenceNo asc
            """)
    List<ChatMessage> findCompressibleMessages(
            @Param("sessionId") String sessionId,
            @Param("fromSequenceNo") long fromSequenceNo,
            @Param("toSequenceNo") long toSequenceNo);
}
