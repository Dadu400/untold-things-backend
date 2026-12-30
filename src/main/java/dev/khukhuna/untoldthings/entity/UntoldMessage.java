package dev.khukhuna.untoldthings.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import org.hibernate.annotations.Nationalized;

@Entity
public class UntoldMessage {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Nationalized
    private String messageTo;
    @Nationalized
    private String message;
    private Long timestamp;
    private Integer likes;
    private Integer shares;
    private MessageStatus messageStatus;
    /** SHA-256 of the author's private link token. Never serialized: see AuthorTokens. */
    @JsonIgnore
    @Column(name = "author_token_hash", length = 64)
    private String authorTokenHash;
    /**
     * Moderator's New Year Edition choice; null means automatic. Read-only here: it is set in the
     * database, and a like saved at the same moment must not write an old value back.
     */
    @Column(name = "new_year_edition", insertable = false, updatable = false)
    private Boolean newYearEdition;

    public enum MessageStatus {
        PENDING,
        APPROVED,
        REJECTED
    }

    public UntoldMessage(Long id, String messageTo, String message, Long timestamp, Integer likes, Integer shares, MessageStatus messageStatus) {
        this.id = id;
        this.messageTo = messageTo;
        this.message = message;
        this.timestamp = timestamp;
        this.likes = likes;
        this.shares = shares;
        this.messageStatus = messageStatus;
    }

    public UntoldMessage() {

    }

    public Long getId() {
        return this.id;
    }

    public void setId(Long getId) {
        this.id = getId;
    }

    public String getMessageTo() {
        return this.messageTo;
    }

    public void setMessageTo(String messageTo) {
        this.messageTo = messageTo;
    }

    public String getMessage() {
        return this.message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public Long getTimestamp() {
        return this.timestamp;
    }

    public void setTimestamp(Long timestamp) {
        this.timestamp = timestamp;
    }

    public Integer getLikes() {
        return this.likes;
    }

    public void setLikes(Integer likes) {
        this.likes = likes;
    }

    public Integer getShares() {
        return this.shares;
    }

    public void setShares(Integer shares) {
        this.shares = shares;
    }

    public MessageStatus getMessageStatus() {
        return this.messageStatus;
    }

    public void setMessageStatus(MessageStatus messageStatus) {
        this.messageStatus = messageStatus;
    }

    public Boolean getNewYearEdition() {
        return this.newYearEdition;
    }

    public String getAuthorTokenHash() {
        return this.authorTokenHash;
    }

    public void setAuthorTokenHash(String authorTokenHash) {
        this.authorTokenHash = authorTokenHash;
    }
}
