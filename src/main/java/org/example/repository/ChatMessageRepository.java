package org.example.repository;

import org.example.entity.ChatMessage;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ChatMessageRepository {
    @Select("""
            select id, session_id, role, content, sequence_no, created_at
            from chat_messages
            where session_id = #{sessionId}
            order by sequence_no asc
            """)
    @Results(id = "chatMessageResultMap", value = {
            @Result(property = "id", column = "id"),
            @Result(property = "session.id", column = "session_id"),
            @Result(property = "role", column = "role"),
            @Result(property = "content", column = "content"),
            @Result(property = "sequenceNo", column = "sequence_no"),
            @Result(property = "createdAt", column = "created_at")
    })
    List<ChatMessage> findBySessionIdOrderBySequenceNoAsc(String sessionId);

    @Select("select count(1) from chat_messages where session_id = #{sessionId}")
    long countBySessionId(String sessionId);

    @Delete("delete from chat_messages where session_id = #{sessionId}")
    void deleteBySessionId(String sessionId);

    @Select("select coalesce(max(sequence_no), 0) from chat_messages where session_id = #{sessionId}")
    long findMaxSequenceNo(String sessionId);

    @Select("""
            select id, session_id, role, content, sequence_no, created_at
            from chat_messages
            where session_id = #{sessionId}
            order by sequence_no desc
            limit #{limit}
            """)
    @Results(id = "chatMessageDescResultMap", value = {
            @Result(property = "id", column = "id"),
            @Result(property = "session.id", column = "session_id"),
            @Result(property = "role", column = "role"),
            @Result(property = "content", column = "content"),
            @Result(property = "sequenceNo", column = "sequence_no"),
            @Result(property = "createdAt", column = "created_at")
    })
    List<ChatMessage> findBySessionIdOrderBySequenceNoDesc(@Param("sessionId") String sessionId, @Param("limit") int limit);

    @Select("""
            select id, session_id, role, content, sequence_no, created_at
            from chat_messages
            where session_id = #{sessionId}
              and sequence_no > #{summaryUptoSequenceNo}
            order by sequence_no desc
            limit #{limit}
            """)
    @Results(id = "recentUncompressedMessageResultMap", value = {
            @Result(property = "id", column = "id"),
            @Result(property = "session.id", column = "session_id"),
            @Result(property = "role", column = "role"),
            @Result(property = "content", column = "content"),
            @Result(property = "sequenceNo", column = "sequence_no"),
            @Result(property = "createdAt", column = "created_at")
    })
    List<ChatMessage> findRecentUncompressedMessages(
            @Param("sessionId") String sessionId,
            @Param("summaryUptoSequenceNo") long summaryUptoSequenceNo,
            @Param("limit") int limit);

    @Select("""
            select id, session_id, role, content, sequence_no, created_at
            from chat_messages
            where session_id = #{sessionId}
              and sequence_no > #{fromSequenceNo}
              and sequence_no <= #{toSequenceNo}
            order by sequence_no asc
            """)
    @Results(id = "compressibleMessageResultMap", value = {
            @Result(property = "id", column = "id"),
            @Result(property = "session.id", column = "session_id"),
            @Result(property = "role", column = "role"),
            @Result(property = "content", column = "content"),
            @Result(property = "sequenceNo", column = "sequence_no"),
            @Result(property = "createdAt", column = "created_at")
    })
    List<ChatMessage> findCompressibleMessages(
            @Param("sessionId") String sessionId,
            @Param("fromSequenceNo") long fromSequenceNo,
            @Param("toSequenceNo") long toSequenceNo);

    @Insert("""
            insert into chat_messages (session_id, role, content, sequence_no, created_at)
            values (#{session.id}, #{role}, #{content}, #{sequenceNo}, #{createdAt})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ChatMessage message);

    default ChatMessage save(ChatMessage message) {
        message.prePersist();
        insert(message);
        return message;
    }
}
