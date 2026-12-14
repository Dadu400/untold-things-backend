package dev.khukhuna.untoldthings.utils;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class AuthorTokensTest {

    @Test
    void generatesUniqueUrlSafe256BitTokens() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String token = AuthorTokens.generate();
            assertThat(token).matches("^[A-Za-z0-9_-]{43}$");
            assertThat(seen.add(token)).isTrue();
        }
    }

    @Test
    void storesOnlyAHexSha256() {
        String token = AuthorTokens.generate();
        String hash = AuthorTokens.hash(token);
        assertThat(hash).matches("^[0-9a-f]{64}$").doesNotContain(token);
        assertThat(AuthorTokens.hash(token)).isEqualTo(hash);
        // known vector: sha256("abc")
        assertThat(AuthorTokens.hash("abc")).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void matchesOnlyTheRightWellFormedToken() {
        String token = AuthorTokens.generate();
        String hash = AuthorTokens.hash(token);
        assertThat(AuthorTokens.matches(token, hash)).isTrue();
        assertThat(AuthorTokens.matches(AuthorTokens.generate(), hash)).isFalse();
        assertThat(AuthorTokens.matches(hash, hash)).isFalse();          // presenting the hash is not enough
        assertThat(AuthorTokens.matches(token + "x", hash)).isFalse();
        assertThat(AuthorTokens.matches("", hash)).isFalse();
        assertThat(AuthorTokens.matches(null, hash)).isFalse();
        assertThat(AuthorTokens.matches(token, null)).isFalse();          // messages migrated without a token
    }
}
