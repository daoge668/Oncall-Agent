package org.example.repository;

import org.apache.ibatis.annotations.Mapper;
import org.example.entity.User;

import java.util.Optional;

@Mapper
public interface UserRepository {
    Optional<User> findById(Long id);

    Optional<User> findByUsername(String username);

    boolean existsByUsername(String username);

    int insert(User user);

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
