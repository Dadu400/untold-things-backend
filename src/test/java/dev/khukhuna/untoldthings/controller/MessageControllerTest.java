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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

        mockMvc.perform(post("/v1/messages")
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());

        ArgumentCaptor<UntoldMessage> captor = ArgumentCaptor.forClass(UntoldMessage.class);
        verify(messageRepository).save(captor.capture());
        UntoldMessage saved = captor.getValue();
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
