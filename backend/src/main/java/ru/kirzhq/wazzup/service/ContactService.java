package ru.kirzhq.wazzup.service;


import ru.kirzhq.wazzup.dto.RenameContactRequest;
import ru.kirzhq.wazzup.exception.ContactNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import ru.kirzhq.wazzup.client.WazzupApiClient;
import ru.kirzhq.wazzup.dto.CreateContactRequest;
import ru.kirzhq.wazzup.dto.SendMessageRequest;
import ru.kirzhq.wazzup.dto.SendMessageResponse;
import ru.kirzhq.wazzup.dto.WazzupChannel;
import ru.kirzhq.wazzup.dto.WazzupContact;
import ru.kirzhq.wazzup.dto.WazzupContactData;
import ru.kirzhq.wazzup.dto.WazzupContactsResponse;
import ru.kirzhq.wazzup.dto.WazzupUser;
import ru.kirzhq.wazzup.dto.UpdateContactRequest;
import ru.kirzhq.wazzup.exception.WazzupApiException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.Map;

@Service
public class ContactService {
    private static final String INITIAL_MESSAGE = "Здравствуйте!";
    private static final int CONTACT_READ_ATTEMPTS = 3;
    private static final long CONTACT_READ_DELAY_MS = 200;
    private static final int PAGE_SIZE = 100;
    private static final Set<String> PHONE_CHAT_TYPES = Set.of(
            "whatsapp",
            "telegram",
            "viber",
            "max"
    );

    // Ограничение защищает от бесконечного цикла при некорректной пагинации.
    private static final int MAX_PAGES = 10_000;

    private final WazzupApiClient wazzupApiClient;

    public ContactService(WazzupApiClient wazzupApiClient) {
        this.wazzupApiClient = wazzupApiClient;
    }

    public WazzupContactsResponse getContacts(
            String name,
            String phone
    ) {
        List<WazzupContact> allContacts = deduplicateForDisplay(getAllContacts().stream()
                .filter(this::hasSupportedChat)
                .toList());

        if (!StringUtils.hasText(name) && !StringUtils.hasText(phone)) {
            return new WazzupContactsResponse(
                    (long) allContacts.size(),
                    allContacts
            );
        }

        List<WazzupContact> filteredContacts = searchContacts(
                allContacts,
                name,
                phone
        );

        return new WazzupContactsResponse(
                (long) filteredContacts.size(),
                filteredContacts
        );
    }

    public WazzupContact createContact(
            CreateContactRequest request,
            String responsibleUserId
    ) {
        String name = request.name().trim();
        String phone = normalizePhone(request.phone());
        String chatType = normalizeChatType(request.chatType());
        String initialMessage = request.message() == null
                ? ""
                : request.message().trim();

        validatePhone(phone);
        if (!StringUtils.hasText(initialMessage)) {
            throw new IllegalArgumentException(
                    "Без первого сообщения создать контакт невозможно"
            );
        }
        if (!StringUtils.hasText(responsibleUserId)) {
            throw new IllegalArgumentException("Не указан ответственный сотрудник");
        }

        String contactId = "%013d-%s".formatted(
                System.currentTimeMillis(),
                UUID.randomUUID().toString().substring(0, 12)
        );

        WazzupChannel channel = findActiveChannel(chatType);
        SendMessageResponse sent = sendInitialMessage(
                chatType, phone, responsibleUserId.trim(), channel,
                initialMessage
        );

        WazzupContact existing = findContactByEndpoint(chatType, sent.chatId(), phone);
        if (existing != null) {
            WazzupContact updated = new WazzupContact(
                    existing.id(), existing.responsibleUserId(), name,
                    existing.contactData(), existing.uri()
            );
            wazzupApiClient.saveContacts(List.of(updated));
            return updated;
        }
        boolean usePhone = "telegram".equals(chatType) || "max".equals(chatType);
        WazzupContactData contactData = new WazzupContactData(
                chatType,
                sent.chatId(),
                null,
                usePhone ? phone : null
        );

        WazzupContact contact = new WazzupContact(
                contactId,
                responsibleUserId.trim(),
                name,
                List.of(contactData),
                null
        );

        wazzupApiClient.saveContacts(List.of(contact));
        return getCreatedContact(contactId);
    }

    private WazzupContact startChat(
            WazzupContact contact,
            String phone,
            String responsibleUserId,
            WazzupChannel channel
    ) {
        WazzupContactData data = contact.contactData().getFirst();
        String chatType = data.chatType();
        boolean usePhone = "telegram".equals(chatType) || "max".equals(chatType);

        SendMessageResponse sent = sendInitialMessage(
                chatType, phone, responsibleUserId, channel,
                INITIAL_MESSAGE
        );

        WazzupContact updated = new WazzupContact(
                contact.id(),
                responsibleUserId,
                contact.name(),
                List.of(new WazzupContactData(
                        chatType,
                        sent.chatId(),
                        data.username(),
                        usePhone ? phone : data.phone()
                )),
                contact.uri()
        );
        wazzupApiClient.saveContacts(List.of(updated));
        return getCreatedContact(contact.id());
    }

    private SendMessageResponse sendInitialMessage(
            String chatType,
            String phone,
            String responsibleUserId,
            WazzupChannel channel,
            String message
    ) {
        boolean usePhone = "telegram".equals(chatType) || "max".equals(chatType);
        return wazzupApiClient.sendMessage(new SendMessageRequest(
                channel.channelId(),
                chatType,
                usePhone ? null : phone,
                usePhone ? phone : null,
                message,
                responsibleUserId
        ));
    }

    public WazzupContact startChat(String contactId, String responsibleUserId) {
        WazzupContact contact = findContactById(contactId);
        if (contact.contactData() == null || contact.contactData().isEmpty()) {
            throw new IllegalArgumentException("У контакта нет данных мессенджера");
        }
        WazzupContactData data = contact.contactData().getFirst();
        String phone = normalizePhone(data.phone());
        if (phone.isBlank() && PHONE_CHAT_TYPES.contains(data.chatType())) {
            phone = normalizePhone(data.chatId());
        }
        validatePhone(phone);
        return startChat(
                contact,
                phone,
                responsibleUserId,
                findActiveChannel(data.chatType())
        );
    }

    private WazzupChannel findActiveChannel(String chatType) {
        Set<String> transports = switch (chatType) {
            case "whatsapp" -> Set.of("whatsapp", "wapi");
            case "telegram" -> Set.of("tgapi");
            case "max" -> Set.of("max");
            case "viber" -> Set.of("viber");
            default -> Set.of(chatType);
        };
        WazzupChannel[] channels = wazzupApiClient.getChannels();
        if (channels != null) {
            for (WazzupChannel channel : channels) {
                if (channel != null
                        && "active".equalsIgnoreCase(channel.state())
                        && transports.contains(channel.transport())) {
                    return channel;
                }
            }
        }
        throw new WazzupApiException(
                "Контакт сохранён, но активный канал " + chatType + " не найден"
        );
    }

    private List<WazzupContact> getAllContacts() {
        List<WazzupContact> contacts = new ArrayList<>();

        int offset = 0;
        int pageNumber = 0;
        long totalCount = Long.MAX_VALUE;

        while (contacts.size() < totalCount) {
            if (pageNumber >= MAX_PAGES) {
                throw new WazzupApiException(
                        "Превышено допустимое количество страниц контактов"
                );
            }

            WazzupContactsResponse response =
                    wazzupApiClient.getContactsPage(offset);

            if (response == null) {
                throw new WazzupApiException(
                        "Wazzup вернул пустой ответ со списком контактов"
                );
            }

            boolean totalCountKnown = response.count() != null;
            if (totalCountKnown) {
                totalCount = response.count();
            }

            List<WazzupContact> page = response.data();

            if (page == null || page.isEmpty()) {
                break;
            }

            contacts.addAll(page);

            offset += page.size();
            pageNumber++;

            if (!totalCountKnown && page.size() < PAGE_SIZE) {
                break;
            }
        }

        return contacts;
    }

    private List<WazzupContact> searchContacts(
            List<WazzupContact> contacts,
            String name,
            String phone
    ) {
        String normalizedName = StringUtils.hasText(name)
                ? name.trim().toLowerCase(Locale.ROOT)
                : "";
        String normalizedPhone = StringUtils.hasText(phone)
                ? normalizePhone(phone)
                : "";

        return contacts.stream()
                .filter(contact ->
                        (normalizedName.isBlank()
                                || matchesName(contact, normalizedName))
                                && (normalizedPhone.isBlank()
                                || matchesPhone(contact, normalizedPhone))
                )
                .toList();
    }

    private boolean hasSupportedChat(WazzupContact contact) {
        if (contact == null || contact.contactData() == null) return false;
        return contact.contactData().stream()
                .anyMatch(data -> data != null
                        && StringUtils.hasText(data.chatType())
                        && PHONE_CHAT_TYPES.contains(
                        data.chatType().trim().toLowerCase(Locale.ROOT)
                )
                        && StringUtils.hasText(data.chatId()));
    }

    private List<WazzupContact> deduplicateForDisplay(List<WazzupContact> contacts) {
        Map<String, WazzupContact> unique = new LinkedHashMap<>();
        for (WazzupContact contact : contacts) {
            String signature = contact.contactData().stream()
                    .filter(java.util.Objects::nonNull)
                    .filter(data -> StringUtils.hasText(data.chatType())
                            && StringUtils.hasText(data.chatId()))
                    .map(data -> normalizeImportedChatType(data.chatType())
                            + ":" + data.chatId().trim())
                    .distinct()
                    .sorted(Comparator.naturalOrder())
                    .reduce((left, right) -> left + "|" + right)
                    .orElse("contact:" + contact.id());
            unique.merge(signature, contact, this::preferVisibleDuplicate);
        }
        return new ArrayList<>(unique.values());
    }

    private WazzupContact preferVisibleDuplicate(WazzupContact first, WazzupContact second) {
        boolean firstCreatedByApplication = first.id().matches("\\d{13}-.*");
        boolean secondCreatedByApplication = second.id().matches("\\d{13}-.*");
        if (firstCreatedByApplication != secondCreatedByApplication) {
            return secondCreatedByApplication ? second : first;
        }
        return second;
    }

    private boolean matchesName(
            WazzupContact contact,
            String search
    ) {
        if (contact == null || contact.name() == null) {
            return false;
        }

        return contact.name()
                .toLowerCase(Locale.ROOT)
                .contains(search);
    }

    private boolean matchesPhone(
            WazzupContact contact,
            String searchPhone
    ) {
        if (contact == null
                || searchPhone.isBlank()
                || contact.contactData() == null) {
            return false;
        }

        boolean directMatch = contact.contactData()
                .stream()
                .anyMatch(data ->
                        data != null
                                && (
                                containsPhone(
                                        data.phone(),
                                        searchPhone
                                )
                                        || (isPhoneChatId(data.chatType()) && containsPhone(
                                        data.chatId(),
                                        searchPhone
                                ))
                        )
                );
        if (directMatch) return true;

        for (String chatType : List.of("telegram", "max")) {
            List<String> chatIds = contact.contactData().stream()
                    .filter(java.util.Objects::nonNull)
                    .filter(data -> chatType.equalsIgnoreCase(data.chatType()))
                    .map(WazzupContactData::chatId)
                    .filter(StringUtils::hasText)
                    .toList();
            if (chatIds.size() >= 2 && chatIds.stream().anyMatch(value ->
                    isLikelyImportedPhone(value) && containsPhone(value, searchPhone))) {
                return true;
            }
        }
        return false;
    }

    private boolean isLikelyImportedPhone(String value) {
        String phone = normalizePhone(value);
        return phone.length() == 11 && phone.startsWith("7");
    }

    private boolean isPhoneChatId(String chatType) {
        return "whatsapp".equalsIgnoreCase(chatType)
                || "viber".equalsIgnoreCase(chatType);
    }

    private boolean containsPhone(
            String value,
            String searchPhone
    ) {
        if (value == null) {
            return false;
        }

        return normalizePhone(value).contains(searchPhone);
    }

    private String normalizePhone(String value) {
        if (value == null) {
            return "";
        }

        String digits = value.replaceAll("\\D", "");

        if (digits.length() == 11 && digits.startsWith("8")) {
            return "7" + digits.substring(1);
        }

        return digits;
    }

    private void validatePhone(String phone) {
        if (phone.length() < 10 || phone.length() > 15) {
            throw new IllegalArgumentException(
                    "Номер телефона должен содержать от 10 до 15 цифр"
            );
        }
    }

    private String normalizeChatType(String chatType) {
        if (!StringUtils.hasText(chatType)) {
            return "whatsapp";
        }

        String normalizedChatType = chatType
                .trim()
                .toLowerCase(Locale.ROOT);

        if (!PHONE_CHAT_TYPES.contains(normalizedChatType)) {
            throw new IllegalArgumentException(
                    "Поддерживаются WhatsApp, Telegram, Viber и MAX"
            );
        }

        return normalizedChatType;
    }

    private WazzupContactData createContactData(
            String chatType,
            String phone
    ) {
        String phoneField = "telegram".equals(chatType)
                || "max".equals(chatType)
                ? phone
                : null;

        return new WazzupContactData(chatType, phone, null, phoneField);
    }


    private WazzupContact getCreatedContact(String contactId) {
        WazzupApiException lastException = null;

        for (int attempt = 1; attempt <= CONTACT_READ_ATTEMPTS; attempt++) {
            try {
                return wazzupApiClient.getContactById(contactId);
            } catch (WazzupApiException exception) {
                lastException = exception;

                if (attempt < CONTACT_READ_ATTEMPTS) {
                    sleepBeforeRetry();
                }
            }
        }

        throw new WazzupApiException(
                "Контакт был отправлен в Wazzup, но его не удалось прочитать после сохранения",
                lastException
        );
    }

    private void sleepBeforeRetry() {
        try {
            Thread.sleep(CONTACT_READ_DELAY_MS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();

            throw new WazzupApiException(
                    "Ожидание получения созданного контакта было прервано",
                    exception
            );
        }
    }

    public WazzupContact renameContact(
            String contactId,
            RenameContactRequest request
    ) {
        if (!StringUtils.hasText(contactId)) {
            throw new IllegalArgumentException(
                    "ID контакта не должен быть пустым"
            );
        }

        String normalizedContactId = contactId.trim();
        validateContactId(normalizedContactId);
        String newName = request.name().trim();

        WazzupContact existingContact = findContactById(
                normalizedContactId
        );

        WazzupContact updatedContact = new WazzupContact(
                existingContact.id(),
                existingContact.responsibleUserId(),
                newName,
                existingContact.contactData(),
                existingContact.uri()
        );

        wazzupApiClient.saveContacts(List.of(updatedContact));

        return updatedContact;
    }

    public void deleteContact(String contactId) {
        if (!StringUtils.hasText(contactId)) {
            throw new IllegalArgumentException(
                    "ID контакта не должен быть пустым"
            );
        }

        String normalizedContactId = contactId.trim();
        validateContactId(normalizedContactId);
        wazzupApiClient.deleteContact(normalizedContactId);
    }

    public WazzupContact updateContact(
            String contactId,
            UpdateContactRequest request,
            String responsibleUserId
    ) {
        if (!StringUtils.hasText(contactId)) {
            throw new IllegalArgumentException(
                    "ID контакта не должен быть пустым"
            );
        }

        validateContactId(contactId.trim());

        String phone = normalizePhone(request.phone());
        String chatType = normalizeChatType(request.chatType());
        if (!phone.isBlank()) validatePhone(phone);
        if (("whatsapp".equals(chatType) || "viber".equals(chatType)) && phone.isBlank()) {
            throw new IllegalArgumentException("Для WhatsApp и Viber номер телефона обязателен");
        }

        WazzupContact existingContact = findContactById(contactId.trim());
        WazzupContactData existingData = existingContact.contactData() == null
                ? null
                : existingContact.contactData().stream()
                .filter(data -> data != null
                        && chatType.equalsIgnoreCase(data.chatType())
                        && (!StringUtils.hasText(request.chatId())
                        || request.chatId().trim().equals(data.chatId())))
                .findFirst().orElse(null);
        if (existingData == null) {
            throw new IllegalArgumentException(
                    "Мессенджер существующего контакта менять нельзя. Создайте новый контакт"
            );
        }
        if (("whatsapp".equals(chatType) || "viber".equals(chatType))
                && !normalizePhone(existingData.chatId()).equals(phone)) {
            throw new IllegalArgumentException(
                    "Номер существующего чата менять нельзя. Создайте новый контакт"
            );
        }

        WazzupContactData updatedData = ("telegram".equals(chatType) || "max".equals(chatType))
                ? new WazzupContactData(
                existingData.chatType(), existingData.chatId(), existingData.username(),
                phone.isBlank() ? existingData.phone() : phone
        ) : existingData;
        List<WazzupContactData> preservedData = existingContact.contactData().stream()
                .map(data -> data == existingData ? updatedData : data)
                .toList();
        WazzupContact updatedContact = new WazzupContact(
                existingContact.id(),
                existingContact.responsibleUserId(),
                request.name().trim(),
                preservedData,
                existingContact.uri()
        );

        wazzupApiClient.saveContacts(List.of(updatedContact));
        return updatedContact;
    }

    private WazzupContact findContactByEndpoint(String chatType, String chatId, String phone) {
        String normalizedType = normalizeChatType(chatType);
        String normalizedChatId = StringUtils.hasText(chatId) ? chatId.trim() : "";
        String normalizedPhone = normalizePhone(phone);
        return getAllContacts().stream()
                .filter(contact -> contact != null && contact.contactData() != null)
                .filter(contact -> contact.contactData().stream().anyMatch(data -> {
                    if (data == null || !normalizedType.equalsIgnoreCase(data.chatType())) return false;
                    if (StringUtils.hasText(data.chatId())
                            && data.chatId().trim().equals(normalizedChatId)) return true;
                    String existingPhone = normalizePhone(data.phone());
                    if (("whatsapp".equals(normalizedType) || "viber".equals(normalizedType))
                            && StringUtils.hasText(data.chatId())) {
                        existingPhone = normalizePhone(data.chatId());
                    }
                    return !normalizedPhone.isBlank() && normalizedPhone.equals(existingPhone);
                }))
                .findFirst().orElse(null);
    }

    private WazzupContact findContactById(String contactId) {
        try {
            return wazzupApiClient.getContactById(contactId);
        } catch (WazzupApiException exception) {
            throw new ContactNotFoundException(contactId);
        }
    }

    private void validateContactId(String contactId) {
        if (contactId.length() > 64) {
            throw new IllegalArgumentException("ID контакта не должен превышать 64 символа");
        }
    }

    public synchronized boolean ensureChatContact(
            String chatType,
            String chatId,
            String username,
            String phone,
            String name
    ) {
        return ensureChatContacts(List.of(new ChatContactCandidate(
                chatType, chatId, username, phone, name
        ))) > 0;
    }

    public synchronized int ensureChatContacts(List<ChatContactCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return 0;

        Set<String> existingKeys = new java.util.HashSet<>();
        java.util.Map<String, WazzupContact> existingByChatKey = new java.util.HashMap<>();
        java.util.Map<String, WazzupContact> emptyContactsByName = new java.util.HashMap<>();
        for (WazzupContact contact : getAllContacts()) {
            if (contact == null || contact.contactData() == null) continue;
            if (contact.contactData().isEmpty() && StringUtils.hasText(contact.name())) {
                emptyContactsByName.putIfAbsent(
                        contact.name().trim().toLowerCase(Locale.ROOT), contact
                );
            }
            for (WazzupContactData data : contact.contactData()) {
                if (data == null || !StringUtils.hasText(data.chatType())) continue;
                if (StringUtils.hasText(data.chatId())) {
                    String key = data.chatType().toLowerCase(Locale.ROOT) + ":" + data.chatId();
                    existingKeys.add(key);
                    existingByChatKey.putIfAbsent(key, contact);
                }
                String dataPhone = normalizePhone(data.phone());
                if (!dataPhone.isBlank()) {
                    existingKeys.add(data.chatType().toLowerCase(Locale.ROOT) + ":phone:" + dataPhone);
                }
            }
        }

        List<WazzupContact> newContacts = new ArrayList<>();
        String responsibleUserId = null;
        for (ChatContactCandidate candidate : candidates) {
            String chatType = candidate.chatType();
            String chatId = candidate.chatId();
            if (!StringUtils.hasText(chatType) || !StringUtils.hasText(chatId)) continue;

            String normalizedType = normalizeImportedChatType(chatType);
            if (normalizedType.endsWith("group")) continue;
            String normalizedChatId = chatId.trim();
            String normalizedPhone = normalizePhone(candidate.phone());
            String chatKey = normalizedType + ":" + normalizedChatId;
            String phoneKey = normalizedType + ":phone:" + normalizedPhone;
            String contactName = StringUtils.hasText(candidate.name())
                    ? candidate.name().trim()
                    : (StringUtils.hasText(candidate.username())
                    ? candidate.username().trim() : null);
            if (!isUsableImportedName(contactName, normalizedChatId, normalizedPhone)) continue;
            WazzupContact existingContact = existingByChatKey.get(chatKey);
            if (existingContact != null) {
                continue;
            }
            if (!normalizedPhone.isBlank() && existingKeys.contains(phoneKey)) continue;

            WazzupContact emptyContact = emptyContactsByName.remove(
                    contactName.toLowerCase(Locale.ROOT)
            );
            if (emptyContact == null && responsibleUserId == null) {
                WazzupUser[] users = wazzupApiClient.getUsers();
                if (users == null || users.length == 0 || !StringUtils.hasText(users[0].id())) {
                    throw new WazzupApiException("В Wazzup нет сотрудника для новых контактов");
                }
                responsibleUserId = users[0].id();
            }
            newContacts.add(new WazzupContact(
                    emptyContact == null ? UUID.randomUUID().toString() : emptyContact.id(),
                    emptyContact == null ? responsibleUserId : emptyContact.responsibleUserId(),
                contactName,
                List.of(new WazzupContactData(
                        normalizedType,
                        normalizedChatId,
                            StringUtils.hasText(candidate.username()) ? candidate.username().trim() : null,
                        normalizedPhone.isBlank() ? null : normalizedPhone
                )),
                emptyContact == null ? null : emptyContact.uri()
            ));
            existingKeys.add(chatKey);
            if (!normalizedPhone.isBlank()) existingKeys.add(phoneKey);
        }

        for (int from = 0; from < newContacts.size(); from += 100) {
            wazzupApiClient.saveContacts(newContacts.subList(from, Math.min(from + 100, newContacts.size())));
        }
        return newContacts.size();
    }

    public Set<String> getExistingChatKeys() {
        Set<String> keys = new java.util.HashSet<>();
        for (WazzupContact contact : getAllContacts()) {
            if (contact == null || contact.contactData() == null) continue;
            for (WazzupContactData data : contact.contactData()) {
                if (data == null || !StringUtils.hasText(data.chatType())
                        || !StringUtils.hasText(data.chatId())) continue;
                keys.add(normalizeImportedChatType(data.chatType()) + ":" + data.chatId().trim());
            }
        }
        return keys;
    }

    private String normalizeImportedChatType(String chatType) {
        String normalized = chatType.trim().toLowerCase(Locale.ROOT);
        return "tgapi".equals(normalized) ? "telegram" : normalized;
    }

    private boolean isUsableImportedName(String name, String chatId, String phone) {
        if (!StringUtils.hasText(name)) return false;
        String normalizedName = name.trim();
        String nameDigits = normalizedName.replaceAll("\\D", "");
        return !normalizedName.equals(chatId)
                && !(nameDigits.length() >= 7
                && (nameDigits.equals(chatId) || nameDigits.equals(phone)))
                && !normalizedName.matches("[0-9_\\-]{5,}");
    }

    public record ChatContactCandidate(
            String chatType, String chatId, String username, String phone, String name
    ) {}
}
