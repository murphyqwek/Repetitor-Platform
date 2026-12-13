package tutor.assignmentservice.exam;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tutor.assignmentservice.common.error.ApiException;
import static tutor.assignmentservice.exam.CatalogDtos.*;

@Repository
@RequiredArgsConstructor
class ExamStructureRepository {
    private final JdbcClient db;
    private final JdbcTemplate batches;

    private record PositionRow(UUID id, int position, int maxScore, CheckMode checkMode) {}
    private record TopicRow(UUID positionId, int id, String name) {}

    List<Position> positions(UUID version) {
        var topics = db.sql("""
                select pt.exam_position_id as position_id, t.id, t.name
                from exam_position p
                join exam_position_topic pt on pt.exam_position_id = p.id
                join topic t on t.id = pt.topic_id
                where p.structure_version_id = ? order by t.name, t.id
                """).param(version).query(TopicRow.class).list().stream()
                .collect(Collectors.groupingBy(TopicRow::positionId,
                        Collectors.mapping(t -> new TopicLabel(t.id(), t.name()), Collectors.toList())));
        return db.sql("""
                select id, position, max_score, check_mode from exam_position
                where structure_version_id = ? order by position
                """).param(version).query(PositionRow.class).list().stream()
                .map(p -> new Position(p.id(), p.position(), p.maxScore(), p.checkMode(),
                        topics.getOrDefault(p.id(), List.of()))).toList();
    }

    void validateTopics(UUID exam, Set<Integer> ids) {
        if (ids.isEmpty()) return;
        var valid = db.sql("""
                select t.is_active and t.subject_id = et.subject_id as valid
                from topic t cross join exam_definition e join exam_type et on et.id = e.exam_type_id
                where e.id = :exam and t.id in (:ids)
                """).param("exam", exam).param("ids", ids).query(Boolean.class).list();
        if (valid.size() != ids.size()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Resource not found");
        }
        if (valid.contains(false)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_REQUEST", "Select active topics in the exam subject");
        }
    }

    UUID insert(UUID exam, int version, StructureInput input, Instant now) {
        var id = UUID.randomUUID();
        db.sql("""
                insert into exam_structure_version(id, exam_definition_id, version, duration_minutes, created_at)
                values (?, ?, ?, ?, ?)
                """).params(id, exam, version, input.durationMinutes(), Timestamp.from(now)).update();
        var positions = new ArrayList<Object[]>();
        var links = new ArrayList<Object[]>();
        for (var position : input.positions()) {
            var key = UUID.randomUUID();
            positions.add(new Object[]{key, id, position.position(), position.maxScore(), position.checkMode().name()});
            position.topicIds().forEach(topic -> links.add(new Object[]{key, topic}));
        }
        batches.batchUpdate("insert into exam_position(id,structure_version_id,position,max_score,check_mode) values(?,?,?,?,?)", positions);
        batches.batchUpdate("insert into exam_position_topic(exam_position_id,topic_id) values(?,?)", links);
        db.sql("update exam_definition set current_structure_version_id = ? where id = ?").params(id, exam).update();
        return id;
    }
}
