package com.mycompany.agentesp3.api;

/**
 * Excepción para errores HTTP/API devueltos por DBA Lab o fallos de red.
 */
public class DbaException extends Exception {

    private final int statusCode;
    private final String errorCode;

    public DbaException(int statusCode, String errorCode, String message) {
        super(String.format("DBA Lab Error [%d - %s]: %s", statusCode, errorCode, message));
        this.statusCode = statusCode;
        this.errorCode = errorCode;
    }

    public DbaException(String message) {
        this(message, null);
    }

    public DbaException(String message, Throwable cause) {
        super(message, cause);
        this.statusCode = -1;
        this.errorCode = "CLIENT_ERROR";
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
