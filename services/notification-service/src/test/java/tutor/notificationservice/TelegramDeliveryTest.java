package tutor.notificationservice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Clock;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class TelegramDeliveryTest {
    private static final String BASE_URL = "http://notification-telegram-bot:8000";
    private static final String SEND_URL = BASE_URL + "/internal/v1/telegram/messages";
    private static final String DELIVERY_KEY = key((byte) 9);
    private static final UUID DELIVERY_ID = UUID.fromString("824a9e3f-82b5-48be-8f77-720a92836b94");

    private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
    private final MockRestServiceServer bot = MockRestServiceServer.bindTo(builder).build();
    private final TelegramDelivery delivery = new TelegramDelivery(settings(), Clock.systemUTC(), builder.build());

    @Test
    void sendsOnlyDeliveryFieldsAndAScopedServiceToken() {
        var key = BindingSecrets.key(DELIVERY_KEY, "test key", "HmacSHA256");
        var jwtDecoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        bot.expect(requestTo(SEND_URL)).andExpect(method(HttpMethod.POST)).andExpect(content().json("""
                {"deliveryId":"824a9e3f-82b5-48be-8f77-720a92836b94","chatId":123,"text":"Test message"}
                """)).andExpect(request -> {
                    var auth = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
                    var jwt = jwtDecoder.decode(auth.substring("Bearer ".length()));
                    assertEquals("rp-notification", jwt.getClaimAsString("iss"));
                    assertEquals("notification-service", jwt.getSubject());
                    assertEquals(List.of("notification-telegram-bot"), jwt.getAudience());
                    assertEquals(List.of("telegram:send"), jwt.getClaimAsStringList("scope"));
                    assertEquals(60, jwt.getExpiresAt().getEpochSecond() - jwt.getIssuedAt().getEpochSecond());
                })
                .andRespond(withSuccess("{\"providerMessageId\":\"123\"}", MediaType.APPLICATION_JSON));
        assertEquals(new TelegramDelivery.Result(TelegramDelivery.Outcome.ACCEPTED, "123", null, null),
                delivery.send(DELIVERY_ID, 123, "Test message"));
        bot.verify();
    }

    @Test
    void distinguishesDefinitiveRejectionFromAnUnknownOutcomeWithoutRetrying() {
        bot.expect(requestTo(SEND_URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, "17").contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"TELEGRAM_RATE_LIMIT\"}"));
        bot.expect(requestTo(SEND_URL)).andRespond(withException(new ConnectException()));
        bot.expect(requestTo(SEND_URL)).andRespond(withException(new SocketTimeoutException()));
        bot.expect(requestTo(SEND_URL)).andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .contentType(MediaType.APPLICATION_JSON).body("{\"code\":\"TELEGRAM_RECIPIENT_UNAVAILABLE\"}"));
        bot.expect(requestTo(SEND_URL)).andRespond(withSuccess("{\"providerMessageId\":\"124\"}", MediaType.APPLICATION_JSON));

        assertEquals(new TelegramDelivery.Result(TelegramDelivery.Outcome.RETRY, null, "TELEGRAM_RATE_LIMIT", 17L),
                delivery.send(DELIVERY_ID, 123, "Test message"));
        assertEquals(TelegramDelivery.Outcome.RETRY, delivery.send(UUID.randomUUID(), 123, "Test message").outcome());
        assertEquals(TelegramDelivery.Outcome.UNKNOWN, delivery.send(UUID.randomUUID(), 123, "Test message").outcome());
        assertEquals(TelegramDelivery.Outcome.FAILED, delivery.send(UUID.randomUUID(), 123, "Test message").outcome());
        assertEquals(TelegramDelivery.Outcome.ACCEPTED, delivery.send(UUID.randomUUID(), 123, "Test message").outcome());
        bot.verify();
    }

    private static NotificationSettings settings() {
        return new NotificationSettings("rp-identity", null, "http://localhost", "", key((byte) 8), "", "",
                NotificationSettings.ProviderMode.DISABLED, NotificationSettings.ProviderMode.BOT, "ExampleBot",
                URI.create(BASE_URL), DELIVERY_KEY);
    }

    private static String key(byte value) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, value);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
