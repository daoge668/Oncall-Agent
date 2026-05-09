package org.example.repository;

import org.example.entity.User;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Optional;

@Mapper
public interface UserRepository {
    @Select("""
            select id, username, password_hash, nickname, enabled, created_at, updated_at
            from users
            where id = #{id}
            """)
    Optional<User> findById(Long id);

    @Select("""
            select id, username, password_hash, nickname, enabled, created_at, updated_at
            from users
            where username = #{username}
            """)
    Optional<User> findByUsername(String username);

    @Select("select count(1) > 0 from users where username = #{username}")
    boolean existsByUsername(String username);

    @Insert("""
            insert into users (username, password_hash, nickname, enabled, created_at, updated_at)
            values (#{username}, #{passwordHash}, #{nickname}, #{enabled}, #{createdAt}, #{updatedAt})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(User user);

    @Update("""
            update users
            set username = #{username},
                password_hash = #{passwordHash},
                nickname = #{nickname},
                enabled = #{enabled},
                updated_at = #{updatedAt}
            where id = #{id}
            """)
    int update(User user);

    default User save(User user) {
        if (user.getId() == null) {
            user.prePersist();
            insert(user);
        } else {
            user.preUpdate();
            update(user);
        }
        return user;
    }
}
