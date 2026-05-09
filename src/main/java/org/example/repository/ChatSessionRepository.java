package org.example.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.example.entity.ChatSession;

import java.util.List;
import java.util.Optional;

@Mapper
public interface ChatSessionRepository {
    Optional<ChatSession> findById(String id);

    List<ChatSession> findByUserIdOrderByUpdatedAtDesc(Long userId);

    Optional<ChatSession> findByIdAndUserId(@Param("id") String id, @Param("userId") Long userId);

    int insert(ChatSession session);

    int update(ChatSession session);

    int deleteById(String id);

    default ChatSession save(ChatSession session) {
        if (findById(session.getId()).isPresent()) {
            session.preUpdate();
            update(session);
        } else {
            session.prePersist();
            insert(session);
        }
        return session;
    }

    default void delete(ChatSession session) {
        deleteById(session.getId());
    }
}
