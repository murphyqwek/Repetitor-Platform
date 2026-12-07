package tutor.assignmentservice.imports;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tutor.assignmentservice.security.CurrentUser;
import tutor.assignmentservice.storage.FileService;

@Service
class LarinImports {
    private final LarinClient client;
    private final ImportConfigs configs;
    private final FileService storage;
    private final ObjectMapper json;

    LarinImports(LarinClient client, ImportConfigs configs, FileService storage, ObjectMapper json) {
        this.client = client;
        this.configs = configs;
        this.storage = storage;
        this.json = json;
    }

    List<LarinClient.Variant> catalog() { return client.catalog(); }

    ImportDtos.Config prepare(int subject, int year, int number, MultipartFile upload, String manualAnswers) {
        if (subject != 1) throw ImportConfigs.bad("Larin variants are available for mathematics");
        if (year < 2015 || year > 2100 || number < 1 || number > 9999) {
            throw ImportConfigs.bad("Invalid Larin variant year or number");
        }
        var source = configs.source("LARIN");
        if (!source.enabled) throw ImportConfigs.conflict("IMPORT_SOURCE_DISABLED", "Import source is disabled");
        var variant = new LarinClient.Variant(year, number);
        var answers = manualAnswers == null || manualAnswers.isBlank() ? client.answers(variant) : manualKey(manualAnswers);
        byte[] pdf = upload == null || upload.isEmpty() ? client.pdf(variant) : read(upload);
        var problems = LarinPdf.extract(pdf, number, answers.size());
        var actor = CurrentUser.get();
        var tasks = new ArrayList<JsonNode>(problems.size());
        String title = "Ларин · ЕГЭ " + year + " · вариант №" + number;
        for (var problem : problems) {
            int position = problem.number();
            var file = storage.uploadPng("larin-" + year + "-" + number + "-" + position + ".png", problem.png(), actor);
            String statement = title + " · задание " + position + "\n\n"
                    + "![" + problem.alternative() + "](" + file.markdownReference() + ")\n\n"
                    + "[Оригинал варианта](" + variant.file("pdf") + ")";
            tasks.add(json.valueToTree(Map.of(
                    "externalKey", "ege:" + year + ":" + number + ":" + position,
                    "task", Map.of("subjectId", subject, "statement", statement, "answerType", "NUMBER",
                            "correctAnswer", Map.of("acceptedAnswers", List.of(answers.get(position - 1)))))));
        }
        return configs.create(new ImportDtos.ConfigInput(source.id, subject, title,
                new ImportDtos.ConfigData(tasks), null, false));
    }

    private static List<String> manualKey(String input) {
        if (input.length() > 1500) throw ImportConfigs.bad("The answer key is too long");
        var values = input.lines().map(String::strip).filter(value -> !value.isBlank())
                .map(value -> value.replace('−', '-')).toList();
        if (values.size() < 12 || values.size() > 13
                || values.stream().anyMatch(value -> !LarinClient.NUMBER.matcher(value).matches())) {
            throw ImportConfigs.bad("Provide the 12 or 13 published numeric answers, one per line in task order");
        }
        return values;
    }

    private static byte[] read(MultipartFile upload) {
        if (upload.getSize() > LarinClient.MAX_PDF_BYTES) throw ImportConfigs.bad("PDF must be at most 12 MB");
        try (var stream = upload.getInputStream()) {
            byte[] data = stream.readNBytes(LarinClient.MAX_PDF_BYTES + 1);
            if (data.length > LarinClient.MAX_PDF_BYTES) throw ImportConfigs.bad("PDF must be at most 12 MB");
            return data;
        } catch (IOException ex) {
            throw ImportConfigs.bad("Cannot read the uploaded PDF");
        }
    }
}
