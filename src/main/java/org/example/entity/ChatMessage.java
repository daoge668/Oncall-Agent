package org.example.entity;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
public class ChatMessage {
    private Long id;

    private ChatSession session;

    private String role;

    private String content;

    private Long sequenceNo;

    private LocalDateTime createdAt;

    public void prePersist() {
        createdAt = LocalDateTime.now();
    }
}
