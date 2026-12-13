package tutor.notificationservice;

import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.web.util.HtmlUtils;

record EventMessage(String subject, String body, URI link, String label, String action) {
    static EventMessage education(EducationScheduleEvents.Event event, ZoneId zone, URI baseUrl) {
        var dateTime = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm (XXX)", Locale.ROOT).withZone(zone);
        var date = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT);
        URI link = baseUrl.resolve("/learn");
        return switch (event.type()) {
            case LessonRescheduled -> education("Занятие перенесено",
                    "Прежнее время: %s. Новое время: %s.".formatted(
                            dateTime.format(event.oldStartsAt()), dateTime.format(event.newStartsAt())), link);
            case LessonCancelled -> education("Занятие отменено",
                    "Отменено занятие на %s.".formatted(dateTime.format(event.oldStartsAt())), link);
            case LessonSeriesStopped -> education("Серия занятий остановлена",
                    "Занятия серии отменены с %s.".formatted(date.format(event.stopFromDate())), link);
        };
    }

    private static EventMessage education(String subject, String body, URI link) {
        return new EventMessage(subject, body, link, "Расписание", "Открыть расписание");
    }

    static EventMessage assignment(AssignmentEvents.Event event, Instant deadline, ZoneId zone, URI baseUrl) {
        String subject = switch (event.type()) {
            case AssignmentPublished -> "Назначена новая работа";
            case AssignmentDeadlineChanged -> "Срок работы изменился";
            case AssignmentDeadlineReminder -> "Напоминание о сроке работы";
            case AssignmentRevoked -> "Работа отозвана";
            case SubmissionReceived -> "Работа поступила на проверку";
            case SubmissionReviewed -> "Работа проверена";
            case SubmissionGradeUpdated -> "Результат проверки изменился";
            case TaskImportFailed -> "Импорт заданий завершился с ошибками";
        };
        String title = event.title();
        if (title != null && title.codePointCount(0, title.length()) > 200) {
            title = title.substring(0, title.offsetByCodePoints(0, 200)) + "…";
        }
        String body = title == null ? "Подробности доступны в платформе." : "Работа «" + title + "».";
        if (deadline != null) {
            var time = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm (XXX)", Locale.ROOT).withZone(zone);
            body += " Срок: " + time.format(deadline) + ".";
        }
        return new EventMessage(subject, body, baseUrl.resolve("/learn"), "Платформа", "Открыть платформу");
    }

    String text() {
        return subject + "\n\n" + body + "\n\n" + label + ": " + link;
    }

    EmailTemplates.Message email(String recipient) {
        String html = """
                <!doctype html>
                <html lang="ru"><body>
                <h1>%s</h1>
                <p>%s</p>
                <p><a href="%s">%s</a></p>
                </body></html>
                """.formatted(HtmlUtils.htmlEscape(subject), HtmlUtils.htmlEscape(body), HtmlUtils.htmlEscape(link.toString()),
                HtmlUtils.htmlEscape(action));
        return new EmailTemplates.Message(recipient, subject, text(), html);
    }
}
