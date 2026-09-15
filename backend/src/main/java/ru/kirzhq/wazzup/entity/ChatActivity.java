package ru.kirzhq.wazzup.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "chat_activity")
public class ChatActivity {
    @Id
    @Column(length = 240)
    private String id;

    @Column(name = "chat_type", nullable = false, length = 32)
    private String chatType;

    @Column(name = "chat_id", nullable = false, length = 200)
    private String chatId;

    @Column(name = "last_activity_at", nullable = false)
    private Instant lastActivityAt;

    public ChatActivity() {}

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getChatType() { return chatType; }
    public void setChatType(String chatType) { this.chatType = chatType; }
    public String getChatId() { return chatId; }
    public void setChatId(String chatId) { this.chatId = chatId; }
    public Instant getLastActivityAt() { return lastActivityAt; }
    public void setLastActivityAt(Instant lastActivityAt) { this.lastActivityAt = lastActivityAt; }
}
