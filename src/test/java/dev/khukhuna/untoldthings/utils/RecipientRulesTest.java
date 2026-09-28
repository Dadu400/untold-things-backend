package dev.khukhuna.untoldthings.utils;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RecipientRulesTest {
    private static String normalizeAndValidate(String raw) {
        String normalized = RecipientRules.normalizeRecipient(raw);
        RecipientRules.validateForNewMessage(normalized);
        return normalized;
    }

    @Test
    void acceptsSupportedRecipients() {
        assertThatCode(() -> normalizeAndValidate("დედა")).doesNotThrowAnyException();
        assertThatCode(() -> normalizeAndValidate("ჩემს ყოფილს")).doesNotThrowAnyException();
        assertThatCode(() -> normalizeAndValidate("Nini")).doesNotThrowAnyException();
        assertThatCode(() -> normalizeAndValidate("José")).doesNotThrowAnyException();
        assertThatCode(() -> normalizeAndValidate("Zoë")).doesNotThrowAnyException();
        assertThatCode(() -> normalizeAndValidate("Ana-Maria")).doesNotThrowAnyException();
        assertThatCode(() -> normalizeAndValidate("O'Connor")).doesNotThrowAnyException();
        assertThatCode(() -> normalizeAndValidate("მეგობარი 2")).doesNotThrowAnyException();
        assertThatCode(() -> normalizeAndValidate("ნინი Nini")).doesNotThrowAnyException();
        assertThatCode(() -> normalizeAndValidate("Ñandú")).doesNotThrowAnyException();
    }

    @Test
    void rejectsUnsupportedRecipients() {
        assertThatThrownBy(() -> normalizeAndValidate("დედა ❤️")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> normalizeAndValidate("ნინი✨")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> normalizeAndValidate("შენ :)")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> normalizeAndValidate("❤️")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> normalizeAndValidate("#!")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> normalizeAndValidate("ანა_მარია")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> normalizeAndValidate("Анна")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void normalizesWhitespaceAndNfc() {
        assertThat(normalizeAndValidate("  ჩემს   ყოფილს  ")).isEqualTo("ჩემს ყოფილს");
        assertThat(normalizeAndValidate("Ana\u00A0\t Maria")).isEqualTo("Ana Maria");
        assertThat(normalizeAndValidate("Jose\u0301")).isEqualTo("José");
        assertThat(RecipientRules.normalizeRecipient("O’Connor")).isEqualTo("O’Connor");
    }

    @Test
    void requiresContentAndEnforcesGraphemeLimit() {
        assertThatThrownBy(() -> normalizeAndValidate("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> normalizeAndValidate("  \t ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> normalizeAndValidate("' ’ -")).isInstanceOf(IllegalArgumentException.class);

        assertThatCode(() -> normalizeAndValidate("ა".repeat(24))).doesNotThrowAnyException();
        assertThatThrownBy(() -> normalizeAndValidate("ა".repeat(25))).isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> normalizeAndValidate("e\u0301".repeat(24))).doesNotThrowAnyException();
    }

    @Test
    void normalizesSearchAndEscapesLikeLiterals() {
        assertThat(RecipientRules.normalizeSearchQuery("  NINI  ")).isEqualTo("nini");
        assertThat(RecipientRules.normalizeSearchQuery("O’Connor")).isEqualTo("o'connor");
        assertThat(RecipientRules.normalizeSearchQuery("დედა ❤️")).isEqualTo("დედა");
        assertThat(RecipientRules.normalizeSearchQuery("❤️")).isEqualTo("❤️");
        assertThat(RecipientRules.escapeLikeLiteral("100%_x[y]!")).isEqualTo("100!%!_x![y]!!");
    }
}
