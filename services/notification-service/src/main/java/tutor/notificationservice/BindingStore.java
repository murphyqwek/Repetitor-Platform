package tutor.notificationservice;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
class BindingStore {
    private final NotificationProfileRepository profiles;
    private final NotificationChannelRepository channels;
    private final BindingChallengeRepository challenges;
    private final EmailConfirmationRepository confirmations;
    private final EventDeliveryRepository deliveries;

    BindingStore(NotificationProfileRepository profiles, NotificationChannelRepository channels,
                 BindingChallengeRepository challenges, EmailConfirmationRepository confirmations,
                 EventDeliveryRepository deliveries) {
        this.profiles = profiles;
        this.channels = channels;
        this.challenges = challenges;
        this.confirmations = confirmations;
        this.deliveries = deliveries;
    }

    record Profile(Instant lastEmailRequestAt) {}
    record Contact(String email, Long chatId, boolean enabled, long revision) {}
    record Challenge(UUID id, UUID userId, Channel channel, String email, Instant expiresAt, String status) {}

    Profile lockProfile(UUID userId) {
        profiles.ensureExists(userId);
        return new Profile(profiles.findByUserId(userId).orElseThrow().lastEmailRequestAt);
    }

    Optional<Profile> profile(UUID userId) {
        return profiles.findById(userId).map(row -> new Profile(row.lastEmailRequestAt));
    }

    void setEmailRequestTime(UUID userId, Instant now) {
        profiles.findById(userId).orElseThrow().lastEmailRequestAt = now;
    }

    Optional<Contact> contact(UUID userId, Channel channel) {
        return channels.findById(new NotificationChannel.Key(userId, channel)).map(BindingStore::contact);
    }

    Optional<Contact> insertContact(UUID userId, Channel channel, String email, String emailKey, Long chatId, Instant now) {
        if (channels.insert(userId, channel.name(), email, emailKey, chatId, now) == 0) return Optional.empty();
        return contact(userId, channel);
    }

    void setEnabled(UUID userId, Channel channel, boolean enabled, Instant now) {
        var row = channels.findById(new NotificationChannel.Key(userId, channel)).orElseThrow();
        row.enabled = enabled;
        row.revision++;
        row.updatedAt = now;
    }

    void skipChannelDeliveries(UUID userId, Channel channel, long revision, Instant now) {
        deliveries.skipChannel(userId, channel.name(), revision, now);
    }

    Optional<Challenge> activeChallenge(UUID userId, Channel channel) {
        return challenges.findByUserIdAndChannelAndStatus(userId, channel, "ACTIVE").map(BindingStore::challenge);
    }

    Optional<Challenge> challenge(Channel channel, byte[] digest) {
        return challenges.findByChannelAndSecretDigest(channel, digest).map(BindingStore::challenge);
    }

    Optional<Challenge> lockChallenge(UUID id) {
        return challenges.lockById(id).map(BindingStore::challenge);
    }

    boolean insertChallenge(UUID id, UUID userId, Channel channel, byte[] digest, String email,
                            Instant now, Instant expiresAt) {
        return challenges.insert(id, userId, channel.name(), digest, email, now, expiresAt) == 1;
    }

    void finishChallenge(UUID id, String status, Instant now) {
        challenges.finish(id, status, "CONSUMED".equals(status) ? now : null);
    }

    void enqueueConfirmation(UUID deliveryId, UUID challengeId, UUID userId, byte[] token, Instant now, Instant expiresAt) {
        confirmations.enqueue(deliveryId, challengeId, userId, token, now, expiresAt);
    }

    void skipQueuedConfirmation(UUID challengeId, String reason, Instant now) {
        confirmations.skip(challengeId, reason, now);
    }

    private static Contact contact(NotificationChannel row) {
        return new Contact(row.email, row.telegramChatId, row.enabled, row.revision);
    }

    private static Challenge challenge(BindingChallenge row) {
        return new Challenge(row.id, row.userId, row.channel, row.pendingEmail, row.expiresAt, row.status);
    }
}
