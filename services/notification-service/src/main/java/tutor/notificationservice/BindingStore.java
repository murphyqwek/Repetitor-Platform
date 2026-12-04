package tutor.notificationservice;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class BindingStore {
    private final JdbcClient jdbc;

    BindingStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record Profile(Instant lastEmailRequestAt) {}
    record Contact(String email, Long chatId, boolean enabled, long revision) {}
    record Challenge(UUID id, UUID userId, Channel channel, String email, Instant expiresAt, String status) {}

    Profile lockProfile(UUID userId) {
        jdbc.sql("INSERT INTO notification_profile (user_id) VALUES (:id) ON CONFLICT DO NOTHING")
                .param("id", userId).update();
        return jdbc.sql("SELECT last_email_request_at FROM notification_profile WHERE user_id = :id FOR UPDATE")
                .param("id", userId).query((rs, row) -> new Profile(instant(rs, "last_email_request_at"))).single();
    }

    Optional<Profile> profile(UUID userId) {
        return jdbc.sql("SELECT last_email_request_at FROM notification_profile WHERE user_id = :id")
                .param("id", userId).query((rs, row) -> new Profile(instant(rs, "last_email_request_at"))).optional();
    }

    void setEmailRequestTime(UUID userId, Instant now) {
        jdbc.sql("UPDATE notification_profile SET last_email_request_at = :now WHERE user_id = :id")
                .param("now", timestamp(now)).param("id", userId).update();
    }

    Optional<Contact> contact(UUID userId, Channel channel) {
        return jdbc.sql("""
                SELECT email, telegram_chat_id, enabled, revision
                FROM notification_channel WHERE user_id = :id AND channel = :channel
                """).param("id", userId).param("channel", channel.name()).query(BindingStore::contact).optional();
    }

    Optional<Contact> insertContact(UUID userId, Channel channel, String email, String emailKey, Long chatId, Instant now) {
        return jdbc.sql("""
                INSERT INTO notification_channel
                (user_id, channel, email, email_key, telegram_chat_id, bound_at, enabled, revision, updated_at)
                VALUES (:user, :channel, :email, :emailKey, :chat, :now, true, 1, :now)
                ON CONFLICT DO NOTHING RETURNING email, telegram_chat_id, enabled, revision
                """).param("user", userId).param("channel", channel.name())
                .param("email", email, Types.VARCHAR).param("emailKey", emailKey, Types.VARCHAR)
                .param("chat", chatId, Types.BIGINT).param("now", timestamp(now))
                .query(BindingStore::contact).optional();
    }

    Contact setEnabled(UUID userId, Channel channel, boolean enabled, Instant now) {
        return jdbc.sql("""
                UPDATE notification_channel SET enabled = :enabled, revision = revision + 1, updated_at = :now
                WHERE user_id = :user AND channel = :channel
                RETURNING email, telegram_chat_id, enabled, revision
                """).param("user", userId).param("channel", channel.name()).param("enabled", enabled)
                .param("now", timestamp(now)).query(BindingStore::contact).single();
    }

    void skipChannelDeliveries(UUID userId, Channel channel, long revision, Instant now) {
        jdbc.sql("""
                UPDATE notification_delivery SET status = 'SKIPPED', updated_at = :now, error_code = 'CHANNEL_DISABLED'
                WHERE user_id = :user AND channel = :channel AND kind = 'EVENT'
                    AND channel_revision = :revision AND status IN ('PENDING', 'RETRY')
                """).param("user", userId).param("channel", channel.name()).param("revision", revision)
                .param("now", timestamp(now)).update();
    }

    Optional<Challenge> activeChallenge(UUID userId, Channel channel) {
        return jdbc.sql("""
                SELECT id, user_id, channel, pending_email, expires_at, status
                FROM binding_challenge WHERE user_id = :user AND channel = :channel AND status = 'ACTIVE'
                """).param("user", userId).param("channel", channel.name())
                .query(BindingStore::challenge).optional();
    }

    Optional<Challenge> challenge(Channel channel, byte[] digest) {
        return jdbc.sql("""
                SELECT id, user_id, channel, pending_email, expires_at, status
                FROM binding_challenge WHERE channel = :channel AND secret_digest = :digest
                """).param("channel", channel.name()).param("digest", digest)
                .query(BindingStore::challenge).optional();
    }

    Optional<Challenge> lockChallenge(UUID id) {
        return jdbc.sql("""
                SELECT id, user_id, channel, pending_email, expires_at, status
                FROM binding_challenge WHERE id = :id FOR UPDATE
                """).param("id", id).query(BindingStore::challenge).optional();
    }

    boolean insertChallenge(UUID id, UUID userId, Channel channel, byte[] digest, String email,
                            Instant now, Instant expiresAt) {
        return jdbc.sql("""
                INSERT INTO binding_challenge
                (id, user_id, channel, secret_digest, pending_email, created_at, expires_at, status)
                VALUES (:id, :user, :channel, :digest, :email, :now, :expires, 'ACTIVE')
                ON CONFLICT (channel, secret_digest) DO NOTHING
                """).param("id", id).param("user", userId).param("channel", channel.name()).param("digest", digest)
                .param("email", email, Types.VARCHAR).param("now", timestamp(now))
                .param("expires", timestamp(expiresAt)).update() == 1;
    }

    void finishChallenge(UUID id, String status, Instant now) {
        jdbc.sql("""
                UPDATE binding_challenge SET status = :status,
                    consumed_at = CASE WHEN :status = 'CONSUMED' THEN :now ELSE NULL END
                WHERE id = :id AND status = 'ACTIVE'
                """).param("id", id).param("status", status).param("now", timestamp(now)).update();
    }

    void enqueueConfirmation(UUID deliveryId, UUID challengeId, UUID userId, byte[] token, Instant now, Instant expiresAt) {
        jdbc.sql("""
                INSERT INTO notification_delivery
                (id, kind, user_id, channel, challenge_id, encrypted_token, status, available_at, expires_at, updated_at)
                VALUES (:id, 'EMAIL_BINDING', :user, 'EMAIL', :challenge, :token, 'PENDING', :now, :expires, :now)
                """).param("id", deliveryId).param("user", userId).param("challenge", challengeId)
                .param("token", token).param("now", timestamp(now)).param("expires", timestamp(expiresAt)).update();
    }

    void skipQueuedConfirmation(UUID challengeId, String reason, Instant now) {
        jdbc.sql("""
                UPDATE notification_delivery SET status = 'SKIPPED', encrypted_token = NULL,
                    updated_at = :now, error_code = :reason
                WHERE challenge_id = :id AND status IN ('PENDING', 'RETRY')
                """).param("id", challengeId).param("reason", reason).param("now", timestamp(now)).update();
    }

    private static Contact contact(ResultSet rs, int row) throws SQLException {
        return new Contact(rs.getString("email"), rs.getObject("telegram_chat_id", Long.class),
                rs.getBoolean("enabled"), rs.getLong("revision"));
    }

    private static Challenge challenge(ResultSet rs, int row) throws SQLException {
        return new Challenge(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                Channel.valueOf(rs.getString("channel")), rs.getString("pending_email"),
                instant(rs, "expires_at"), rs.getString("status"));
    }

    private static OffsetDateTime timestamp(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
