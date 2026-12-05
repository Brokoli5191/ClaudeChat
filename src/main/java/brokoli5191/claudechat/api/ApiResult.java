package brokoli5191.claudechat.api;

import brokoli5191.claudechat.model.UsageRecord;

/** Outcome of one Anthropic request. */
public sealed interface ApiResult {

    /**
     * A usable reply. {@code localRefusal} means the caller must use a line from refusals.txt
     * instead of {@code text} (model refusal, or nothing usable left, spec 7 and 2.5).
     */
    record Success(String text, boolean localRefusal, UsageRecord usage, String requestId)
            implements ApiResult {}

    /** A failure. {@code detail} is safe to log, it never contains the API key. */
    record Failure(Kind kind, String detail, String requestId) implements ApiResult {}

    enum Kind {
        NO_KEY,
        INVALID_KEY,
        NO_CREDIT,
        RATE_LIMITED,
        OVERLOADED,
        TIMEOUT,
        NETWORK,
        BAD_REQUEST,
        BAD_RESPONSE
    }
}
