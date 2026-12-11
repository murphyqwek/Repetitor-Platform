package tutor.assignmentservice.assignment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tutor.assignmentservice.integration.education.EducationClient.Course;

public final class HomeworkDtos {
    private HomeworkDtos() {}

    public record ItemInput(@NotNull UUID taskVersionId, @Min(1) @Max(100) int position,
                            @Min(1) @Max(100) int maxScore, UUID examPositionId) {}
    public record DraftInput(@NotBlank @Size(max = 255) String title, @Size(max = 4000) String description,
                             @Min(1) @Max(32767) int subjectId, UUID examStructureVersionId,
                             @Positive Integer expectedRevision, @NotNull @Size(max = 100) List<@NotNull @Valid ItemInput> items,
                             @Min(1) @Max(1440) Integer durationMinutes) {}
    public record CopyInput(@NotBlank @Size(max = 255) String title) {}
    public record Item(UUID id, UUID taskId, UUID taskVersionId, int version, UUID currentVersionId, int position,
                       int maxScore, UUID examPositionId, String statement, String answerType, boolean taskDeleted, boolean newerVersionAvailable) {}
    public record Draft(UUID id, UUID teacherId, int subjectId, String title, String description, int revision,
                        UUID examStructureVersionId, UUID examDefinitionId, int taskCount, int maxScore, boolean publishable,
                        Instant createdAt, Instant updatedAt, List<Item> items, Integer durationMinutes) {}

    public record Selection(@NotNull @Size(max = 20) List<@NotNull UUID> courseIds,
                            @NotNull @Size(max = 500) List<@NotNull UUID> studentIds) {}
    public record PublishInput(@Positive int expectedRevision, @NotBlank @Size(max = 255) String title,
                               @Size(max = 4000) String comment, String mode, @NotNull Instant dueAt, Integer durationMinutes,
                               String revealPolicy, UUID scaleVersionId, @NotNull @Size(max = 20) List<@NotNull UUID> courseIds,
                               @NotNull @Size(max = 500) List<@NotNull UUID> studentIds,
                               Boolean skipAlreadyAssigned, Boolean skipBlockedStudents) {}
    public record Student(UUID studentId, String displayName) {}
    public record Preview(int recipientCount, int eligibleCount, List<Student> blockedStudents,
                          List<Student> alreadyAssignedStudents, List<UUID> invalidCourseIds,
                          List<UUID> ineligibleStudentIds, boolean publishable) {}
    public record Receipt(UUID id, UUID templateId, String title, String status, int recipientCount, int taskCount,
                          int maxScore, Instant dueAt, Instant publishedAt, List<UUID> skippedStudentIds) {}

    public record Published(UUID id, UUID templateId, UUID teacherId, String title, String comment, String mode,
                            String status, String revealPolicy, Instant dueAt, Instant publishedAt, int taskCount,
                            int maxScore, int recipientCount, UUID examStructureVersionId, UUID scaleVersionId,
                            Integer durationMinutes, List<Course> courses, List<Item> items) {}
    public record Teacher(UUID id, String displayName) {}
    public record Submission(UUID id, UUID assignmentId, String title, Teacher teacher, String comment, String mode,
                             Instant dueAt, Instant assignedAt, int taskCount, int maxScore, String status, Integer finalScore) {}
}
