package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PlayerNamesTest {

    private final ExecutorService async =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "test-async");
                        t.setDaemon(true);
                        return t;
                    });
    private final UUID online = UUID.randomUUID();
    private final UUID offline = UUID.randomUUID();
    private final UUID unknown = UUID.randomUUID();
    private final AtomicReference<Thread> cacheThread = new AtomicReference<>();
    private final List<UUID> cacheCalls = new java.util.concurrent.CopyOnWriteArrayList<>();

    private final PlayerNames names =
            new PlayerNames(
                    new PlayerNames.Source() {
                        @Override
                        public String online(UUID id) {
                            return id.equals(online) ? "Max" : null;
                        }

                        @Override
                        public String cached(UUID id) {
                            cacheThread.set(Thread.currentThread());
                            cacheCalls.add(id);
                            return id.equals(offline) ? "Anna" : null;
                        }
                    },
                    async);

    @AfterEach
    void stop() {
        async.shutdownNow();
    }

    @Test
    void offlinePlayersAreNotResolvedOnTheCallingThread() throws Exception {
        CompletableFuture<String> f = names.name(offline);
        assertEquals("Anna", f.get(5, TimeUnit.SECONDS));
        assertNotEquals(Thread.currentThread(), cacheThread.get());
        assertEquals("test-async", cacheThread.get().getName());
    }

    @Test
    void theCallerIsNotBlockedByASlowLookup() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        PlayerNames slow =
                new PlayerNames(
                        new PlayerNames.Source() {
                            @Override
                            public String online(UUID id) {
                                return null;
                            }

                            @Override
                            public String cached(UUID id) {
                                try {
                                    release.await(10, TimeUnit.SECONDS);
                                } catch (InterruptedException ignored) {
                                }
                                return "Spaet";
                            }
                        },
                        async);
        CompletableFuture<String> f = slow.name(offline);
        assertTrue(!f.isDone(), "name() must return before the lookup finished");
        release.countDown();
        assertEquals("Spaet", f.get(5, TimeUnit.SECONDS));
    }

    @Test
    void onlinePlayersAreLookedUpDirectlyWithoutTheCache() throws Exception {
        assertEquals("Max", names.name(online).get(5, TimeUnit.SECONDS));
        assertTrue(cacheCalls.isEmpty());
    }

    @Test
    void unknownPlayersFallBackToTheUuid() throws Exception {
        assertEquals(unknown.toString(), names.name(unknown).get(5, TimeUnit.SECONDS));
    }

    @Test
    void namesKeepTheOrder() throws Exception {
        assertEquals(
                List.of("Max", "Anna", unknown.toString()),
                names.names(List.of(online, offline, unknown)).get(5, TimeUnit.SECONDS));
    }
}
