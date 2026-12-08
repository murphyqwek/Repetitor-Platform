package tutor.assignmentservice.imports;

import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import tutor.assignmentservice.exam.CatalogDtos.Page;

@RestController
@RequestMapping("/api/v1")
@PreAuthorize("hasRole('ADMIN')")
class ImportController {
    private final ImportConfigs configs;
    private final ImportJobs jobs;
    private final FipiCatalog catalog;

    ImportController(ImportConfigs configs, ImportJobs jobs, FipiCatalog catalog) {
        this.configs = configs;
        this.jobs = jobs;
        this.catalog = catalog;
    }

    @GetMapping("/import-sources")
    Map<String, List<ImportDtos.Source>> sources() { return Map.of("items", configs.sources()); }

    @PatchMapping("/import-sources/{id}")
    ImportDtos.Source toggle(@PathVariable int id, @Valid @RequestBody ImportDtos.Enable input) {
        return configs.toggle(id, input.enabled());
    }

    @GetMapping("/import-sources/fipi/catalog")
    List<FipiCatalog.Resource> fipiCatalog() { return catalog.list(); }

    @PostMapping("/import-sources/math100/run")
    ResponseEntity<ImportDtos.JobReceipt> runMath100(@RequestHeader("Idempotency-Key") String key) {
        return accepted(jobs.runMath100(key));
    }

    @GetMapping("/import-configs")
    Page<ImportDtos.ConfigSummary> configs(@RequestParam(required = false) Integer sourceId,
                                          @RequestParam(required = false) Boolean enabled,
                                          @RequestParam(required = false) Integer limit,
                                          @RequestParam(required = false) String cursor) {
        return configs.list(sourceId, enabled, limit, cursor);
    }

    @PostMapping("/import-configs")
    ResponseEntity<ImportDtos.Config> create(@Valid @RequestBody ImportDtos.ConfigInput input) {
        var row = configs.create(input);
        return ResponseEntity.created(URI.create("/api/v1/import-configs/" + row.id()))
                .cacheControl(CacheControl.noStore()).body(row);
    }

    @GetMapping("/import-configs/{id}")
    ResponseEntity<ImportDtos.Config> config(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(configs.get(id));
    }

    @PutMapping("/import-configs/{id}")
    ResponseEntity<ImportDtos.Config> update(@PathVariable UUID id, @Valid @RequestBody ImportDtos.ConfigInput input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(configs.update(id, input));
    }

    @DeleteMapping("/import-configs/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) { configs.delete(id); }

    @PostMapping("/import-configs/{id}/run")
    ResponseEntity<ImportDtos.JobReceipt> run(@PathVariable UUID id,
                                              @RequestHeader("Idempotency-Key") String key) {
        return accepted(jobs.run(id, key));
    }

    @GetMapping("/import-jobs")
    Page<ImportDtos.Job> history(@ModelAttribute ImportDtos.JobFilter filter,
                                @RequestParam(required = false) Integer limit,
                                @RequestParam(required = false) String cursor) {
        return jobs.history(filter, limit, cursor);
    }

    @GetMapping("/import-jobs/{id}")
    ImportDtos.Job detail(@PathVariable UUID id) { return jobs.detail(id); }

    @GetMapping("/import-jobs/{id}/errors")
    Page<ImportDtos.Error> errors(@PathVariable UUID id, @RequestParam(required = false) Integer limit,
                                  @RequestParam(required = false) String cursor) {
        return jobs.errors(id, limit, cursor);
    }

    @PostMapping("/import-jobs/{id}/retry")
    ResponseEntity<ImportDtos.JobReceipt> retry(@PathVariable UUID id,
                                                @RequestHeader("Idempotency-Key") String key) {
        return accepted(jobs.retry(id, key));
    }

    private static ResponseEntity<ImportDtos.JobReceipt> accepted(ImportDtos.JobReceipt job) {
        return ResponseEntity.accepted().location(URI.create("/api/v1/import-jobs/" + job.jobId()))
                .cacheControl(CacheControl.noStore()).body(job);
    }
}
