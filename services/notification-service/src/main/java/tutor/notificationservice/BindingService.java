package tutor.notificationservice;

import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class BindingService {
    private static final Duration TTL = Duration.ofHours(2);
    private static final Duration EMAIL_COOLDOWN = Duration.ofMinutes(5);
    private final BindingStore store;
    private final BindingSecrets secrets;
    private final NotificationSettings settings;
    private final Clock clock;
    private final Validator validator;

    BindingService(BindingStore store, BindingSecrets secrets, NotificationSettings settings, Clock clock,
                   Validator validator) {
        this.store = store;
        this.secrets = secrets;
        this.settings = settings;
        this.clock = clock;
        this.validator = validator;
    }

    record EmailAddress(@Email String value) {}
    record EmailState(String bindingStatus, boolean enabled, String maskedEmail, Instant expiresAt, Instant nextRequestAt) {}
    record TelegramState(String bindingStatus, boolean enabled, Instant expiresAt, String botUrl) {}
    record Channels(EmailState email, TelegramState telegram) {}
    record EmailBinding(String status, Instant expiresAt, Instant nextRequestAt, String maskedEmail) {}
    record TelegramBinding(String code, Instant expiresAt, String botUrl) {}
    record Proof(UUID challengeId, UUID userId, Channel channel) {}
    private record Issued(UUID challengeId, String secret, Instant expiresAt) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Channels channels(UUID userId) {
        Instant now = now();
        Instant lastRequest = store.profile(userId).map(BindingStore.Profile::lastEmailRequestAt).orElse(null);
        return new Channels(emailState(userId, lastRequest, now), telegramState(userId, now));
    }

    @Transactional
    public EmailBinding requestEmail(UUID userId, String address) {
        String email = normalizeAddress(address);
        var profile = store.lockProfile(userId);
        requireUnbound(userId, Channel.EMAIL);
        requireAvailable(Channel.EMAIL);
        Instant now = now();
        Instant nextRequest = nextRequest(profile.lastEmailRequestAt(), now);
        if (nextRequest != null) {
            long seconds = ChronoUnit.SECONDS.between(now, nextRequest);
            if (now.plusSeconds(seconds).isBefore(nextRequest)) {
                seconds++;
            }
            throw new NotificationProblem(HttpStatus.TOO_MANY_REQUESTS, "EMAIL_BINDING_COOLDOWN", nextRequest, seconds);
        }
        Issued issued = replaceChallenge(userId, Channel.EMAIL, email, now);
        var deliveryId = UUID.randomUUID();
        store.enqueueConfirmation(deliveryId, issued.challengeId(), userId,
                secrets.encryptForDelivery(deliveryId, issued.secret()), now, issued.expiresAt());
        store.setEmailRequestTime(userId, now);
        return new EmailBinding("PENDING", issued.expiresAt(), now.plus(EMAIL_COOLDOWN), mask(email));
    }

    @Transactional
    public TelegramBinding requestTelegram(UUID userId) {
        store.lockProfile(userId);
        requireUnbound(userId, Channel.TELEGRAM);
        requireAvailable(Channel.TELEGRAM);
        Issued issued = replaceChallenge(userId, Channel.TELEGRAM, null, now());
        return new TelegramBinding(issued.secret(), issued.expiresAt(), settings.botUrl());
    }

    Proof findProof(Channel channel, String secret) {
        var challenge = store.challenge(channel, secrets.digest(channel, secret))
                .filter(row -> usable(row, now())).orElseThrow(NotificationProblem::invalidBinding);
        return new Proof(challenge.id(), challenge.userId(), channel);
    }

    @Transactional
    public void confirm(Proof proof, Long chatId) {
        store.lockProfile(proof.userId());
        Instant now = now();
        var challenge = store.lockChallenge(proof.challengeId())
                .filter(row -> row.userId().equals(proof.userId()) && row.channel() == proof.channel())
                .filter(row -> usable(row, now)).orElseThrow(NotificationProblem::invalidBinding);
        if ("CONSUMED".equals(challenge.status())) {
            var contact = store.contact(challenge.userId(), challenge.channel());
            if (contact.isPresent() && Objects.equals(chatId, contact.get().chatId())) {
                return;
            }
            throw NotificationProblem.invalidBinding();
        }
        String email = challenge.email();
        store.insertContact(challenge.userId(), challenge.channel(), email,
                email == null ? null : email.toLowerCase(Locale.ROOT), chatId, now)
                .orElseThrow(() -> new NotificationProblem(HttpStatus.CONFLICT, "CONTACT_ALREADY_USED"));
        store.finishChallenge(challenge.id(), "CONSUMED", now);
        if (challenge.channel() == Channel.EMAIL) {
            store.skipQueuedConfirmation(challenge.id(), "BINDING_CONFIRMED", now);
        }
    }

    @Transactional
    public Object setEnabled(UUID userId, Channel channel, boolean enabled) {
        store.lockProfile(userId);
        var current = store.contact(userId, channel)
                .orElseThrow(() -> new NotificationProblem(HttpStatus.CONFLICT, "CHANNEL_NOT_BOUND"));
        Instant now = now();
        if (current.enabled() != enabled) {
            store.setEnabled(userId, channel, enabled, now);
            if (!enabled) {
                store.skipChannelDeliveries(userId, channel, current.revision(), now);
            }
        }
        if (channel == Channel.EMAIL) {
            return new EmailState("BOUND", enabled, mask(current.email()), null, null);
        }
        return new TelegramState("BOUND", enabled, null, settings.botUrl());
    }

    private Issued replaceChallenge(UUID userId, Channel channel, String email, Instant now) {
        store.activeChallenge(userId, channel).ifPresent(old -> {
            String status = old.expiresAt().isAfter(now) ? "SUPERSEDED" : "EXPIRED";
            store.finishChallenge(old.id(), status, now);
            if (channel == Channel.EMAIL) {
                store.skipQueuedConfirmation(old.id(), status, now);
            }
        });
        Instant expires = now.plus(TTL);
        UUID id = UUID.randomUUID();
        for (int attempt = 0; attempt < 5; attempt++) {
            String secret = secrets.issue(channel);
            if (store.insertChallenge(id, userId, channel, secrets.digest(channel, secret), email, now, expires)) {
                return new Issued(id, secret, expires);
            }
        }
        throw NotificationProblem.unavailable();
    }

    private EmailState emailState(UUID userId, Instant lastRequest, Instant now) {
        var contact = store.contact(userId, Channel.EMAIL);
        Instant nextRequest = nextRequest(lastRequest, now);
        if (contact.isPresent()) {
            return new EmailState("BOUND", contact.get().enabled(), mask(contact.get().email()), null, null);
        }
        return store.activeChallenge(userId, Channel.EMAIL).filter(row -> row.expiresAt().isAfter(now))
                .map(row -> new EmailState("PENDING", false, mask(row.email()), row.expiresAt(), nextRequest))
                .orElseGet(() -> new EmailState("UNBOUND", false, null, null, nextRequest));
    }

    private TelegramState telegramState(UUID userId, Instant now) {
        var contact = store.contact(userId, Channel.TELEGRAM);
        if (contact.isPresent()) {
            return new TelegramState("BOUND", contact.get().enabled(), null, settings.botUrl());
        }
        return store.activeChallenge(userId, Channel.TELEGRAM).filter(row -> row.expiresAt().isAfter(now))
                .map(row -> new TelegramState("PENDING", false, row.expiresAt(), settings.botUrl()))
                .orElseGet(() -> new TelegramState("UNBOUND", false, null, settings.botUrl()));
    }

    private void requireAvailable(Channel channel) {
        var mode = channel == Channel.EMAIL ? settings.emailProvider() : settings.telegramProvider();
        if (mode == NotificationSettings.ProviderMode.DISABLED) {
            throw NotificationProblem.unavailable();
        }
    }

    private void requireUnbound(UUID userId, Channel channel) {
        if (store.contact(userId, channel).isPresent()) {
            throw new NotificationProblem(HttpStatus.CONFLICT, "CHANNEL_ALREADY_BOUND");
        }
    }

    private String normalizeAddress(String address) {
        String email = address.strip();
        int at = email.lastIndexOf('@');
        if (at < 1 || email.length() > 254 || !validator.validate(new EmailAddress(email)).isEmpty()) {
            throw NotificationProblem.invalid();
        }
        return email.substring(0, at + 1) + email.substring(at + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean usable(BindingStore.Challenge row, Instant now) {
        return row.expiresAt().isAfter(now) && ("ACTIVE".equals(row.status()) || "CONSUMED".equals(row.status()));
    }

    private static Instant nextRequest(Instant previous, Instant now) {
        if (previous == null) {
            return null;
        }
        Instant next = previous.plus(EMAIL_COOLDOWN);
        return next.isAfter(now) ? next : null;
    }

    private static String mask(String email) {
        int first = email.offsetByCodePoints(0, 1);
        return email.substring(0, first) + "***" + email.substring(email.lastIndexOf('@'));
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
