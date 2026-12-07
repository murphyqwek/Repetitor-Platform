package tutor.assignmentservice.imports;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

@Entity
class ImportSource {
    @Id Integer id;
    String code;
    String name;
    boolean enabled;

    protected ImportSource() {}
}
