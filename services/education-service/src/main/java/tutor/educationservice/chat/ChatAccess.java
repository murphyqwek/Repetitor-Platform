package tutor.educationservice.chat;

import lombok.RequiredArgsConstructor;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import tutor.educationservice.course.CourseStudent;
import tutor.educationservice.course.CourseStudentRepository;
import org.springframework.stereotype.Component;
import tutor.educationservice.common.error.ApiException;
import tutor.educationservice.course.Course.ChatMode;
import tutor.educationservice.course.CourseService;
import tutor.educationservice.security.*;

@Component
@RequiredArgsConstructor
class ChatAccess {
    private final CourseService courses;
    private final CourseStudentRepository students;

    Role writer(UUID courseId, ChatMode mode) {
        var role = writerRole(courseId, courses.visibleForUpdate(courseId).teacherId(), mode);
        if (role != null) return role;
        throw new ApiException(HttpStatus.FORBIDDEN, "CHAT_SEND_FORBIDDEN", "Sending chat messages is forbidden");
    }

    boolean canSendMessages(UUID courseId, UUID teacherId) {
        return writerRole(courseId, teacherId, ChatMode.NORMAL) != null;
    }

    private Role writerRole(UUID courseId, UUID teacherId, ChatMode mode) {
        var user = CurrentUser.get();
        if (user.roles().contains(Role.TEACHER) && user.id().equals(teacherId)) return Role.TEACHER;
        if (mode == ChatMode.NORMAL && user.roles().contains(Role.STUDENT)
                && students.existsByIdAndCanSendMessagesTrue(new CourseStudent.Id(courseId, user.id()))) return Role.STUDENT;
        return null;
    }
}
