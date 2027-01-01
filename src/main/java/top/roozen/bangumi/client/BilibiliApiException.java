package top.roozen.bangumi.client;

public class BilibiliApiException extends RuntimeException {

    public enum ErrorKind {
        RATE_LIMITED,
        PERMANENT_CONFIG_ERROR,
        TRANSIENT
    }

    private final ErrorKind kind;
    private final Integer apiCode;
    private final Integer httpStatus;

    public BilibiliApiException(String message) {
        this(ErrorKind.TRANSIENT, null, null, message, null);
    }

    public BilibiliApiException(String message, Throwable cause) {
        this(ErrorKind.TRANSIENT, null, null, message, cause);
    }

    public BilibiliApiException(ErrorKind kind, Integer apiCode, Integer httpStatus, String message) {
        this(kind, apiCode, httpStatus, message, null);
    }

    public BilibiliApiException(ErrorKind kind, Integer apiCode, Integer httpStatus, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind == null ? ErrorKind.TRANSIENT : kind;
        this.apiCode = apiCode;
        this.httpStatus = httpStatus;
    }

    public ErrorKind getKind() {
        return kind;
    }

    public Integer getApiCode() {
        return apiCode;
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }

    public boolean isRetryable() {
        return kind == ErrorKind.TRANSIENT;
    }
}
