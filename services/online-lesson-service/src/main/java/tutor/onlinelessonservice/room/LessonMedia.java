package tutor.onlinelessonservice.room;

import java.io.IOException;
import java.time.Instant;
import java.util.Date;
import io.livekit.server.AccessToken;
import io.livekit.server.CanPublish;
import io.livekit.server.CanPublishData;
import io.livekit.server.CanSubscribe;
import io.livekit.server.RoomJoin;
import io.livekit.server.RoomName;
import io.livekit.server.RoomServiceClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class LessonMedia {
    record Grant(String url, String token, Instant expiresAt) {}

    private final RoomServiceClient provider;
    private final String url;
    private final String key;
    private final String secret;

    LessonMedia(@Value("${LIVEKIT_URL:}") String internalUrl, @Value("${LIVEKIT_PUBLIC_URL:}") String publicUrl,
                @Value("${LIVEKIT_API_KEY:}") String key, @Value("${LIVEKIT_API_SECRET:}") String secret) {
        this.url = publicUrl;
        this.key = key;
        this.secret = secret;
        provider = internalUrl.isBlank() || publicUrl.isBlank() || key.isBlank() || secret.isBlank()
                ? null : RoomServiceClient.create(internalUrl, key, secret, false,
                        client -> client.callTimeout(java.time.Duration.ofSeconds(4)));
    }

    boolean configured() { return provider != null; }

    Grant grant(String room, LessonAccess.Context user) {
        if (!configured()) throw unavailable();
        try {
            var result = provider.createRoom(room, 21600, 10).execute();
            if (!result.isSuccessful()) throw unavailable();
        } catch (IOException exception) {
            throw unavailable();
        }
        var expiresAt = Instant.now().plusSeconds(60);
        var token = new AccessToken(key, secret);
        token.setIdentity(user.actorId().toString());
        token.setName(user.displayName());
        token.setExpiration(Date.from(expiresAt));
        token.addGrants(new RoomJoin(true), new RoomName(room), new CanPublish(true),
                new CanSubscribe(true), new CanPublishData(false));
        return new Grant(url, token.toJwt(), expiresAt);
    }

    boolean close(String room) {
        if (!configured()) return false;
        try {
            var result = provider.deleteRoom(room).execute();
            return result.isSuccessful() || result.code() == 404;
        } catch (IOException exception) {
            return false;
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Видеозвонок недоступен. Если у курса есть ссылка на Телемост, можно продолжить с ней.");
    }
}
