package tutor.educationservice.chat;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tutor.educationservice.security.CurrentUser;
import tutor.educationservice.security.Role;

@Repository
@RequiredArgsConstructor
class FamilyChatRepository {
    private final JdbcClient jdbc;

    public record Chat(UUID id, UUID teacherId, String teacherName, UUID studentId, String studentName,
                       UUID parentId, String parentName) {}
    public record Message(long id, UUID authorId, String text, OffsetDateTime createdAt) {}

    // The conflict target keeps two simultaneous requests for the same family in one chat.
    Chat open(Chat chat) {
        return jdbc.sql("""
                insert into family_chat(id, teacher_id, student_id, parent_id, teacher_name, student_name, parent_name)
                values (:id, :teacherId, :studentId, :parentId, :teacherName, :studentName, :parentName)
                on conflict (teacher_id, student_id, parent_id) do update set
                    teacher_name = excluded.teacher_name, student_name = excluded.student_name, parent_name = excluded.parent_name
                returning *
                """).paramSource(chat).query(Chat.class).single();
    }

    private JdbcClient.StatementSpec membership(CurrentUser user, String suffix) {
        return jdbc.sql("select * from family_chat where (teacher_id = :teacher or student_id = :student or parent_id = :parent)" + suffix)
                .param("teacher", user.roles().contains(Role.TEACHER) ? user.id() : null)
                .param("student", user.roles().contains(Role.STUDENT) ? user.id() : null)
                .param("parent", user.roles().contains(Role.PARENT) ? user.id() : null);
    }

    List<Chat> list(CurrentUser user) {
        return membership(user, " order by updated_at desc, id").query(Chat.class).list();
    }

    boolean contains(UUID chatId, CurrentUser user) {
        return membership(user, " and id = :id").param("id", chatId).query(Chat.class).optional().isPresent();
    }

    List<Message> messages(UUID chatId, Long before) {
        return jdbc.sql("""
                select id, author_id, body as text, created_at from family_message
                where chat_id = :chatId and id < :before order by id desc limit 50
                """).param("chatId", chatId).param("before", before == null ? Long.MAX_VALUE : before)
                .query(Message.class).list();
    }

    @Transactional
    public void append(UUID chatId, UUID author, UUID clientId, String text) {
        int added = jdbc.sql("""
                insert into family_message(chat_id, author_id, client_id, body) values (?, ?, ?, ?)
                on conflict (chat_id, author_id, client_id) do nothing
                """).params(chatId, author, clientId, text).update();
        if (added > 0) {
            jdbc.sql("update family_chat set updated_at = clock_timestamp() where id = ?").param(chatId).update();
        }
    }
}
