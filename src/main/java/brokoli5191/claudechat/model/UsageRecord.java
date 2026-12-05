package brokoli5191.claudechat.model;

/** Token and tool usage of one API request (spec 7). */
public record UsageRecord(
        long inputTokens,
        long outputTokens,
        long cacheReadTokens,
        long cacheWriteTokens,
        long webSearchRequests) {

    public static final UsageRecord EMPTY = new UsageRecord(0, 0, 0, 0, 0);
}
