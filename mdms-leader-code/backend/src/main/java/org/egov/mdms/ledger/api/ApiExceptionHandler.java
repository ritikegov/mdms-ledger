package org.egov.mdms.ledger.api;

import java.util.LinkedHashMap;
import java.util.Map;

import org.egov.mdms.ledger.auth.DigitSession;
import org.egov.mdms.ledger.mdms.MdmsException;
import org.egov.mdms.ledger.publish.PublishException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns failures into {"code","message", ...details} bodies the UI can show as-is. */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(MdmsException.class)
    public ResponseEntity<Map<String, Object>> mdms(MdmsException e) {
        ResponseEntity<Map<String, Object>> response = e.notAllowed()
                ? error(HttpStatus.FORBIDDEN, "NOT_ALLOWED", e.explain())
                : error(HttpStatus.BAD_GATEWAY, "DIGIT_ERROR", e.explain());
        response.getBody().put("path", e.getPath());
        response.getBody().put("digitStatus", e.getHttpStatus());
        return response;
    }

    @ExceptionHandler(DigitSession.NotLoggedIn.class)
    public ResponseEntity<Map<String, Object>> notLoggedIn(DigitSession.NotLoggedIn e) {
        return error(HttpStatus.UNAUTHORIZED, "NOT_LOGGED_IN", e.getMessage());
    }

    @ExceptionHandler(DigitSession.LoginFailed.class)
    public ResponseEntity<Map<String, Object>> loginFailed(DigitSession.LoginFailed e) {
        return error(HttpStatus.UNAUTHORIZED, "LOGIN_FAILED", e.getMessage());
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
