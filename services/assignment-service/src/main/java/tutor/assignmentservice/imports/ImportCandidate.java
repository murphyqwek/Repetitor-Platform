package tutor.assignmentservice.imports;

import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import tutor.assignmentservice.bank.BankDtos;
import tutor.assignmentservice.common.error.ApiException;

@Component
class ImportCandidate {
    record Task(@NotBlank @Size(max = 1000) String externalKey, @NotNull @Valid BankDtos.Write task) {}

    private final ObjectMapper json;
    private final Validator validator;

    ImportCandidate(ObjectMapper json, Validator validator) {
        this.json = json;
        this.validator = validator;
    }

    Task read(JsonNode item) {
        Task candidate;
        try {
            if (item.path("externalKey").isString() && Math100Imports.ownsKey(item.path("externalKey").asString())
                    && item.path("task") instanceof ObjectNode task && task.path("statement").isString()) {
                var copy = (ObjectNode) item.deepCopy();
                ((ObjectNode) copy.get("task")).put("statement", Math100Imports.cleanLegacyStatement(task.get("statement").asString()));
                item = copy;
            }
            candidate = json.treeToValue(item, Task.class);
        } catch (tools.jackson.core.JacksonException ex) {
            throw invalid();
        }
        if (candidate == null || !validator.validate(candidate).isEmpty()
                || candidate.externalKey().indexOf(0) >= 0 || !candidate.externalKey().equals(candidate.externalKey().strip()))
            throw invalid();
        return candidate;
    }

    static String externalKey(JsonNode node) {
        var key = node.path("externalKey");
        if (!key.isString()) return null;
        String value = key.asString();
        return value.length() <= 1000 && value.indexOf(0) < 0 ? value : null;
    }

    private static ApiException invalid() {
        return new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT,
                "INVALID_TASK_FORMAT", "Task must contain a valid externalKey and bank task payload");
    }
}
