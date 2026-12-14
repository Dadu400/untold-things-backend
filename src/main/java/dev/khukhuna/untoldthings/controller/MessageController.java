package dev.khukhuna.untoldthings.controller;

import dev.khukhuna.untoldthings.dto.*;
import dev.khukhuna.untoldthings.entity.UntoldMessage;
import dev.khukhuna.untoldthings.repository.MessageRepository;
import dev.khukhuna.untoldthings.utils.AuthorTokens;
import dev.khukhuna.untoldthings.utils.RecipientRules;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collections;
import java.util.List;

@RestController
public class MessageController {

    @Autowired
    private MessageRepository messageRepository;

    @GetMapping("/v1/messages")
    public GetMessagesResponse getApprovedMessages(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "100") int size,
            @RequestParam(defaultValue = "") String query
    ) {
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "id"));
        String normalizedQuery = RecipientRules.normalizeSearchQuery(query);
        String escapedPattern = "%" + RecipientRules.escapeLikeLiteral(normalizedQuery) + "%";
        Page<UntoldMessage> responsePage = messageRepository.getUntoldMessageByMessageStatus(UntoldMessage.MessageStatus.APPROVED, escapedPattern, pageable);

        GetMessagesResponse messages = new GetMessagesResponse();
        messages.setMessages(responsePage.getContent());
        return messages;
    }

    /** Header carrying the private author token. A header (not the URL) keeps it out of access logs. */
    public static final String AUTHOR_TOKEN_HEADER = "X-Author-Token";

    /**
     * Approved messages are public. Pending and rejected ones are returned only to a request carrying
     * that message's author token; everyone else gets the same 404 as for an id that doesn't exist.
     */
    @GetMapping("/v1/messages/{id}")
    public ResponseEntity<GetMessageResponse> getMessageById(
            @PathVariable Long id,
            @RequestHeader(value = AUTHOR_TOKEN_HEADER, required = false) String authorToken
    ) {
        UntoldMessage found = messageRepository.findById(id).orElse(null);
        if (found == null) {
            throw notFound();
        }
        GetMessageResponse response = new GetMessageResponse();
        response.setMessage(found);
        if (found.getMessageStatus() == UntoldMessage.MessageStatus.APPROVED) {
            return ResponseEntity.ok(response);
        }
        if (!AuthorTokens.matches(authorToken, found.getAuthorTokenHash())) {
            throw notFound();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(response);
    }

    @PostMapping("/v1/messages")
    public AddMessageResponse addMessage(@RequestBody PostMessageRequest message) {
        if (message == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Request body is required");
        }

        String normalizedRecipient = RecipientRules.normalizeRecipient(message.getTo());
        try {
            RecipientRules.validateForNewMessage(normalizedRecipient);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
        }

        if (message.getMessage() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Message is required");
        }
        if (message.getMessage().length() > 230) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Message is too long");
        }
        UntoldMessage newMessage = new UntoldMessage();
        newMessage.setMessageTo(normalizedRecipient);
        newMessage.setMessage(message.getMessage());
        newMessage.setTimestamp(System.currentTimeMillis());
        newMessage.setLikes(0);
        newMessage.setShares(0);
        newMessage.setMessageStatus(UntoldMessage.MessageStatus.PENDING);
        String authorToken = AuthorTokens.generate();
        newMessage.setAuthorTokenHash(AuthorTokens.hash(authorToken));

        messageRepository.save(newMessage);

        return new AddMessageResponse(newMessage.getId(), authorToken);
    }

    @PostMapping("/v1/messages/{id}/like")
    public void likeMessage(@PathVariable Long id) {
        UntoldMessage untoldMessage = approvedOrNotFound(id);
        untoldMessage.setLikes(untoldMessage.getLikes() + 1);
        messageRepository.save(untoldMessage);
    }

    @PostMapping("/v1/messages/{id}/unlike")
    public void unlikeMessage(@PathVariable Long id) {
        UntoldMessage untoldMessage = approvedOrNotFound(id);
        untoldMessage.setLikes(untoldMessage.getLikes() - 1);
        messageRepository.save(untoldMessage);
    }

    @PostMapping("/v1/messages/{id}/share")
    public void shareMessage(@PathVariable Long id) {
        UntoldMessage untoldMessage = approvedOrNotFound(id);
        untoldMessage.setShares(untoldMessage.getShares() + 1);
        messageRepository.save(untoldMessage);
    }

    @PostMapping("/v1/messages/filtered")
    public GetMessagesResponse getFilteredUntoldMessage(@RequestBody GetFilteredMessageRequest message) {
        if (message == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Request body is required");
        }
        String normalizedQuery = RecipientRules.normalizeSearchQuery(message.getQuery());
        List <UntoldMessage> response = messageRepository.getFilteredUntoldMessage(UntoldMessage.MessageStatus.APPROVED, normalizedQuery);
        Collections.reverse(response);

        GetMessagesResponse messages = new GetMessagesResponse();
        messages.setMessages(response);
        return messages;
    }

    /** Likes and shares only ever touch approved messages; anything else looks like it doesn't exist. */
    private UntoldMessage approvedOrNotFound(Long id) {
        return messageRepository.findByIdAndMessageStatus(id, UntoldMessage.MessageStatus.APPROVED)
                .orElseThrow(MessageController::notFound);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
