package org.egov.mdms.ledger.api;

import java.util.LinkedHashMap;
import java.util.Map;

import org.egov.mdms.ledger.access.AccessService.AccessDeniedException;
import org.egov.mdms.ledger.git.GitException;
import org.egov.mdms.ledger.git.LedgerRepository.LockHeldException;
import org.egov.mdms.ledger.git.LedgerRepository.WorkspaceBusyException;
import org.egov.mdms.ledger.mdms.MdmsException;
import org.egov.mdms.ledger.publish.PublishException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns failures into {"code","message", ...details} bodies the UI can show as-is. */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> accessDenied(AccessDeniedException e) {
        return error(HttpStatus.FORBIDDEN, "GITHUB_ACCESS_DENIED", e.getMessage());
    }

    @ExceptionHandler(MdmsException.class)
    public ResponseEntity<Map<String, Object>> mdms(MdmsException e) {
        boolean auth = e.getHttpStatus() == 401 || e.getHttpStatus() == 403;
        return error(auth ? HttpStatus.UNAUTHORIZED : HttpStatus.BAD_GATEWAY, "MDMS_ERROR",
                auth ? "MDMS rejected the ACCESS_TOKEN (expired?). Update it in .env and restart. " + e.getMessage() : e.getMessage());
    }

    @ExceptionHandler(GitException.class)
    public ResponseEntity<Map<String, Object>> git(GitException e) {
        return error(HttpStatus.BAD_GATEWAY, "GIT_ERROR", e.getMessage());
    }

    @ExceptionHandler(PublishException.Invalid.class)
    public ResponseEntity<Map<String, Object>> invalid(PublishException.Invalid e) {
        ResponseEntity<Map<String, Object>> response = error(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", e.getMessage());
        response.getBody().put("problems", e.validation().problems());
        return response;
    }

    @ExceptionHandler(PublishException.Conflict.class)
    public ResponseEntity<Map<String, Object>> conflict(PublishException.Conflict e) {
        ResponseEntity<Map<String, Object>> response = error(HttpStatus.CONFLICT, "CONFLICT", e.getMessage());
        response.getBody().put("current", e.current());
        return response;
    }

    @ExceptionHandler(LockHeldException.class)
    public ResponseEntity<Map<String, Object>> locked(LockHeldException e) {
        ResponseEntity<Map<String, Object>> response = error(HttpStatus.LOCKED, "RECORD_LOCKED", e.getMessage());
        response.getBody().put("heldBy", e.heldBy());
        response.getBody().put("since", e.since().toString());
        return response;
    }

    @ExceptionHandler(WorkspaceBusyException.class)
    public ResponseEntity<Map<String, Object>> busy(WorkspaceBusyException e) {
        return error(HttpStatus.CONFLICT, "BUSY", e.getMessage());
    }

    @ExceptionHandler(PublishException.NotFound.class)
    public ResponseEntity<Map<String, Object>> notFound(PublishException.NotFound e) {
        return error(HttpStatus.NOT_FOUND, "NOT_FOUND", e.getMessage());
    }

    @ExceptionHandler({PublishException.BadRequest.class, IllegalArgumentException.class})
    public ResponseEntity<Map<String, Object>> badRequest(RuntimeException e) {
        return error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", e.getMessage());
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", message == null ? "" : message);
        return ResponseEntity.status(status).body(body);
    }
}
