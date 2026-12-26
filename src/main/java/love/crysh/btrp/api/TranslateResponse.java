package love.crysh.btrp.api;

public record TranslateResponse(String text, String from, String to) {
    @Override
    public String toString() {
        return "TranslateResponse[redacted]";
    }
}
