package ru.kirzhq.wazzup.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.kirzhq.wazzup.entity.ChatActivity;

public interface ChatActivityRepository extends JpaRepository<ChatActivity, String> {
}
