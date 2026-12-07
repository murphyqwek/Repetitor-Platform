package tutor.notificationservice;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class EmailDeliveryTest {
    private static final String SEND_URL = EmailDelivery.BASE_URL + "/v3/smtp/email";
    private static final String LINK = "https://tutor.example.org/notifications/email/confirm#token=test-token";
    private final EmailSettings settings = new EmailSettings(URI.create("https://tutor.example.org/"),
            "brevo-test-key", "notify@example.org", "Repetitor Platform");
    private final RestClient.Builder builder = RestClient.builder().baseUrl(EmailDelivery.BASE_URL);
    private final MockRestServiceServer brevo = MockRestServiceServer.bindTo(builder).build();
    private final EmailDelivery delivery = new EmailDelivery(NotificationSettings.ProviderMode.BREVO,
            settings, Clock.systemUTC(), builder.build());
    private final EmailTemplates.Message message = EmailTemplates.confirmation(settings, "student@example.org", "test-token");

    @Test
    void sendsTextAndHtmlThroughTheTransactionalApi() {
        brevo.expect(requestTo(SEND_URL)).andExpect(method(HttpMethod.POST)).andExpect(header("api-key", "brevo-test-key"))
                .andExpect(jsonPath("$.sender.email").value("notify@example.org"))
                .andExpect(jsonPath("$.to[0].email").value("student@example.org"))
                .andExpect(jsonPath("$.textContent").value(containsString(LINK)))
                .andExpect(jsonPath("$.htmlContent").value(containsString("href=\"" + LINK + "\"")))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"messageId\":\"<test@brevo.example>\"}"));

        assertEquals(new EmailDelivery.Result(EmailDelivery.Outcome.ACCEPTED, "<test@brevo.example>", null, null), send());
        brevo.verify();
    }

    @Test
    void rateLimitsAndConfirmedQuotaRefusalCanBeRetried() {
        brevo.expect(requestTo(SEND_URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, "20").header("x-sib-ratelimit-reset", "40"));
        brevo.expect(requestTo(SEND_URL)).andRespond(withStatus(HttpStatus.PAYMENT_REQUIRED));
        assertEquals(new EmailDelivery.Result(EmailDelivery.Outcome.RETRY, null, "BREVO_RATE_LIMIT", Duration.ofSeconds(40)),
                send());
        assertEquals(new EmailDelivery.Result(EmailDelivery.Outcome.RETRY, null, "BREVO_QUOTA_EXCEEDED", Duration.ofMinutes(15)),
                send());
        brevo.verify();
    }

    @Test
    void distinguishesFailureBeforeSendingFromALostResponseAndAccepts201WithoutAnId() {
        brevo.expect(requestTo(SEND_URL)).andRespond(withException(new ConnectException()));
        brevo.expect(requestTo(SEND_URL)).andRespond(withException(new SocketTimeoutException()));
        brevo.expect(requestTo(SEND_URL)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        brevo.expect(requestTo(SEND_URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        brevo.expect(requestTo(SEND_URL)).andRespond(withStatus(HttpStatus.CREATED));
        assertEquals(EmailDelivery.Outcome.RETRY, send().outcome());
        assertEquals(EmailDelivery.Outcome.UNKNOWN, send().outcome());
        assertEquals(EmailDelivery.Outcome.UNKNOWN, send().outcome());
        assertEquals(EmailDelivery.Outcome.FAILED, send().outcome());
        assertEquals(new EmailDelivery.Result(EmailDelivery.Outcome.ACCEPTED, null, null, null), send());
        brevo.verify();
    }

    private EmailDelivery.Result send() {
        return delivery.send(UUID.randomUUID(), message);
    }
}
