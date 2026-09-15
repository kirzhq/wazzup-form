package ru.kirzhq.wazzup.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import ru.kirzhq.wazzup.entity.ChatActivity;
import ru.kirzhq.wazzup.repository.ChatActivityRepository;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

@Service
public class ChatActivityService {
    private final ChatActivityRepository repository;

    public ChatActivityService(ChatActivityRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public void record(String chatType, String chatId, Instant occurredAt) {
        if (!StringUtils.hasText(chatType) || !StringUtils.hasText(chatId)
                || occurredAt == null || Instant.EPOCH.equals(occurredAt)) return;
        String normalizedType = normalizeType(chatType);
        String normalizedId = chatId.trim();
        String key = key(normalizedType, normalizedId);
        ChatActivity activity = repository.findById(key).orElseGet(ChatActivity::new);
        if (activity.getLastActivityAt() != null
                && !occurredAt.isAfter(activity.getLastActivityAt())) return;
        activity.setId(key);
        activity.setChatType(normalizedType);
        activity.setChatId(normalizedId);
        activity.setLastActivityAt(occurredAt);
        repository.save(activity);
    }

    public Map<String, Instant> getAll() {
        Map<String, Instant> result = new LinkedHashMap<>();
        repository.findAll().forEach(activity ->
                result.put(activity.getId(), activity.getLastActivityAt()));
        return result;
    }

    public boolean isEmpty() {
        return repository.count() == 0;
    }

    public static String key(String chatType, String chatId) {
        return normalizeType(chatType) + ":" + chatId.trim();
    }

    private static String normalizeType(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return "tgapi".equals(normalized) ? "telegram" : normalized;
    }
}
