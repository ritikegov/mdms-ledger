package org.egov.mdms.ledger.publish;

import org.egov.mdms.ledger.validation.RecordValidator;

import com.fasterxml.jackson.databind.JsonNode;

/** Expected reasons a publish is refused; each maps to one HTTP status in the API. */
public abstract class PublishException extends RuntimeException {

    protected PublishException(String message) {
        super(message);
    }

    /** 422: the data would be rejected by MDMS. */
    public static class Invalid extends PublishException {
        private final RecordValidator.Result validation;

        public Invalid(RecordValidator.Result validation) {
            super("Validation failed: " + validation.problems().size() + " problem(s)");
            this.validation = validation;
        }

        public RecordValidator.Result validation() {
            return validation;
        }
    }

    /** 409: the server changed since the user loaded it, or the record already exists. */
    public static class Conflict extends PublishException {
        private final JsonNode current;

        public Conflict(String message, JsonNode current) {
            super(message);
            this.current = current;
        }

        public JsonNode current() {
            return current;
        }
    }

    /** 404 */
    public static class NotFound extends PublishException {
        public NotFound(String message) {
            super(message);
        }
    }

    /** 400 */
    public static class BadRequest extends PublishException {
        public BadRequest(String message) {
            super(message);
        }
    }
}
