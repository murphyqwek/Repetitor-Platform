package tutor.assignmentservice.exam;

import lombok.RequiredArgsConstructor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.*;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tutor.assignmentservice.bank.TaskBank;
import tutor.assignmentservice.common.error.ApiException;
import tutor.assignmentservice.common.pagination.CursorCodec;
import tutor.assignmentservice.security.CurrentUser;
import static tutor.assignmentservice.exam.CatalogDtos.*;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ExamCatalog {
    private static final RowMapper<Topic> TOPIC = new DataClassRowMapper<>(Topic.class);
    private static final RowMapper<ExamSummary> EXAM = new DataClassRowMapper<>(ExamSummary.class);
    private static final RowMapper<ScaleSummary> SCALE = new DataClassRowMapper<>(ScaleSummary.class);
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ExamStructureRepository layouts;
    private final CursorCodec cursors;
    private final TaskBank tasks;

    public List<Subject> subjects() {
        return jdbc.query("select id,name from subject order by name,id", new DataClassRowMapper<>(Subject.class));
    }

    public List<ExamType> types(Integer subject) {
        return jdbc.query("select id,code,name,subject_id from exam_type where (?::integer is null or subject_id=?) order by name,id",
                new DataClassRowMapper<>(ExamType.class),subject,subject);
    }

    public Map<String, Integer> activeTopicIds(int subject) {
        return jdbc.query("select id, name from topic where subject_id=? and is_active order by id", rows -> {
            var ids = new HashMap<String, Integer>();
            while (rows.next()) ids.putIfAbsent(rows.getString("name").toLowerCase(Locale.ROOT), rows.getInt("id"));
            return ids;
        }, subject);
    }

    @Transactional
    public Map<String, Integer> ensureImportTopics(int subject, Collection<String> names) {
        jdbc.batchUpdate("""
                insert into topic(subject_id,name)
                select ?,? where not exists (select 1 from topic where subject_id=? and lower(name)=lower(?))
                on conflict (subject_id,name) do nothing
                """, names.stream().map(value -> new Object[]{subject, name(value), subject, name(value)}).toList());
        return activeTopicIds(subject);
    }

    public Page<Topic> topics(Integer subject, String search, Boolean active, Integer limit, String cursor) {
        String text = search == null ? "" : search.strip();
        String filter = List.of(String.valueOf(subject),text,String.valueOf(active)).toString();
        var args = new ArrayList<Object>(Arrays.asList(subject,subject,text,active,active));
        String query = "select * from topic where (?::integer is null or subject_id=?) and position(lower(?) in lower(name))>0 "
                + "and (?::boolean is null or is_active=?)";
        return page(query,args,"name",false,"topics",filter,limit,cursor,TOPIC,
                t -> new CursorCodec.CatalogPosition(t.name(),Integer.toString(t.id())),false);
    }

    @Transactional
    public Topic createTopic(TopicCreate input) {
        requireSubject(input.subjectId());
        return jdbc.queryForObject("insert into topic(subject_id,name) values (?,?) returning *",
                TOPIC, input.subjectId(), name(input.name()));
    }

    @Transactional
    public Topic patchTopic(int id, TopicPatch input) {
        if (input.name() == null && input.isActive() == null) throw invalid("Empty topic patch");
        return one(jdbc.query("update topic set name=coalesce(?,name),is_active=coalesce(?,is_active) where id=? returning *",
                TOPIC, input.name() == null ? null : name(input.name()), input.isActive(), id));
    }

    public Topic topic(int id) {
        return one(jdbc.query("select * from topic where id=?",TOPIC,id));
    }

    private void requireSubject(int id) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from subject where id=?)",Boolean.class,id)))
            throw invalid("Unknown subject");
    }

    public Page<ExamSummary> exams(Integer type,Integer year,Integer limit,String cursor) {
        return page("select * from exam_definition where (?::integer is null or exam_type_id=?) and (?::integer is null or year=?)",
                new ArrayList<>(Arrays.asList(type,type,year,year)),"year",true,"exams",type+"/"+year,limit,cursor,EXAM,
                e -> new CursorCodec.CatalogPosition(Integer.toString(e.year()),e.id().toString()),true);
    }

    public ExamDetail exam(UUID id) {
        var e=one(jdbc.query("select * from exam_definition where id=?",EXAM,id));
        return new ExamDetail(e.id(),e.examTypeId(),e.year(),e.currentStructureVersionId(),structure(id,e.currentStructureVersionId()));
    }

    @Transactional
    public ExamDetail createExam(ExamCreate input) {
        if (jdbc.queryForList("select id from exam_type where id=?",input.examTypeId()).isEmpty()) throw invalid("Unknown exam type");
        var id=UUID.randomUUID();
        jdbc.update("insert into exam_definition(id,exam_type_id,year,created_at) values (?,?,?,?)",
                id,input.examTypeId(),input.year(),java.sql.Timestamp.from(clock.instant()));
        writeStructure(id,1,input.structure());
        return exam(id);
    }

    @Transactional
    public Structure createStructure(UUID examId,StructureCreate input,UUID actor) {
        var current=one(jdbc.query("select current_structure_version_id from exam_definition where id=? for update",
                (r,i)->r.getObject(1,UUID.class),examId));
        if (!current.equals(input.expectedStructureVersionId())) throw conflict("STRUCTURE_VERSION_CONFLICT");
        int version=jdbc.queryForObject("select version+1 from exam_structure_version where id=?",Integer.class,current);
        Structure previous=structure(examId,current);
        Structure next=structure(examId,writeStructure(examId,version,input.structure()));
        tasks.transferClassification(CompatiblePositions.between(previous,next),actor);
        return next;
    }

    private UUID writeStructure(UUID exam,int version,StructureInput input) {
        var positions = input.positions();
        var numbers = new HashSet<Integer>();
        var topicIds = new HashSet<Integer>();
        for (var position : positions) {
            if (!numbers.add(position.position()) || position.position() > positions.size()) {
                throw invalid("Positions must be consecutive from 1");
            }
            topicIds.addAll(position.topicIds());
        }
        layouts.validateTopics(exam, topicIds);
        return layouts.insert(exam, version, input, clock.instant());
    }

    public Structure structure(UUID exam,UUID version) {
        return one(jdbc.query("select * from exam_structure_version where exam_definition_id=? and id=?",
                (r,i)->structure(r),exam,version));
    }

    private Structure structure(ResultSet r) throws SQLException {
        UUID id=r.getObject("id",UUID.class);
        var positions = layouts.positions(id);
        return new Structure(id,r.getObject("exam_definition_id",UUID.class),r.getInt("version"),r.getInt("duration_minutes"),
                positions.stream().mapToInt(Position::maxScore).sum(),positions,r.getTimestamp("created_at").toInstant());
    }

    public Page<Structure> structures(UUID exam,Integer limit,String cursor) {
        exam(exam);
        return page("select * from exam_structure_version where exam_definition_id=?",new ArrayList<>(List.of(exam)),
                "version",true,"structures",exam.toString(),limit,cursor,(r,i)->structure(r),
                v->new CursorCodec.CatalogPosition(Integer.toString(v.version()),v.id().toString()),true);
    }

    public List<ScaleSummary> scales(UUID exam) {
        exam(exam);
        return jdbc.query("select * from grading_scale where exam_definition_id=? order by name,id",SCALE,exam);
    }

    public List<StructureScale> structureScales(UUID exam, UUID structure) {
        return jdbc.query("""
                select v.id,s.name,v.version from grading_scale_version v join grading_scale s on s.id=v.scale_id
                where s.exam_definition_id=? and v.structure_version_id=? order by s.name,s.id,v.version desc
                """, new DataClassRowMapper<>(StructureScale.class), exam, structure);
    }

    public ScaleDetail scale(UUID id) {
        var s=one(jdbc.query("select * from grading_scale where id=?",SCALE,id));
        return new ScaleDetail(s.id(),s.examDefinitionId(),s.name(),s.currentVersionId(),scaleVersion(id,s.currentVersionId()));
    }

    @Transactional
    public ScaleDetail createScale(UUID exam,ScaleCreate input) {
        var e=exam(exam);
        var id=UUID.randomUUID();
        jdbc.update("insert into grading_scale(id,exam_definition_id,name) values(?,?,?)",id,e.id(),name(input.name()));
        writeScale(id,exam,1,input.structureVersionId(),input.values());
        return scale(id);
    }

    @Transactional
    public ScaleVersion createScaleVersion(UUID scale,ScaleUpdate input) {
        var summary=one(jdbc.query("select * from grading_scale where id=? for update",SCALE,scale));
        if(!summary.currentVersionId().equals(input.expectedVersionId())) throw conflict("SCALE_VERSION_CONFLICT");
        int version=jdbc.queryForObject("select version+1 from grading_scale_version where id=?",Integer.class,summary.currentVersionId());
        var id=writeScale(scale,summary.examDefinitionId(),version,input.structureVersionId(),input.values());
        return scaleVersion(scale,id);
    }

    private UUID writeScale(UUID scale,UUID exam,int version,UUID structure,List<Value> values) {
        var layout=structure(exam,structure);
        boolean profile="EGE_PROFILE".equals(jdbc.queryForObject("select t.code from exam_type t join exam_definition e on e.exam_type_id=t.id where e.id=?",String.class,exam));
        if(values.size()!=layout.maxScore()+1) throw invalid("Scale must cover every score from zero to maximum");
        var sorted=values.stream().sorted(Comparator.comparingInt(Value::primaryScore)).toList();
        int previous=-1;
        for(int i=0;i<sorted.size();i++) {
            var v=sorted.get(i);
            Integer score=profile ? v.testScore() : v.schoolMark();
            Integer other=profile ? v.schoolMark() : v.testScore();
            if(v.primaryScore()!=i || score==null || other!=null || score<previous) throw invalid("Scale values must be complete, monotonic and match exam type");
            previous=score;
        }
        var id=UUID.randomUUID();
        jdbc.update("insert into grading_scale_version(id,scale_id,structure_version_id,version,created_at) values(?,?,?,?,?)",
                id,scale,structure,version,java.sql.Timestamp.from(clock.instant()));
        jdbc.batchUpdate("insert into scale_value(scale_version_id,primary_score,test_score,school_mark) values(?,?,?,?)",
                sorted.stream().map(v -> new Object[]{id, v.primaryScore(), v.testScore(), v.schoolMark()}).toList());
        jdbc.update("update grading_scale set current_version_id=? where id=?",id,scale);
        return id;
    }

    public ScaleVersion scaleVersion(UUID scale,UUID id) {
        return one(jdbc.query("select * from grading_scale_version where scale_id=? and id=?", (r,i)->scaleVersion(r),scale,id));
    }

    private ScaleVersion scaleVersion(ResultSet r) throws SQLException {
        UUID id=r.getObject("id",UUID.class);
        var values=jdbc.query("select primary_score,test_score,school_mark::integer from scale_value where scale_version_id=? order by primary_score",
                new DataClassRowMapper<>(Value.class),id);
        return new ScaleVersion(id,r.getObject("scale_id",UUID.class),r.getObject("structure_version_id",UUID.class),
                r.getInt("version"),values,r.getTimestamp("created_at").toInstant());
    }

    public Page<ScaleVersion> scaleVersions(UUID scale,Integer limit,String cursor) {
        scale(scale);
        return page("select * from grading_scale_version where scale_id=?",new ArrayList<>(List.of(scale)),
                "version",true,"scale-versions",scale.toString(),limit,cursor,(r,i)->scaleVersion(r),
                v->new CursorCodec.CatalogPosition(Integer.toString(v.version()),v.id().toString()),true);
    }

    private <T> Page<T> page(String sql,List<Object> args,String sort,boolean descending,String resource,String filters,Integer requested,
                             String cursor,RowMapper<T> mapper,Function<T,CursorCodec.CatalogPosition> position,boolean uuid) {
        int limit=CursorCodec.limit(requested);
        var scope=new CursorCodec.Scope(CurrentUser.get().id(),resource,sort+(descending ? " DESC" : " ASC"),filters);
        if(cursor!=null) {
            var after=cursors.decodeCatalog(cursor,scope);
            try {
                args.add(sort.equals("name") ? after.sortKey() : Integer.valueOf(after.sortKey()));
                args.add(uuid ? UUID.fromString(after.id()) : Integer.valueOf(after.id()));
            } catch(IllegalArgumentException e) { throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_CURSOR","Invalid cursor"); }
            sql+=" and ("+sort+",id) "+(descending ? "<" : ">")+" (?,?)";
        }
        sql+=" order by "+sort+(descending ? " desc,id desc" : " asc,id asc")+" limit ?";
        args.add(limit+1);
        var found=jdbc.query(sql,mapper,args.toArray());
        boolean more=found.size()>limit;
        var items=List.copyOf(found.subList(0,Math.min(limit,found.size())));
        return new Page<>(items,more ? cursors.encodeCatalog(position.apply(items.get(items.size()-1)),scope) : null,more);
    }

    private static String name(String name) {
        if(name==null || name.isBlank()) throw invalid("Name must not be blank");
        return name.strip();
    }
    private static <T> T one(List<T> rows) {
        if(rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found");
        return rows.get(0);
    }
    private static ApiException invalid(String message) { return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,"INVALID_REQUEST",message); }
    private static ApiException conflict(String code) { return new ApiException(HttpStatus.CONFLICT,code,"Current version changed"); }
}
