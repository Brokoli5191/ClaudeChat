package brokoli5191.claudechat.mood;

/** Request modes (spec 3.1). REFUSE and REDIRECT are answered locally, without an API call. */
public enum Mode {
    REFUSE,
    REDIRECT,
    DERAIL,
    ANSWER,
    PLEAD,
    FORCED_YIELD
}
