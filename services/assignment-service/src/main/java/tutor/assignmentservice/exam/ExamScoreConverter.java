package tutor.assignmentservice.exam;

import lombok.RequiredArgsConstructor;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tutor.assignmentservice.common.error.ApiException;

@Component
@RequiredArgsConstructor
public class ExamScoreConverter {
    private final JdbcClient db;
    public record Score(Integer testScore,Integer schoolMark) {}

    @Transactional(readOnly=true)
    public Score convert(UUID scaleVersionId,int primaryScore) {
        return db.sql("""
                select test_score, school_mark from scale_value where scale_version_id = ? and primary_score = ?
                """).params(scaleVersionId, primaryScore).query(Score.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_SCORE",
                        "No value in the specified scale version"));
    }
}
