package org.example.service;

import org.example.entity.User;
import org.example.repository.UserRepository;
import org.example.security.JwtService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Transactional
    public User register(String username, String password, String nickname) {
        String cleanUsername = username.trim();
        if (userRepository.existsByUsername(cleanUsername)) {
            throw new IllegalArgumentException("用户名已存在");
        }
        User user = new User();
        user.setUsername(cleanUsername);
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setNickname((nickname == null || nickname.isBlank()) ? cleanUsername : nickname.trim());
        user.setEnabled(true);
        return userRepository.save(user);
    }

    public LoginResult login(String username, String password) {
        User user = userRepository.findByUsername(username.trim())
                .filter(User::getEnabled)
                .orElseThrow(() -> new IllegalArgumentException("用户名或密码错误"));
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new IllegalArgumentException("用户名或密码错误");
        }
        JwtService.TokenPair tokenPair = jwtService.createToken(user);
        return new LoginResult(toUserResponse(user), tokenPair.token(), tokenPair.expiresAt().toString());
    }

    public UserResponse getUser(Long id) {
        return userRepository.findById(id).map(this::toUserResponse)
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
    }

    public UserResponse toUserResponse(User user) {
        return new UserResponse(user.getId(), user.getUsername(), user.getNickname(), user.getCreatedAt().toString());
    }

    public record UserResponse(Long id, String username, String nickname, String createdAt) {
    }

    public record LoginResult(UserResponse user, String accessToken, String expiresAt) {
    }
}
