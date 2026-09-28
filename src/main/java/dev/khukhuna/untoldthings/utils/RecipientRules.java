package dev.khukhuna.untoldthings.utils;

import java.text.BreakIterator;
import java.text.Normalizer;
import java.util.Locale;

public final class RecipientRules {
    public static final int MAX_RECIPIENT_GRAPHEMES = 24;
    public static final char LIKE_ESCAPE = '!';

    private RecipientRules() {
    }

    public static String normalizeRecipient(String value) {
        if (value == null) {
            return null;
        }
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFC);
        StringBuilder builder = new StringBuilder(normalized.length());
        boolean previousWasWhitespace = false;
        for (int offset = 0; offset < normalized.length(); ) {
            int codePoint = normalized.codePointAt(offset);
            if (isSupportedWhitespace(codePoint)) {
                if (!previousWasWhitespace) {
                    builder.append(' ');
                    previousWasWhitespace = true;
                }
            } else {
                builder.appendCodePoint(codePoint);
                previousWasWhitespace = false;
            }
            offset += Character.charCount(codePoint);
        }
        return trimNormalSpaces(builder.toString());
    }

    public static void validateForNewMessage(String normalizedRecipient) {
        if (normalizedRecipient == null || normalizedRecipient.isEmpty()) {
            throw new IllegalArgumentException("Recipient is required");
        }
        boolean hasLetterOrDigit = false;
        for (int offset = 0; offset < normalizedRecipient.length(); ) {
            int codePoint = normalizedRecipient.codePointAt(offset);
            if (!isAllowedRecipientCodePoint(codePoint)) {
                throw new IllegalArgumentException("Recipient contains unsupported characters");
            }
            if (isAllowedLetter(codePoint) || isAsciiDigit(codePoint)) {
                hasLetterOrDigit = true;
            }
            offset += Character.charCount(codePoint);
        }
        if (!hasLetterOrDigit) {
            throw new IllegalArgumentException("Recipient must contain at least one letter or digit");
        }
        if (countGraphemes(normalizedRecipient) > MAX_RECIPIENT_GRAPHEMES) {
            throw new IllegalArgumentException("Recipient is too long");
        }
    }

    public static String normalizeSearchQuery(String value) {
        String base = normalizeRecipient(value);
        if (base == null) {
            return "";
        }
        base = base.toLowerCase(Locale.ROOT).replace('\u2019', '\'');
        String withoutEdgeDecoration = trimEdgeDecoration(base);
        return withoutEdgeDecoration.isEmpty() ? base : withoutEdgeDecoration;
    }

    public static String normalizeStoredRecipientForSearch(String value) {
        String normalized = normalizeRecipient(value);
        if (normalized == null) {
            return "";
        }
        return normalized.toLowerCase(Locale.ROOT).replace('\u2019', '\'');
    }

    public static String escapeLikeLiteral(String value) {
        StringBuilder builder = new StringBuilder(value.length());
        for (int offset = 0; offset < value.length(); ) {
            int codePoint = value.codePointAt(offset);
            if (codePoint == LIKE_ESCAPE || codePoint == '%' || codePoint == '_' || codePoint == '[') {
                builder.append(LIKE_ESCAPE);
            }
            builder.appendCodePoint(codePoint);
            offset += Character.charCount(codePoint);
        }
        return builder.toString();
    }

    public static int countGraphemes(String value) {
        BreakIterator iterator = BreakIterator.getCharacterInstance(Locale.ROOT);
        iterator.setText(value);
        int count = 0;
        int boundary = iterator.first();
        while (boundary != BreakIterator.DONE) {
            boundary = iterator.next();
            if (boundary != BreakIterator.DONE) {
                count++;
            }
        }
        return count;
    }

    private static boolean isAllowedRecipientCodePoint(int codePoint) {
        return isAllowedLetter(codePoint)
                || isAsciiDigit(codePoint)
                || codePoint == ' '
                || codePoint == '-'
                || codePoint == '\''
                || codePoint == '\u2019';
    }

    private static boolean isAllowedLetter(int codePoint) {
        if (!Character.isLetter(codePoint)) {
            return false;
        }
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.GEORGIAN || script == Character.UnicodeScript.LATIN;
    }

    private static boolean isAsciiDigit(int codePoint) {
        return codePoint >= '0' && codePoint <= '9';
    }

    private static boolean isSupportedWhitespace(int codePoint) {
        return codePoint == '\t'
                || codePoint == '\n'
                || codePoint == '\u000B'
                || codePoint == '\f'
                || codePoint == '\r'
                || codePoint == ' '
                || codePoint == '\u0085'
                || codePoint == '\u00A0'
                || codePoint == '\u1680'
                || (codePoint >= '\u2000' && codePoint <= '\u200A')
                || codePoint == '\u2028'
                || codePoint == '\u2029'
                || codePoint == '\u202F'
                || codePoint == '\u205F'
                || codePoint == '\u3000'
                || codePoint == '\uFEFF';
    }

    private static String trimNormalSpaces(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && value.charAt(start) == ' ') {
            start++;
        }
        while (end > start && value.charAt(end - 1) == ' ') {
            end--;
        }
        return value.substring(start, end);
    }

    private static String trimEdgeDecoration(String value) {
        int start = 0;
        int end = value.length();
        while (start < end) {
            int codePoint = value.codePointAt(start);
            if (!isEdgeDecoration(codePoint)) {
                break;
            }
            start += Character.charCount(codePoint);
        }
        while (end > start) {
            int codePoint = value.codePointBefore(end);
            if (!isEdgeDecoration(codePoint)) {
                break;
            }
            end -= Character.charCount(codePoint);
        }
        return value.substring(start, end);
    }

    private static boolean isEdgeDecoration(int codePoint) {
        int type = Character.getType(codePoint);
        return codePoint == ' '
                || type == Character.OTHER_SYMBOL
                || type == Character.MODIFIER_SYMBOL
                || type == Character.ENCLOSING_MARK
                || type == Character.FORMAT
                || codePoint == '\uFE0E'
                || codePoint == '\uFE0F';
    }
}
