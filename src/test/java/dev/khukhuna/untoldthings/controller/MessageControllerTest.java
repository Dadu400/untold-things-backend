package dev.khukhuna.untoldthings.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.khukhuna.untoldthings.dto.PostMessageRequest;
import dev.khukhuna.untoldthings.entity.UntoldMessage;
import dev.khukhuna.untoldthings.repository.MessageRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import dev.khukhuna.untoldthings.utils.AuthorTokens;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MessageController.class)
class MessageControllerTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private MessageRepository messageRepository;

    @Test
    void rejectsInvalidCreateRequestsWithBadRequest() throws Exception {
        mockMvc.perform(post("/v1/messages")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isBadRequest());

        expectBadCreate("დედა ❤️", "hi");
        expectBadCreate("ა".repeat(25), "hi");
        expectBadCreate("Nini", null);
        expectBadCreate("Nini", "ა".repeat(231));
    }

    @Test
    void storesNormalizedRecipientForValidCreateRequest() throws Exception {
        when(messageRepository.save(any(UntoldMessage.class))).thenAnswer(invocation -> {
            UntoldMessage message = invocation.getArgument(0);
            message.setId(42L);
            return message;
        });

        PostMessageRequest request = new PostMessageRequest();
        request.setTo("  Jose\u0301   O’Connor  ");
        request.setMessage("hello");

        String body = mockMvc.perform(post("/v1/messages")
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messageId").value(42))
                .andExpect(jsonPath("$.authorTokenHash").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String token = objectMapper.readTree(body).get("authorToken").asText();

        ArgumentCaptor<UntoldMessage> captor = ArgumentCaptor.forClass(UntoldMessage.class);
        verify(messageRepository).save(captor.capture());
        UntoldMessage saved = captor.getValue();
        assertThat(token).matches("^[A-Za-z0-9_-]{43}$");
        assertThat(saved.getAuthorTokenHash()).isEqualTo(AuthorTokens.hash(token)).isNotEqualTo(token);
        assertThat(saved.getMessageTo()).isEqualTo("José O’Connor");
        assertThat(saved.getMessage()).isEqualTo("hello");
        assertThat(saved.getMessageStatus()).isEqualTo(UntoldMessage.MessageStatus.PENDING);
    }

    @Test
    void normalizesAndEscapesSearchQuery() throws Exception {
        Page<UntoldMessage> page = new PageImpl<>(List.of());
        when(messageRepository.getUntoldMessageByMessageStatus(eq(UntoldMessage.MessageStatus.APPROVED), any(String.class), any(Pageable.class)))
                .thenReturn(page);

        mockMvc.perform(get("/v1/messages").param("query", "  O’Connor%_[!  "))
                .andExpect(status().isOk());

        verify(messageRepository).getUntoldMessageByMessageStatus(eq(UntoldMessage.MessageStatus.APPROVED), eq("%o'connor!%!_![!!%"), any(Pageable.class));
    }

    @Test
    void normalizesFilteredQueryForExactMatch() throws Exception {
        when(messageRepository.getFilteredUntoldMessage(eq(UntoldMessage.MessageStatus.APPROVED), any(String.class)))
                .thenReturn(List.of());

        mockMvc.perform(post("/v1/messages/filtered")
                        .contentType("application/json")
                        .content("{\"query\":\"  O’Connor  \"}"))
                .andExpect(status().isOk());

        verify(messageRepository).getFilteredUntoldMessage(UntoldMessage.MessageStatus.APPROVED, "o'connor");
    }

    @Test
    void approvedMessageIsPublicAndNeverShowsTheTokenHash() throws Exception {
        stored(7L, UntoldMessage.MessageStatus.APPROVED, "a".repeat(64));

        mockMvc.perform(get("/v1/messages/7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message.id").value(7))
                .andExpect(jsonPath("$.message.messageStatus").value("APPROVED"))
                .andExpect(jsonPath("$.message.authorTokenHash").doesNotExist())
                .andExpect(jsonPath("$.message.authorToken").doesNotExist());
    }

    @Test
    void pendingAndRejectedAreNotFoundWithoutTheAuthorToken() throws Exception {
        String token = AuthorTokens.generate();
        for (UntoldMessage.MessageStatus status : List.of(UntoldMessage.MessageStatus.PENDING, UntoldMessage.MessageStatus.REJECTED)) {
            stored(8L, status, AuthorTokens.hash(token));

            mockMvc.perform(get("/v1/messages/8")).andExpect(status().isNotFound());
            mockMvc.perform(get("/v1/messages/8").header("X-Author-Token", AuthorTokens.generate())).andExpect(status().isNotFound());
            mockMvc.perform(get("/v1/messages/8").header("X-Author-Token", AuthorTokens.hash(token))).andExpect(status().isNotFound());
            mockMvc.perform(get("/v1/messages/8").header("X-Author-Token", "not a token")).andExpect(status().isNotFound());
            mockMvc.perform(get("/v1/messages/8").param("token", token)).andExpect(status().isNotFound()); // only the header counts

            mockMvc.perform(get("/v1/messages/8").header("X-Author-Token", token))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                    .andExpect(jsonPath("$.message.messageStatus").value(status.name()))
                    .andExpect(jsonPath("$.message.authorTokenHash").doesNotExist());
        }
    }

    @Test
    void migratedPendingMessageWithoutTokenStaysHidden() throws Exception {
        stored(9L, UntoldMessage.MessageStatus.PENDING, null);
        mockMvc.perform(get("/v1/messages/9")).andExpect(status().isNotFound());
        mockMvc.perform(get("/v1/messages/9").header("X-Author-Token", AuthorTokens.generate())).andExpect(status().isNotFound());
    }

    @Test
    void unknownIdIsNotFound() throws Exception {
        when(messageRepository.findById(404L)).thenReturn(Optional.empty());
        mockMvc.perform(get("/v1/messages/404")).andExpect(status().isNotFound());
    }

    @Test
    void likesAndSharesOnlyTouchApprovedMessages() throws Exception {
        when(messageRepository.findByIdAndMessageStatus(10L, UntoldMessage.MessageStatus.APPROVED)).thenReturn(Optional.empty());
        for (String action : List.of("like", "unlike", "share")) {
            mockMvc.perform(post("/v1/messages/10/" + action)).andExpect(status().isNotFound());
        }
        verify(messageRepository, never()).save(any(UntoldMessage.class));

        UntoldMessage approved = new UntoldMessage(11L, "Nini", "hi", 1L, 3, 1, UntoldMessage.MessageStatus.APPROVED);
        when(messageRepository.findByIdAndMessageStatus(11L, UntoldMessage.MessageStatus.APPROVED)).thenReturn(Optional.of(approved));
        mockMvc.perform(post("/v1/messages/11/like")).andExpect(status().isOk());
        mockMvc.perform(post("/v1/messages/11/share")).andExpect(status().isOk());
        assertThat(approved.getLikes()).isEqualTo(4);
        assertThat(approved.getShares()).isEqualTo(2);
    }

    private void stored(Long id, UntoldMessage.MessageStatus status, String tokenHash) {
        UntoldMessage message = new UntoldMessage(id, "Nini", "secret text", 1L, 0, 0, status);
        message.setAuthorTokenHash(tokenHash);
        when(messageRepository.findById(id)).thenReturn(Optional.of(message));
    }

    private void expectBadCreate(String to, String message) throws Exception {
        PostMessageRequest request = new PostMessageRequest();
        request.setTo(to);
        request.setMessage(message);

        mockMvc.perform(post("/v1/messages")
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }
}
