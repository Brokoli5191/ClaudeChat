package brokoli5191.claudechat.output;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import brokoli5191.claudechat.config.PluginConfig;
import brokoli5191.claudechat.model.Channel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReplyDispatcherTest {

    private static final class FakeClock implements ReplyDispatcher.Scheduler {
        record Task(long at, long seq, Runnable run) {}

        long now;
        long seq;
        final PriorityQueue<Task> tasks =
                new PriorityQueue<>(
                        (a, b) -> a.at != b.at ? Long.compare(a.at, b.at) : Long.compare(a.seq, b.seq));

        @Override
        public void runLater(Runnable task, long ticks) {
            tasks.add(new Task(now + ticks, seq++, task));
        }

        void runAll() {
            Task t;
            while ((t = tasks.poll()) != null) {
                now = t.at;
                t.run.run();
            }
        }
    }

    private final FakeClock clock = new FakeClock();
    private final List<String> sent = new ArrayList<>();
    private final List<Long> sentAt = new ArrayList<>();
    private final Set<UUID> online = new HashSet<>();
    private final PluginConfig.Output cfg = new PluginConfig.Output(3, 100, 500, 40, 2500);
    private final ReplyDispatcher dispatcher =
            new ReplyDispatcher(
                    clock,
                    online::contains,
                    (reply, line) -> {
                        sent.add(reply.playerId().toString().substring(0, 1) + ":" + line);
                        sentAt.add(clock.now);
                    },
                    () -> cfg);

    private static UUID id(char c) {
        return UUID.fromString(c + "0000000-0000-0000-0000-000000000000");
    }

    @Test
    void delayFormulaIsCapped() {
        assertEquals(500 + 40 * 10, dispatcher.delayMs("0123456789"));
        assertEquals(2500, dispatcher.delayMs("x".repeat(100)));
    }

    @Test
    void firstLineImmediateOthersDelayed() {
        UUID a = id('a');
        online.add(a);
        dispatcher.submit(
                new ReplyDispatcher.Reply(
                        Channel.PUBLIC, a, List.of("eins", "zwei", "drei"), null));
        assertEquals(1, sent.size());
        clock.runAll();
        assertEquals(List.of("a:eins", "a:zwei", "a:drei"), sent);
        // "zwei" = 500 + 4*40 = 660 ms = 14 ticks
        assertEquals(14L, sentAt.get(1));
        assertEquals(28L, sentAt.get(2));
    }

    @Test
    void publicRepliesDoNotInterleaveAndOnDoneRunsAfterLastLine() {
        UUID a = id('a');
        UUID b = id('b');
        List<String> done = new ArrayList<>();
        dispatcher.submit(
                new ReplyDispatcher.Reply(
                        Channel.PUBLIC, a, List.of("a1", "a2", "a3"), () -> done.add("a")));
        dispatcher.submit(
                new ReplyDispatcher.Reply(
                        Channel.PUBLIC, b, List.of("b1", "b2"), () -> done.add("b")));
        assertEquals(List.of("a:a1"), sent);
        clock.runAll();
        assertEquals(List.of("a:a1", "a:a2", "a:a3", "b:b1", "b:b2"), sent);
        assertEquals(List.of("a", "b"), done);
    }

    @Test
    void publicQueueKeepsFiveAndDropsOlder() {
        UUID a = id('a');
        List<String> done = new ArrayList<>();
        dispatcher.submit(
                new ReplyDispatcher.Reply(Channel.PUBLIC, a, List.of("first"), () -> done.add("first")));
        // first already played synchronously; start a long one to occupy the queue
        dispatcher.submit(
                new ReplyDispatcher.Reply(Channel.PUBLIC, a, List.of("busy1", "busy2"), () -> done.add("busy")));
        for (int i = 1; i <= 7; i++) {
            String n = "q" + i;
            dispatcher.submit(
                    new ReplyDispatcher.Reply(Channel.PUBLIC, id('b'), List.of(n), () -> done.add(n)));
        }
        // q1 and q2 were dropped (7 queued, max 5)
        assertTrue(done.containsAll(List.of("q1", "q2")));
        clock.runAll();
        assertEquals(
                List.of("a:first", "a:busy1", "a:busy2", "b:q3", "b:q4", "b:q5", "b:q6", "b:q7"),
                sent);
    }

    @Test
    void privateStopsWhenPlayerLeaves() {
        UUID a = id('a');
        online.add(a);
        List<String> done = new ArrayList<>();
        dispatcher.submit(
                new ReplyDispatcher.Reply(
                        Channel.PRIVATE, a, List.of("eins", "zwei", "drei"), () -> done.add("x")));
        assertEquals(1, sent.size());
        online.remove(a);
        clock.runAll();
        assertEquals(List.of("a:eins"), sent);
        assertEquals(List.of("x"), done);
    }

    @Test
    void privateOfflineFromTheStartSendsNothing() {
        List<String> done = new ArrayList<>();
        dispatcher.submit(
                new ReplyDispatcher.Reply(
                        Channel.PRIVATE, id('a'), List.of("eins"), () -> done.add("x")));
        assertTrue(sent.isEmpty());
        assertEquals(1, done.size());
    }

    @Test
    void privateDoesNotBlockPublic() {
        UUID a = id('a');
        online.add(a);
        dispatcher.submit(
                new ReplyDispatcher.Reply(Channel.PRIVATE, a, List.of("p1", "p2"), null));
        dispatcher.submit(new ReplyDispatcher.Reply(Channel.PUBLIC, a, List.of("pub"), null));
        assertEquals(List.of("a:p1", "a:pub"), sent);
    }

    @Test
    void emptyReplyCompletesImmediately() {
        List<String> done = new ArrayList<>();
        dispatcher.submit(
                new ReplyDispatcher.Reply(Channel.PUBLIC, id('a'), List.of(), () -> done.add("x")));
        assertEquals(1, done.size());
        dispatcher.submit(new ReplyDispatcher.Reply(Channel.PUBLIC, id('a'), List.of("ok"), null));
        assertEquals(List.of("a:ok"), sent);
    }

    // Phase 9 scenarios

    @Test
    void twoPlayersAtOnceKeepEachOwnLineOrderAndPublicStaysSerial() {
        UUID a = id('a');
        UUID b = id('b');
        online.add(a);
        online.add(b);
        List<String> done = new ArrayList<>();
        dispatcher.submit(
                new ReplyDispatcher.Reply(
                        Channel.PUBLIC, a, List.of("a1", "a2"), () -> done.add("a")));
        dispatcher.submit(
                new ReplyDispatcher.Reply(
                        Channel.PUBLIC, b, List.of("b1", "b2"), () -> done.add("b")));
        dispatcher.submit(
                new ReplyDispatcher.Reply(
                        Channel.PRIVATE, b, List.of("pb1", "pb2"), () -> done.add("pb")));
        clock.runAll();
        List<String> publicOnly = sent.stream().filter(l -> !l.startsWith("b:p")).toList();
        assertEquals(List.of("a:a1", "a:a2", "b:b1", "b:b2"), publicOnly);
        assertEquals(3, done.size());
        assertTrue(done.indexOf("a") < done.indexOf("b"));
    }

    @Test
    void playerLeavingMidPrivateReplyReleasesInFlightAndDropsTheRest() {
        UUID a = id('a');
        online.add(a);
        List<String> done = new ArrayList<>();
        dispatcher.submit(
                new ReplyDispatcher.Reply(
                        Channel.PRIVATE, a, List.of("eins", "zwei", "drei"), () -> done.add("x")));
        online.remove(a);
        clock.runAll();
        assertEquals(List.of("a:eins"), sent);
        assertEquals(1, done.size(), "onDone runs exactly once so the in-flight slot is freed");
    }

    @Test
    void shutdownWithScheduledLinesSendsNothingMoreAndClearReleasesTheQueue() {
        UUID a = id('a');
        online.add(a);
        List<String> done = new ArrayList<>();
        dispatcher.submit(
                new ReplyDispatcher.Reply(Channel.PUBLIC, a, List.of("l1", "l2"), () -> done.add("1")));
        dispatcher.submit(
                new ReplyDispatcher.Reply(Channel.PUBLIC, a, List.of("q1"), () -> done.add("2")));
        // Server stop: the scheduler discards its tasks and the plugin never runs them again.
        clock.tasks.clear();
        dispatcher.clear();
        assertEquals(List.of("a:l1"), sent);
        assertEquals(List.of("2"), done, "queued replies are released, the running one is simply lost");
    }

    @Test
    void droppableRepliesGoFirstWhenTheQueueOverflows() {
        UUID a = id('a');
        List<String> done = new ArrayList<>();
        dispatcher.submit(new ReplyDispatcher.Reply(Channel.PUBLIC, a, List.of("play", "more"), null));
        for (int i = 0; i < 5; i++) {
            String n = "real" + i;
            dispatcher.submit(
                    new ReplyDispatcher.Reply(Channel.PUBLIC, a, List.of(n), () -> done.add(n)));
        }
        for (int i = 0; i < 3; i++) {
            String n = "typing" + i;
            dispatcher.submit(
                    new ReplyDispatcher.Reply(
                            Channel.PUBLIC, a, List.of(n), () -> done.add(n), true));
        }
        clock.runAll();
        assertEquals(
                List.of("a:play", "a:more", "a:real0", "a:real1", "a:real2", "a:real3", "a:real4"),
                sent);
        assertTrue(done.containsAll(List.of("typing0", "typing1", "typing2")));
    }
}
