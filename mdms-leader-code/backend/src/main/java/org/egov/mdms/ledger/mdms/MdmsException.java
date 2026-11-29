package org.egov.mdms.ledger.mdms;

/** A failed call to MDMS or another DIGIT service. httpStatus is 0 when it could not be reached at all. */
public class MdmsException extends RuntimeException {

    private final String path;
    private final int httpStatus;
    private final String detail;

    public MdmsException(String path, int httpStatus, String detail) {
        super(httpStatus == 0
                ? "Could not reach " + path + ": " + detail
                : path + " returned HTTP " + httpStatus + ": " + detail);
        this.path = path;
        this.httpStatus = httpStatus;
        this.detail = detail;
    }

    public String getPath() {
        return path;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    /** What DIGIT said, e.g. "CustomException: You are not authorized to access this resource". */
    public String getDetail() {
        return detail;
    }

    /** The gateway refused the call for the user's role (DIGIT answers 401 or 403 for that). */
    public boolean notAllowed() {
        return httpStatus == 401 || httpStatus == 403;
    }

    /** One sentence for the UI: which call, which status, and what to do. */
    public String explain() {
        if (notAllowed()) {
            return "DIGIT refused " + path + " (HTTP " + httpStatus + "): your role is not allowed to call it. "
                    + "Ask a DIGIT admin to grant this action to your role. DIGIT says: " + detail;
        }
        return getMessage();
    }
}
