package tutor.assignmentservice.submission;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tutor.assignmentservice.bank.AnswerType;
import tutor.assignmentservice.bank.BankDtos.Image;

public final class SubmissionDtos {
    private SubmissionDtos() {}

    public record Person(UUID id, String displayName) {}
    public record Answer(JsonNode body, int revision, Instant updatedAt) {}
    public record WriteAnswer(@NotNull @PositiveOrZero Integer expectedRevision, JsonNode body) {}
    public record Attachment(UUID id, String fileName, String mimeType, long sizeBytes, int position, String downloadUrl) {}
    public record Grade(Integer automaticScore, Integer manualScore, Integer effectiveScore, String comment,
                        JsonNode correctAnswer, String explanation) {}
    public record Item(UUID id, int position, String statement, AnswerType answerType, JsonNode answerConfig,
                       int maxScore, Answer answer, List<Attachment> attachments, List<Image> images, Grade result) {}
    public record Work(UUID id, UUID assignmentId, String title, Person teacher, String comment, String mode, String status,
                       Instant dueAt, Instant assignedAt, Instant startedAt, Instant submittedAt, Instant reviewedAt,
                       Instant effectiveDeadlineAt, Instant serverTime, Integer durationMinutes,
                       int taskCount, int maxScore, Integer automaticScore, Integer finalScore, String teacherComment,
                       Integer testScore, Integer schoolMark,
                       boolean canStart, boolean canEdit, boolean canSubmit, List<Item> items) {}
    public record ReviewRow(UUID id, UUID assignmentId, String title, Person student, String status, String mode, Instant submittedAt,
                            int maxScore, Integer finalScore) {}
    public record Review(UUID id, UUID assignmentId, String title, Person student, String status, String mode, Instant submittedAt,
                         int maxScore, Integer automaticScore, Integer finalScore, int draftScore, String teacherComment,
                         Integer testScore, Integer schoolMark, int reviewRevision, boolean canPublish, List<Item> items) {}
    public record Revision(@NotNull @PositiveOrZero Integer expectedReviewRevision) {}
    public record GradeInput(@NotNull @PositiveOrZero Integer expectedReviewRevision, @Min(0) @Max(100) Integer manualScore,
                             @Size(max = 4000) String comment) {}
    public record CommentInput(@NotNull @PositiveOrZero Integer expectedReviewRevision, @Size(max = 4000) String comment) {}
    public record GradeChange(@NotNull UUID itemId, @Min(0) @Max(100) Integer manualScore, @Size(max = 4000) String comment) {}
    public record Correction(@NotNull @PositiveOrZero Integer expectedReviewRevision,
                             @NotNull @Size(max = 100) List<@NotNull @Valid GradeChange> grades,
                             @Size(max = 4000) String teacherComment) {}
}
