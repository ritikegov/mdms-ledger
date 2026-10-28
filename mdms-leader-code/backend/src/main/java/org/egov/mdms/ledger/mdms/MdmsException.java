package org.egov.mdms.ledger.mdms;

/** A failed MDMS call. httpStatus is 0 when MDMS could not be reached at all. */
public class MdmsException extends RuntimeException {

    private final int httpStatus;

    public MdmsException(String path, int httpStatus, String detail) {
        super(httpStatus == 0
                ? "MDMS not reachable (" + path + "): " + detail
                : "MDMS " + path + " returned HTTP " + httpStatus + ": " + detail);
        this.httpStatus = httpStatus;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}
