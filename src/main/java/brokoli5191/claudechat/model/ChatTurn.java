package brokoli5191.claudechat.model;

/**
 * One finished exchange: the raw user message and Claude's reply (spec 6.1). A turn with a blank
 * part is skipped when the API request is built.
 */
public record ChatTurn(String user, String assistant) {}
