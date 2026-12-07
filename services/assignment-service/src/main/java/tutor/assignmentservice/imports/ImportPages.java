package tutor.assignmentservice.imports;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import tutor.assignmentservice.common.pagination.CursorCodec;
import tutor.assignmentservice.common.pagination.CursorCodec.Position;
import tutor.assignmentservice.common.pagination.CursorCodec.Scope;
import tutor.assignmentservice.exam.CatalogDtos.Page;
import tutor.assignmentservice.security.CurrentUser;

@Component
class ImportPages {
    private static final Position FIRST = new Position(Instant.parse("9999-12-31T23:59:59Z"),
            UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff"));

    private final CursorCodec cursors;

    ImportPages(CursorCodec cursors) { this.cursors = cursors; }

    Scope scope(String resource, String filters) {
        return new Scope(CurrentUser.get().id(), resource, "import-order", filters);
    }

    Position start(String cursor, Scope scope) {
        return cursor == null ? FIRST : cursors.decode(cursor, scope);
    }

    <T, R> Page<R> page(List<T> rows, int limit, Function<T, R> view, Function<T, Position> position, Scope scope) {
        boolean more = rows.size() > limit;
        String next = more ? cursors.encode(position.apply(rows.get(limit - 1)), scope) : null;
        return new Page<>(rows.stream().limit(limit).map(view).toList(), next, more);
    }
}
