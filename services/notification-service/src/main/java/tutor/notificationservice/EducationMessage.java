package tutor.notificationservice;

import java.net.URI;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.web.util.HtmlUtils;

record EducationMessage(String subject, String body, URI link) {
    static EducationMessage from(EducationScheduleEvents.Event event, ZoneId zone, URI baseUrl) {
        var dateTime = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm (XXX)", Locale.ROOT).withZone(zone);
        var date = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT);
        URI link = baseUrl.resolve("/learn");
        return switch (event.type()) {
            case LessonRescheduled -> new EducationMessage("Занятие перенесено",
                    "Прежнее время: %s. Новое время: %s.".formatted(
                            dateTime.format(event.oldStartsAt()), dateTime.format(event.newStartsAt())), link);
            case LessonCancelled -> new EducationMessage("Занятие отменено",
                    "Отменено занятие на %s.".formatted(dateTime.format(event.oldStartsAt())), link);
            case LessonSeriesStopped -> new EducationMessage("Серия занятий остановлена",
                    "Занятия серии отменены с %s.".formatted(date.format(event.stopFromDate())), link);
        };
    }

    String text() {
        return subject + "\n\n" + body + "\n\nРасписание: " + link;
    }

    EmailTemplates.Message email(String recipient) {
        String html = """
                <!doctype html>
                <html lang="ru"><body>
                <h1>%s</h1>
                <p>%s</p>
                <p><a href="%s">Открыть расписание</a></p>
                </body></html>
                """.formatted(HtmlUtils.htmlEscape(subject), HtmlUtils.htmlEscape(body), HtmlUtils.htmlEscape(link.toString()));
        return new EmailTemplates.Message(recipient, subject, text(), html);
    }
}
