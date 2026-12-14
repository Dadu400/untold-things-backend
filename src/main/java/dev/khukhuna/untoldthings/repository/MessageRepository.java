package dev.khukhuna.untoldthings.repository;

import dev.khukhuna.untoldthings.entity.UntoldMessage;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface MessageRepository extends JpaRepository<UntoldMessage, Long> {

    @Query("""
            SELECT m FROM UntoldMessage m
            WHERE m.messageStatus = :messageStatus
            AND lower(replace(m.messageTo, '’', '''')) LIKE :pattern ESCAPE '!'
            """)
    Page<UntoldMessage> getUntoldMessageByMessageStatus(
            @Param("messageStatus") UntoldMessage.MessageStatus messageStatus,
            @Param("pattern") String pattern,
            Pageable pageable
    );

    @Query("""
            SELECT m FROM UntoldMessage m
            WHERE m.messageStatus = :messageStatus
            AND lower(replace(m.messageTo, '’', '''')) = :messageTo
            """)
    List<UntoldMessage> getFilteredUntoldMessage(
            @Param("messageStatus") UntoldMessage.MessageStatus messageStatus,
            @Param("messageTo") String messageTo
    );

    Optional<UntoldMessage> findByIdAndMessageStatus(Long id, UntoldMessage.MessageStatus messageStatus);
}
