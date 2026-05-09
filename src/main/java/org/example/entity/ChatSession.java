package org.example.entity;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
public class ChatSession {
    private String id;

    private User user;

    private String title;

    private String summary;

    private Long summaryUptoSequenceNo = 0L;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public void prePersist() {
        LocalDateTime now = LocalDateTime.now();
        createdAt = now;
        updatedAt = now;
        if (summaryUptoSequenceNo == null) {
            summaryUptoSequenceNo = 0L;
        }
    }

    public void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
