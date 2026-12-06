package brokoli5191.claudechat.output;

import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.model.Channel;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Sends reply lines one by one with a typing delay (spec 2.1). Public replies are globally
 * serial: one plays at a time, up to {@link #MAX_PUBLIC_QUEUE} wait, older ones are dropped.
 * Private replies play independently per call. Not thread-safe: use it from the main thread only.
 */
public final class ReplyDispatcher {

    public static final int MAX_PUBLIC_QUEUE = 5;
    private static final double MS_PER_TICK = 50.0;

    /** Runs a task on the server main thread after the given number of ticks. */
    public interface Scheduler {
        void runLater(Runnable task, long ticks);
    }

    /** Delivers one finished line to the player(s). */
    public interface Sender {
        void send(Reply reply, String line);
    }

    /**
     * One reply to play. {@code onDone} runs after the last line, or when the reply is dropped or
     * aborted, so the caller can release its in-flight state. May be null. A {@code droppable}
     * reply (a "still typing" line) is never worth a real answer: it is dropped first when the
     * public queue overflows. {@code onLineSent} (may be null) gets the index of each line right
     * after it was handed to the sender, so lines that were dropped are never reported.
     */
    public record Reply(
            Channel channel,
            UUID playerId,
            List<String> lines,
            Runnable onDone,
            boolean droppable,
            IntConsumer onLineSent) {
        public Reply(Channel channel, UUID playerId, List<String> lines, Runnable onDone) {
            this(channel, playerId, lines, onDone, false, null);
        }

        public Reply(
                Channel channel,
                UUID playerId,
                List<String> lines,
                Runnable onDone,
                boolean droppable) {
            this(channel, playerId, lines, onDone, droppable, null);
        }
    }

    private final Scheduler scheduler;
    private final Predicate<UUID> isOnline;
    private final Sender sender;
    private final Supplier<PluginConfig.Output> output;
    private final ArrayDeque<Reply> queue = new ArrayDeque<>();
    private boolean publicActive;

    public ReplyDispatcher(
            Scheduler scheduler,
            Predicate<UUID> isOnline,
            Sender sender,
            Supplier<PluginConfig.Output> output) {
        this.scheduler = scheduler;
        this.isOnline = isOnline;
        this.sender = sender;
        this.output = output;
    }

    public void submit(Reply reply) {
        if (reply.lines().isEmpty()) {
            done(reply);
            return;
        }
        if (reply.channel() == Channel.PRIVATE) {
            play(reply, 0);
            return;
        }
        if (publicActive) {
            queue.addLast(reply);
            while (queue.size() > MAX_PUBLIC_QUEUE) done(dropOne());
            return;
        }
        publicActive = true;
        play(reply, 0);
    }

    /** Removes the oldest droppable reply, or the oldest one if there is none. */
    private Reply dropOne() {
        for (java.util.Iterator<Reply> it = queue.iterator(); it.hasNext(); ) {
            Reply r = it.next();
            if (r.droppable()) {
                it.remove();
                return r;
            }
        }
        return queue.pollFirst();
    }

    /** Drops everything that is waiting. Lines already scheduled are cancelled by the server. */
    public void clear() {
        Reply r;
        while ((r = queue.pollFirst()) != null) done(r);
    }

    /** Delay before a line is sent: base + perChar * length, capped. */
    public long delayMs(String line) {
        PluginConfig.Output o = output.get();
        long ms = (long) o.lineDelayMsBase() + (long) o.lineDelayMsPerChar() * line.length();
        return Math.min(ms, o.lineDelayMsMax());
    }

    private long ticks(String line) {
        return Math.max(1, (long) Math.ceil(delayMs(line) / MS_PER_TICK));
    }

    private void play(Reply reply, int index) {
        if (reply.channel() == Channel.PRIVATE && !isOnline.test(reply.playerId())) {
            finish(reply);
            return;
        }
        try {
            sender.send(reply, reply.lines().get(index));
        } catch (RuntimeException e) {
            finish(reply);
            throw e;
        }
        if (reply.onLineSent() != null) reply.onLineSent().accept(index);
        int next = index + 1;
        if (next >= reply.lines().size()) {
            finish(reply);
            return;
        }
        scheduler.runLater(() -> play(reply, next), ticks(reply.lines().get(next)));
    }

    private void finish(Reply reply) {
        done(reply);
        if (reply.channel() == Channel.PUBLIC) startNextPublic();
    }

    private void startNextPublic() {
        Reply next = queue.pollFirst();
        if (next == null) {
            publicActive = false;
            return;
        }
        scheduler.runLater(() -> play(next, 0), ticks(next.lines().get(0)));
    }

    private static void done(Reply reply) {
        if (reply.onDone() != null) reply.onDone().run();
    }
}
