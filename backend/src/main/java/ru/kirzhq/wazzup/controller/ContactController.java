package ru.kirzhq.wazzup.controller;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.kirzhq.wazzup.dto.CreateContactRequest;
import ru.kirzhq.wazzup.dto.WazzupContact;
import ru.kirzhq.wazzup.dto.WazzupContactsResponse;
import ru.kirzhq.wazzup.service.ContactService;
import ru.kirzhq.wazzup.service.ChatActivityService;
import java.time.Instant;
import java.util.Map;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import ru.kirzhq.wazzup.dto.RenameContactRequest;
import ru.kirzhq.wazzup.dto.UpdateContactRequest;
import jakarta.validation.constraints.Size;
import org.springframework.validation.annotation.Validated;

@RestController
@RequestMapping("/api/contacts")
@Validated
public class ContactController {

    private final ContactService contactService;
    private final ChatActivityService chatActivityService;

    public ContactController(ContactService contactService, ChatActivityService chatActivityService) {
        this.contactService = contactService;
        this.chatActivityService = chatActivityService;
    }

    @GetMapping("/activity")
    public Map<String, Instant> getActivity() {
        return chatActivityService.getAll();
    }

    @GetMapping
    public WazzupContactsResponse getContacts(
            @RequestParam(required = false)
            @Size(max = 200, message = "Строка поиска по имени слишком длинная") String name,
            @RequestParam(required = false)
            @Size(max = 40, message = "Строка поиска по телефону слишком длинная") String phone
    ) {
        return contactService.getContacts(name, phone);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public WazzupContact createContact(
            @Valid @RequestBody CreateContactRequest request,
            Principal principal
    ) {
        return contactService.createContact(request, principal.getName());
    }

    @PatchMapping("/{contactId}/name")
    public WazzupContact renameContact(
            @PathVariable String contactId,
            @Valid @RequestBody RenameContactRequest request
    ) {
        return contactService.renameContact(
                contactId,
                request
        );
    }

    @PatchMapping("/{contactId}")
    public WazzupContact updateContact(
            @PathVariable String contactId,
            @Valid @RequestBody UpdateContactRequest request,
            Principal principal
    ) {
        return contactService.updateContact(contactId, request, principal.getName());
    }

    @DeleteMapping("/{contactId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteContact(@PathVariable String contactId) {
        contactService.deleteContact(contactId);
    }

    @PostMapping("/{contactId}/start-chat")
    public WazzupContact startChat(
            @PathVariable String contactId,
            Principal principal
    ) {
        return contactService.startChat(contactId, principal.getName());
    }
}
