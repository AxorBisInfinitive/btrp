package love.crysh.btrp.translation;

import love.crysh.btrp.api.ErrorCode;

public final class TranslationException extends RuntimeException {
    private final ErrorCode code;
    private final String retryAfter;
    private final Integer upstreamStatus;

    public TranslationException(ErrorCode code, String message) {
        this(code, message, null, null);
    }

    public TranslationException(ErrorCode code, String message, String retryAfter, Integer upstreamStatus) {
        super(message);
        this.code = code;
        this.retryAfter = retryAfter;
        this.upstreamStatus = upstreamStatus;
    }

    public ErrorCode code() { return code; }
    public String retryAfter() { return retryAfter; }
    public Integer upstreamStatus() { return upstreamStatus; }
}
