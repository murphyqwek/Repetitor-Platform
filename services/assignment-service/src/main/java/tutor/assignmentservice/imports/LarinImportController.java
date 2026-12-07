package tutor.assignmentservice.imports;

import java.net.URI;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/import-sources/larin")
@PreAuthorize("hasRole('ADMIN')")
class LarinImportController {
    private final LarinImports imports;

    LarinImportController(LarinImports imports) { this.imports = imports; }

    @GetMapping("/catalog")
    List<LarinClient.Variant> catalog() { return imports.catalog(); }

    @PostMapping(value = "/prepare", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<ImportDtos.Config> prepare(@RequestParam int subjectId, @RequestParam int year,
                                             @RequestParam int number, @RequestParam(required = false) MultipartFile pdf,
                                             @RequestParam(required = false) String answers) {
        var config = imports.prepare(subjectId, year, number, pdf, answers);
        return ResponseEntity.created(URI.create("/api/v1/import-configs/" + config.id()))
                .cacheControl(CacheControl.noStore()).body(config);
    }
}
