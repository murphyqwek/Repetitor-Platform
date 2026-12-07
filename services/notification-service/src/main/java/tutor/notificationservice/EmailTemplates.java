package tutor.notificationservice;

import org.springframework.web.util.HtmlUtils;

final class EmailTemplates {
    private EmailTemplates() {}

    record Message(String recipient, String subject, String text, String html) {}

    static Message confirmation(EmailSettings settings, String recipient, String token) {
        String link = settings.publicBaseUrl().resolve("/notifications/email/confirm") + "#token=" + token;
        String subject = "Подтвердите email на платформе «Репетитор»";
        String expiration = "Ссылка действует два часа с момента запроса.";
        String text = """
                Подтвердите email для получения уведомлений.

                %s

                %s Если вы не запрашивали привязку, письмо можно проигнорировать.
                """.formatted(link, expiration);
        String html = """
                <!doctype html>
                <html lang="ru"><body>
                <p>Подтвердите email для получения уведомлений.</p>
                <p><a href="%s">Подтвердить email</a></p>
                <p>%s Если вы не запрашивали привязку, письмо можно проигнорировать.</p>
                </body></html>
                """.formatted(HtmlUtils.htmlEscape(link), expiration);
        return new Message(recipient, subject, text, html);
    }
}
