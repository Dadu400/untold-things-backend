package dev.khukhuna.untoldthings.repository;

import dev.khukhuna.untoldthings.dto.BoughtProduct;
import dev.khukhuna.untoldthings.entity.Order;
import dev.khukhuna.untoldthings.entity.UntoldMessage;
import dev.khukhuna.untoldthings.utils.RecipientRules;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the Flyway schema against the same Postgres major version as production,
 * lets Hibernate validate it, and exercises the queries that behaved differently
 * on SQL Server (case folding of Georgian/Latin text, LIKE escaping, Unicode storage).
 * Skipped when Docker is not available.
 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class PostgresSchemaTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private MessageRepository messageRepository;

    @Autowired
    private OrderRepository orderRepository;

    @BeforeEach
    void clean() {
        messageRepository.deleteAll();
        orderRepository.deleteAll();
    }

    @Test
    void storesAndSearchesGeorgianAndLatinRecipients() {
        save("ნინო", UntoldMessage.MessageStatus.APPROVED);
        save("Ნინო", UntoldMessage.MessageStatus.APPROVED); // Mtavruli capital
        save("O’Connor", UntoldMessage.MessageStatus.APPROVED);
        save("100% Nini", UntoldMessage.MessageStatus.APPROVED);
        save("ნინო", UntoldMessage.MessageStatus.PENDING);

        assertThat(search("ნინო")).hasSize(2);
        assertThat(search("ᲜᲘᲜᲝ")).hasSize(2);
        assertThat(search("o'connor")).extracting(UntoldMessage::getMessageTo).containsExactly("O’Connor");
        assertThat(search("100%")).extracting(UntoldMessage::getMessageTo).containsExactly("100% Nini");
        assertThat(search("_")).isEmpty();

        assertThat(messageRepository.getFilteredUntoldMessage(
                UntoldMessage.MessageStatus.APPROVED, RecipientRules.normalizeSearchQuery("ᲜᲘᲜᲝ"))).hasSize(2);
    }

    @Test
    void keepsFullUnicodeMessageText() {
        UntoldMessage saved = save("ლუკა", UntoldMessage.MessageStatus.APPROVED);
        saved.setMessage("მიყვარხარ ❤️ — “quotes”, commas,\nnew lines");
        messageRepository.save(saved);

        assertThat(messageRepository.findById(saved.getId()).orElseThrow().getMessage())
                .isEqualTo("მიყვარხარ ❤️ — “quotes”, commas,\nnew lines");
    }

    @Test
    void storesOrdersWithGeorgianTextAndJsonProducts() {
        BoughtProduct product = new BoughtProduct();
        product.setProductId(1L);
        product.setQuantity(2);
        product.setAdditionalInfo("ზომა M");

        Order order = new Order();
        order.setName("ნინო");
        order.setCity("თბილისი");
        order.setAddress("რუსთაველის 1");
        order.setPhoneNumber("+995555000000");
        order.setBoughtProducts(List.of(product));
        Long id = orderRepository.save(order).getId();

        Order loaded = orderRepository.findById(id).orElseThrow();
        assertThat(loaded.getCity()).isEqualTo("თბილისი");
        assertThat(loaded.getBoughtProducts()).singleElement()
                .satisfies(p -> assertThat(p.getAdditionalInfo()).isEqualTo("ზომა M"));
    }

    private List<UntoldMessage> search(String query) {
        String pattern = "%" + RecipientRules.escapeLikeLiteral(RecipientRules.normalizeSearchQuery(query)) + "%";
        return messageRepository.getUntoldMessageByMessageStatus(UntoldMessage.MessageStatus.APPROVED, pattern,
                PageRequest.of(0, 100, Sort.by(Sort.Direction.DESC, "id"))).getContent();
    }

    private UntoldMessage save(String to, UntoldMessage.MessageStatus status) {
        return messageRepository.save(new UntoldMessage(null, RecipientRules.normalizeRecipient(to), "hi",
                System.currentTimeMillis(), 0, 0, status));
    }
}
