package love.crysh.btrp.api;

public enum ErrorCode {
    INVALID_REQUEST(400),
    UPSTREAM_FORBIDDEN(403),
    NOT_FOUND(404),
    SESSION_NOT_FOUND(404),
    METHOD_NOT_ALLOWED(405),
    PAYLOAD_TOO_LARGE(413),
    UNSUPPORTED_MEDIA_TYPE(415),
    UPSTREAM_RATE_LIMITED(429),
    INTERNAL_ERROR(500),
    UPSTREAM_ERROR(502),
    SERVER_BUSY(503),
    UPSTREAM_TIMEOUT(504);

    private final int status;

    ErrorCode(int status) {
        this.status = status;
    }

    public int status() {
        return status;
    }
}
