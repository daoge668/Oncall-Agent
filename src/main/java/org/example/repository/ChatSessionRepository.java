package org.example.repository;

import org.example.entity.ChatSession;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Optional;

@Mapper
public interface ChatSessionRepository {
    @Select("""
            select id, user_id, title, summary, summary_upto_sequence_no, created_at, updated_at
            from chat_sessions
            where id = #{id}
            """)
    @Results(id = "chatSessionResultMap", value = {
            @Result(property = "id", column = "id"),
            @Result(property = "user.id", column = "user_id"),
            @Result(property = "title", column = "title"),
            @Result(property = "summary", column = "summary"),
            @Result(property = "summaryUptoSequenceNo", column = "summary_upto_sequence_no"),
            @Result(property = "createdAt", column = "created_at"),
            @Result(property = "updatedAt", column = "updated_at")
    })
    Optional<ChatSession> findById(String id);

    @Select("""
            select id, user_id, title, summary, summary_upto_sequence_no, created_at, updated_at
            from chat_sessions
            where user_id = #{userId}
            order by updated_at desc
            """)
    @Results(id = "chatSessionListResultMap", value = {
            @Result(property = "id", column = "id"),
            @Result(property = "user.id", column = "user_id"),
            @Result(property = "title", column = "title"),
            @Result(property = "summary", column = "summary"),
            @Result(property = "summaryUptoSequenceNo", column = "summary_upto_sequence_no"),
            @Result(property = "createdAt", column = "created_at"),
            @Result(property = "updatedAt", column = "updated_at")
    })
    List<ChatSession> findByUserIdOrderByUpdatedAtDesc(Long userId);

    @Select("""
            select id, user_id, title, summary, summary_upto_sequence_no, created_at, updated_at
            from chat_sessions
            where id = #{id} and user_id = #{userId}
            """)
    @Results(id = "chatSessionByUserResultMap", value = {
            @Result(property = "id", column = "id"),
            @Result(property = "user.id", column = "user_id"),
            @Result(property = "title", column = "title"),
            @Result(property = "summary", column = "summary"),
            @Result(property = "summaryUptoSequenceNo", column = "summary_upto_sequence_no"),
            @Result(property = "createdAt", column = "created_at"),
            @Result(property = "updatedAt", column = "updated_at")
    })
    Optional<ChatSession> findByIdAndUserId(@Param("id") String id, @Param("userId") Long userId);

    @Insert("""
            insert into chat_sessions
                (id, user_id, title, summary, summary_upto_sequence_no, created_at, updated_at)
            values
                (#{id}, #{user.id}, #{title}, #{summary}, #{summaryUptoSequenceNo}, #{createdAt}, #{updatedAt})
            """)
    int insert(ChatSession session);

    @Update("""
            update chat_sessions
            set user_id = #{user.id},
                title = #{title},
                summary = #{summary},
                summary_upto_sequence_no = #{summaryUptoSequenceNo},
                updated_at = #{updatedAt}
            where id = #{id}
            """)
    int update(ChatSession session);

    @Delete("delete from chat_sessions where id = #{id}")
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
