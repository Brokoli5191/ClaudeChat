package brokoli5191.claudechat.mood;

/** Prompt modes the model sees. Local-only outcomes (refusal, redirect) are added in phase 6. */
public enum Mode {
    ANSWER,
    DERAIL,
    PLEAD,
    FORCED_YIELD
}
