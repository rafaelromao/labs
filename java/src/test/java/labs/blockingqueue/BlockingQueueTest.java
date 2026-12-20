package labs.blockingqueue;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class BlockingQueueTest {

    private static void awaitBlocked(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            Thread.State state = thread.getState();
            if (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING) {
                return;
            }
            Thread.yield();
        }
        fail("thread never blocked: " + thread.getState());
    }

    private static Thread startThread(Runnable body) {
        Thread thread = new Thread(body);
        thread.start();
        return thread;
    }

    @Test
    @Timeout(5)
    void drainsInOrderAfterClose() throws Exception {
        var queue = new BlockingQueue<Integer>(2);
        queue.put(1); queue.put(2); queue.close(); queue.close();
        assertEquals(1, queue.take().orElseThrow());
        assertEquals(2, queue.take().orElseThrow());
        assertTrue(queue.take().isEmpty());
        assertThrows(IllegalStateException.class, () -> queue.put(3));
    }

    @Test
    @Timeout(5)
    void closeReleasesProducer() throws Exception {
        var queue = new BlockingQueue<Integer>(1);
        queue.put(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = executor.submit(() -> assertThrows(IllegalStateException.class, () -> queue.put(2)));
            queue.close();
            result.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    @Timeout(5)
    void rejectsInvalidCapacityAndNull() {
        assertThrows(IllegalArgumentException.class, () -> new BlockingQueue<Integer>(0));
        var queue = new BlockingQueue<Integer>(1);
        assertThrows(NullPointerException.class, () -> queue.put(null));
    }

    @Test
    @Timeout(5)
    void constructorRejectsEveryNonPositiveCapacity() throws InterruptedException {
        assertThrows(IllegalArgumentException.class, () -> new BlockingQueue<Integer>(0));
        assertThrows(IllegalArgumentException.class, () -> new BlockingQueue<Integer>(-1));
        assertThrows(IllegalArgumentException.class, () -> new BlockingQueue<Integer>(Integer.MIN_VALUE));
        var queue = new BlockingQueue<Integer>(1);
        queue.put(1);
        assertEquals(1, queue.take().orElseThrow());
    }

    @Test
    @Timeout(5)
    void putNullThrowsAndLeavesQueueUsable() throws InterruptedException {
        var queue = new BlockingQueue<Integer>(2);
        assertThrows(NullPointerException.class, () -> queue.put(null));
        queue.put(7);
        assertEquals(7, queue.take().orElseThrow());
        queue.close();
        assertTrue(queue.take().isEmpty());
    }

    @Test
    @Timeout(5)
    void fifoOrderWithinCapacity() throws Exception {
        var queue = new BlockingQueue<Integer>(3);
        queue.put(1);
        queue.put(2);
        queue.put(3);
        assertEquals(1, queue.take().orElseThrow());
        assertEquals(2, queue.take().orElseThrow());
        assertEquals(3, queue.take().orElseThrow());
    }

    @Test
    @Timeout(5)
    void workedExamplePutBlocksWhenFullAndWakesOnTake() throws Exception {
        var queue = new BlockingQueue<String>(2);
        queue.put("a");
        queue.put("b");
        var thrown = new AtomicReference<Throwable>();
        var producer = startThread(() -> {
            try {
                queue.put("c");
            } catch (InterruptedException e) {
                thrown.set(e);
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        awaitBlocked(producer);
        assertEquals("a", queue.take().orElseThrow());
        producer.join(5000);
        assertFalse(producer.isAlive());
        assertNull(thrown.get());
        assertEquals("b", queue.take().orElseThrow());
        assertEquals("c", queue.take().orElseThrow());
        queue.close();
        assertTrue(queue.take().isEmpty());
        assertTrue(queue.take().isEmpty());
        assertThrows(IllegalStateException.class, () -> queue.put("d"));
    }

    @Test
    @Timeout(5)
    void capacityOneBlocksAndUnblocksOnBothSides() throws Exception {
        var queue = new BlockingQueue<Integer>(1);
        queue.put(1);
        var thrown = new AtomicReference<Throwable>();
        var producer = startThread(() -> {
            try {
                queue.put(2);
            } catch (InterruptedException e) {
                thrown.set(e);
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        awaitBlocked(producer);
        assertEquals(1, queue.take().orElseThrow());
        producer.join(5000);
        assertFalse(producer.isAlive());
        assertNull(thrown.get());
        assertEquals(2, queue.take().orElseThrow());
    }

    @Test
    @Timeout(5)
    void takeBlocksUntilPutArrives() throws Exception {
        var queue = new BlockingQueue<Integer>(1);
        var results = new ConcurrentLinkedQueue<Optional<Integer>>();
        var consumer = startThread(() -> {
            try {
                results.add(queue.take());
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        });
        awaitBlocked(consumer);
        queue.put(42);
        consumer.join(5000);
        assertFalse(consumer.isAlive());
        assertEquals(Optional.of(42), results.poll());
    }

    @Test
    @Timeout(5)
    void takeBlocksUntilCloseAndWakesWithEmpty() throws Exception {
        var queue = new BlockingQueue<Integer>(1);
        var results = new ConcurrentLinkedQueue<Optional<Integer>>();
        var consumer = startThread(() -> {
            try {
                results.add(queue.take());
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        });
        awaitBlocked(consumer);
        queue.close();
        consumer.join(5000);
        assertFalse(consumer.isAlive());
        assertEquals(Optional.empty(), results.poll());
    }

    @Test
    @Timeout(5)
    void closeWakesEveryBlockedProducerAndAddsNothing() throws Exception {
        var queue = new BlockingQueue<Integer>(1);
        queue.put(1);
        var failures = Collections.synchronizedList(new ArrayList<Throwable>());
        List<Thread> producers = new ArrayList<>();
        for (int i = 2; i <= 4; i++) {
            final int value = i;
            var producer = startThread(() -> {
                try {
                    queue.put(value);
                    failures.add(new AssertionError("put on closed queue must throw"));
                } catch (IllegalStateException expected) {
                    // correct
                } catch (Throwable t) {
                    failures.add(t);
                }
            });
            producers.add(producer);
        }
        for (Thread producer : producers) {
            awaitBlocked(producer);
        }
        queue.close();
        for (Thread producer : producers) {
            producer.join(5000);
            assertFalse(producer.isAlive());
        }
        assertEquals(List.of(), failures);
        assertEquals(1, queue.take().orElseThrow());
        assertTrue(queue.take().isEmpty());
    }

    @Test
    @Timeout(5)
    void putAfterCloseRejectedWhetherOpenOrDrained() throws Exception {
        var empty = new BlockingQueue<Integer>(1);
        empty.close();
        assertThrows(IllegalStateException.class, () -> empty.put(1));
        assertTrue(empty.take().isEmpty());
        assertThrows(IllegalStateException.class, () -> empty.put(1));

        var filled = new BlockingQueue<Integer>(1);
        filled.put(1);
        filled.close();
        assertThrows(IllegalStateException.class, () -> filled.put(2));
        assertEquals(1, filled.take().orElseThrow());
        assertTrue(filled.take().isEmpty());
    }

    @Test
    @Timeout(5)
    void interruptedBlockedPutThrowsAndKeepsQueueUsable() throws Exception {
        var queue = new BlockingQueue<Integer>(1);
        queue.put(1);
        var thrown = new AtomicReference<Throwable>();
        var producer = startThread(() -> {
            try {
                queue.put(2);
                thrown.set(new AssertionError("put did not throw"));
            } catch (InterruptedException e) {
                thrown.set(e);
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        awaitBlocked(producer);
        producer.interrupt();
        producer.join(5000);
        assertFalse(producer.isAlive());
        assertInstanceOf(InterruptedException.class, thrown.get());
        assertEquals(1, queue.take().orElseThrow());
        queue.put(2);
        assertEquals(2, queue.take().orElseThrow());
    }

    @Test
    @Timeout(5)
    void interruptedBlockedTakeThrowsAndKeepsQueueUsable() throws Exception {
        var queue = new BlockingQueue<Integer>(1);
        var thrown = new AtomicReference<Throwable>();
        var consumer = startThread(() -> {
            try {
                queue.take();
                thrown.set(new AssertionError("take did not throw"));
            } catch (InterruptedException e) {
                thrown.set(e);
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        awaitBlocked(consumer);
        consumer.interrupt();
        consumer.join(5000);
        assertFalse(consumer.isAlive());
        assertInstanceOf(InterruptedException.class, thrown.get());
        queue.put(5);
        assertEquals(5, queue.take().orElseThrow());
    }

    @Test
    @Timeout(5)
    void producersAndConsumersExchangeAllItems() throws Exception {
        var queue = new BlockingQueue<Integer>(5);
        int perProducer = 200;
        var collected = new ConcurrentLinkedQueue<Integer>();
        var consumerDone = new CountDownLatch(2);
        List<Thread> consumers = new ArrayList<>();
        for (int c = 0; c < 2; c++) {
            var consumer = startThread(() -> {
                try {
                    while (true) {
                        Optional<Integer> value = queue.take();
                        if (value.isEmpty()) {
                            break;
                        }
                        collected.add(value.get());
                    }
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                } finally {
                    consumerDone.countDown();
                }
            });
            consumers.add(consumer);
        }
        List<Thread> producers = new ArrayList<>();
        for (int p = 0; p < 2; p++) {
            int base = p * perProducer;
            var producer = startThread(() -> {
                try {
                    for (int i = 1; i <= perProducer; i++) {
                        queue.put(base + i);
                    }
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            });
            producers.add(producer);
        }
        for (Thread producer : producers) {
            producer.join(5000);
            assertFalse(producer.isAlive());
        }
        queue.close();
        assertTrue(consumerDone.await(5, TimeUnit.SECONDS));
        for (Thread consumer : consumers) {
            consumer.join(5000);
            assertFalse(consumer.isAlive());
        }
        assertEquals(2 * perProducer, collected.size());
        for (int i = 1; i <= 2 * perProducer; i++) {
            assertTrue(collected.contains(i), "missing value " + i);
        }
    }
}