package dev.khukhuna.untoldthings.utils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * Private author links. Each new message gets a random token that only its author receives;
 * the database stores just its SHA-256. The token has 256 bits of entropy, so a plain (unsalted)
 * hash is enough: there is nothing to brute-force, and a leaked database reveals no usable link.
 */
public final class AuthorTokens {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern FORMAT = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    private AuthorTokens() {
    }

    /** 32 random bytes, base64url without padding (43 characters, safe in a URL fragment). */
    public static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    /** Constant-time check of a presented token against the stored hash. False for anything malformed. */
    public static boolean matches(String token, String storedHash) {
        if (token == null || storedHash == null || !FORMAT.matcher(token).matches()) {
            return false;
        }
        return MessageDigest.isEqual(
                hash(token).getBytes(StandardCharsets.US_ASCII),
                storedHash.getBytes(StandardCharsets.US_ASCII));
    }
}
