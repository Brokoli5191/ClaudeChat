package brokoli5191.claudechat.mood;

/**
 * Request modes (spec 3.1). REFUSE and REDIRECT are answered locally, without an API call.
 * CONTINUE is an untriggered follow-up inside a conversation window (spec 3.5).
 */
public enum Mode {
    REFUSE,
    REDIRECT,
    DERAIL,
    ANSWER,
    CONTINUE
}
