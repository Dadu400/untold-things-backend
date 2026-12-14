package dev.khukhuna.untoldthings.dto;

/**
 * Returned once, to the author only. {@code authorToken} is the secret part of the private link;
 * it is not stored anywhere in clear text.
 */
public class AddMessageResponse {
    private Long id;
    private String authorToken;

    public AddMessageResponse(Long id, String authorToken) {
        this.id = id;
        this.authorToken = authorToken;
    }

    public Long getMessageId() {
        return this.id;
    }

    public void setMessageId(Long id) {
        this.id = id;
    }

    public String getAuthorToken() {
        return this.authorToken;
    }

    public void setAuthorToken(String authorToken) {
        this.authorToken = authorToken;
    }
}
