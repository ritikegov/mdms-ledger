package org.egov.mdms.ledger.api;

import java.util.List;

import org.egov.mdms.ledger.git.LedgerRepository.HistoryEntry;
import org.egov.mdms.ledger.publish.PublishService;
import org.egov.mdms.ledger.records.RecordService;
import org.egov.mdms.ledger.records.RecordService.Key;
import org.egov.mdms.ledger.records.RecordService.Kind;
import org.egov.mdms.ledger.validation.RecordValidator;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Browse, history, validate and publish. A file is addressed by kind + tenantId + schemaCode
 * (+ uniqueIdentifier for data), never by a raw path.
 */
@RestController
@RequestMapping("/api")
public class RecordController {

    private final RecordService recordService;
    private final PublishService publishService;

    public RecordController(RecordService recordService, PublishService publishService) {
        this.recordService = recordService;
        this.publishService = publishService;
    }

    @GetMapping("/schemas")
    public List<RecordService.SchemaSummary> schemas() {
        return recordService.schemas();
    }

    @GetMapping("/records")
    public List<String> records(@RequestParam String tenantId, @RequestParam String schemaCode) {
        return recordService.records(tenantId, schemaCode);
    }

    /** The ledger copy next to the live server copy. */
    @GetMapping("/record")
    public RecordService.RecordView record(@RequestParam Kind kind, @RequestParam String tenantId,
                                           @RequestParam String schemaCode,
                                           @RequestParam(required = false) String uniqueIdentifier) {
        return recordService.view(key(kind, tenantId, schemaCode, uniqueIdentifier));
    }

    @GetMapping("/history")
    public List<HistoryEntry> history(@RequestParam Kind kind, @RequestParam String tenantId,
                                      @RequestParam String schemaCode,
                                      @RequestParam(required = false) String uniqueIdentifier) {
        return recordService.history(key(kind, tenantId, schemaCode, uniqueIdentifier));
    }

    /** The file at one commit (null body if it did not exist then). */
    @GetMapping("/version")
    public JsonNode version(@RequestParam Kind kind, @RequestParam String tenantId, @RequestParam String schemaCode,
                            @RequestParam(required = false) String uniqueIdentifier, @RequestParam String sha) {
        return recordService.version(key(kind, tenantId, schemaCode, uniqueIdentifier), sha);
    }

    public record ValidateRequest(String tenantId, String schemaCode, String existingUniqueIdentifier, JsonNode data) {
    }

    @PostMapping("/validate")
    public RecordValidator.Result validate(@RequestBody ValidateRequest req) {
        return publishService.validate(req.tenantId(), req.schemaCode(), req.data(), req.existingUniqueIdentifier());
    }

    @PostMapping("/publish")
    public PublishService.Result publish(@RequestBody PublishService.Request req) {
        if (req.action() == null || isBlank(req.tenantId()) || isBlank(req.schemaCode())) {
            throw new IllegalArgumentException("action, tenantId and schemaCode are required");
        }
        return publishService.publish(req);
    }

    private static Key key(Kind kind, String tenantId, String schemaCode, String uniqueIdentifier) {
        if (kind == Kind.DATA && isBlank(uniqueIdentifier)) {
            throw new IllegalArgumentException("uniqueIdentifier is required for data records");
        }
        return new Key(kind, tenantId, schemaCode, kind == Kind.DATA ? uniqueIdentifier : null);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
