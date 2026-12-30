package dev.khukhuna.untoldthings.repository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End to end on real Postgres with the Flyway schema: submit, private author link, public endpoints,
 * and moderation done the way it is done today (an UPDATE of message_status in the database).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class AuthorLinkFlowTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MessageRepository messages;

    @BeforeEach
    void clean() {
        messages.deleteAll();
    }

    @Test
    void authorLinkPublicEndpointsAndModeration() throws Exception {
        JsonNode created = json.readTree(mvc.perform(post("/v1/messages").contentType("application/json")
                        .content("{\"to\":\"ნინო\",\"message\":\"პირადი წერილი\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long id = created.get("messageId").asLong();
        String token = created.get("authorToken").asText();

        // Only the hash is stored.
        Map<String, Object> row = jdbc.queryForMap("SELECT author_token_hash, message_status FROM untold_message WHERE id = ?", id);
        assertThat((String) row.get("author_token_hash")).matches("^[0-9a-f]{64}$").isNotEqualTo(token);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM untold_message WHERE author_token_hash = ? OR message LIKE ?",
                Integer.class, token, "%" + token + "%")).isZero();

        // Pending: author sees it, nobody else can read, find or touch it.
        mvc.perform(get("/v1/messages/" + id).header("X-Author-Token", token)).andExpect(status().isOk());
        mvc.perform(get("/v1/messages/" + id)).andExpect(status().isNotFound());
        assertThat(publicIds("")).doesNotContain(id);
        assertThat(publicIds("ნინო")).doesNotContain(id);
        assertThat(filteredIds("ნინო")).doesNotContain(id);
        for (String action : List.of("like", "unlike", "share")) {
            mvc.perform(post("/v1/messages/" + id + "/" + action)).andExpect(status().isNotFound());
        }
        assertThat(jdbc.queryForObject("SELECT likes + shares FROM untold_message WHERE id = ?", Integer.class, id)).isZero();

        // Moderator approves in the database, as today.
        jdbc.update("UPDATE untold_message SET message_status = 1 WHERE id = ?", id);
        mvc.perform(get("/v1/messages/" + id)).andExpect(status().isOk());
        assertThat(publicIds("")).contains(id);
        assertThat(publicIds("ნინო")).contains(id);
        assertThat(filteredIds("ნინო")).contains(id);
        mvc.perform(post("/v1/messages/" + id + "/like")).andExpect(status().isOk());
        mvc.perform(post("/v1/messages/" + id + "/share")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT likes FROM untold_message WHERE id = ?", Integer.class, id)).isEqualTo(1);

        // Moderator rejects: hidden again, but the author still sees the verdict.
        jdbc.update("UPDATE untold_message SET message_status = 2 WHERE id = ?", id);
        mvc.perform(get("/v1/messages/" + id)).andExpect(status().isNotFound());
        assertThat(publicIds("")).doesNotContain(id);
        String body = mvc.perform(get("/v1/messages/" + id).header("X-Author-Token", token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(body).at("/message/messageStatus").asText()).isEqualTo("REJECTED");
        assertThat(body).doesNotContain("authorTokenHash").doesNotContain((String) row.get("author_token_hash"));
    }

    @Test
    void rowsWithoutTokenStillWorkAndSchemaRejectsMalformedHashes() throws Exception {
        // How the data copy from SQL Server inserts rows: no author_token_hash.
        jdbc.update("INSERT INTO untold_message (id, message_to, message, \"timestamp\", likes, shares, message_status) VALUES (900, 'Nini', 'old', 1, 0, 0, 0)");
        jdbc.update("INSERT INTO untold_message (id, message_to, message, \"timestamp\", likes, shares, message_status) VALUES (901, 'Nini', 'old', 1, 0, 0, 1)");
        mvc.perform(get("/v1/messages/900")).andExpect(status().isNotFound());
        mvc.perform(get("/v1/messages/901")).andExpect(status().isOk());

        assertThatThrownBy(() -> jdbc.update("UPDATE untold_message SET author_token_hash = 'plain-token' WHERE id = 900"))
                .hasMessageContaining("untold_message_author_token_hash_format");
    }

    @Test
    void newYearEditionIsSetByTheModeratorAndSurvivesLikes() throws Exception {
        jdbc.update("INSERT INTO untold_message (id, message_to, message, \"timestamp\", likes, shares, message_status) VALUES (910, 'Nini', 'hi', 1, 0, 0, 1)");
        assertThat(newYearEdition(910).isNull()).isTrue();

        for (boolean choice : List.of(true, false)) {
            jdbc.update("UPDATE untold_message SET new_year_edition = ? WHERE id = 910", choice);
            mvc.perform(post("/v1/messages/910/like")).andExpect(status().isOk());
            assertThat(newYearEdition(910).isBoolean()).isTrue();
            assertThat(newYearEdition(910).asBoolean()).isEqualTo(choice);
        }

        String list = mvc.perform(get("/v1/messages")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(list).at("/messages/0/newYearEdition").isBoolean()).isTrue();

        // A like that loaded the letter before the moderator's change must not undo it.
        var stale = messages.findById(910L).orElseThrow();
        jdbc.update("UPDATE untold_message SET new_year_edition = true WHERE id = 910");
        stale.setLikes(50);
        messages.save(stale);
        assertThat(newYearEdition(910).asBoolean()).isTrue();
    }

    private JsonNode newYearEdition(long id) throws Exception {
        String body = mvc.perform(get("/v1/messages/" + id)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).at("/message/newYearEdition");
    }

    private List<Long> publicIds(String query) throws Exception {
        String body = mvc.perform(get("/v1/messages").param("query", query).param("size", "100"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("authorToken");
        return ids(json.readTree(body).get("messages"));
    }

    private List<Long> filteredIds(String query) throws Exception {
        String body = mvc.perform(post("/v1/messages/filtered").contentType("application/json")
                        .content(json.writeValueAsString(Map.of("query", query))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return ids(json.readTree(body).get("messages"));
    }

    private static List<Long> ids(JsonNode list) {
        return java.util.stream.StreamSupport.stream(list.spliterator(), false).map(n -> n.get("id").asLong()).toList();
    }
}
