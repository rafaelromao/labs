package labs.pubsub;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class BrokerTest {

    @Test void slowConsumerAndDrain() {
        var b=new Broker<Integer>(2,1); var a=b.subscribe(); var c=b.subscribe();
        assertThrows(IllegalStateException.class,b::subscribe);
        assertEquals(new Broker.Delivery(2,0),b.publish(1));
        assertEquals(1,a.poll().orElseThrow());
        assertEquals(new Broker.Delivery(1,1),b.publish(2));
        c.unsubscribe(); c.unsubscribe(); assertTrue(c.isClosed());
        assertEquals(1,c.poll().orElseThrow()); assertTrue(c.poll().isEmpty());
        b.close(); b.close(); assertTrue(a.isClosed());
        assertEquals(2,a.poll().orElseThrow()); assertTrue(a.poll().isEmpty());
        assertThrows(IllegalStateException.class,()->b.publish(3));
    }

    @Test void workedExampleFromPage() {
        Broker<String> b = new Broker<>(2, 1);
        var s1 = b.subscribe();
        var s2 = b.subscribe();
        assertThrows(IllegalStateException.class, b::subscribe);
        assertEquals(new Broker.Delivery(2, 0), b.publish("m1"));
        assertEquals(Optional.of("m1"), s1.poll());
        assertEquals(new Broker.Delivery(1, 1), b.publish("m2"));
        assertEquals(Optional.of("m1"), s2.poll());
        assertTrue(s2.poll().isEmpty());
    }

    @Test void constructorRejectsNonPositiveLimits() {
        assertThrows(IllegalArgumentException.class, () -> new Broker<Integer>(0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Broker<Integer>(1, 0));
        assertThrows(IllegalArgumentException.class, () -> new Broker<Integer>(-3, 1));
        assertThrows(IllegalArgumentException.class, () -> new Broker<Integer>(1, -2));
        assertDoesNotThrow(() -> new Broker<Integer>(1, 1));
    }

    @Test void publishWithNoSubscribers() {
        Broker<String> b = new Broker<>(2, 2);
        assertEquals(new Broker.Delivery(0, 0), b.publish("x"));
        assertEquals(new Broker.Delivery(0, 0), b.publish("y"));
    }

    @Test void publishNullThrowsNpe() {
        Broker<String> b = new Broker<>(1, 1);
        var s = b.subscribe();
        assertThrows(NullPointerException.class, () -> b.publish(null));
        assertEquals(new Broker.Delivery(1, 0), b.publish("ok"));
        assertEquals(Optional.of("ok"), s.poll());
    }

    @Test void fullQueueDropsNewestKeepsOldest() {
        Broker<Integer> b = new Broker<>(1, 1);
        var s = b.subscribe();
        assertEquals(new Broker.Delivery(1, 0), b.publish(1));
        assertEquals(new Broker.Delivery(0, 1), b.publish(2));
        assertEquals(Optional.of(1), s.poll());
        assertTrue(s.poll().isEmpty());
    }

    @Test void deliveredPlusDroppedEqualsSubscriberCount() {
        Broker<Integer> b = new Broker<>(3, 2);
        var a = b.subscribe(); var c = b.subscribe(); var d = b.subscribe();
        assertEquals(new Broker.Delivery(3, 0), b.publish(1));
        assertEquals(new Broker.Delivery(3, 0), b.publish(2));
        assertEquals(new Broker.Delivery(0, 3), b.publish(3));
        a.poll(); c.poll(); d.poll();
        assertEquals(new Broker.Delivery(3, 0), b.publish(4));
    }

    @Test void singleSubscriberReceivesInOrder() {
        Broker<Integer> b = new Broker<>(1, 50);
        var s = b.subscribe();
        for (int i = 1; i <= 50; i++) {
            assertEquals(new Broker.Delivery(1, 0), b.publish(i));
        }
        for (int i = 1; i <= 50; i++) {
            assertEquals(Optional.of(i), s.poll());
        }
        assertTrue(s.poll().isEmpty());
    }

    @Test void emptyPollIsNotTerminal() {
        Broker<Integer> b = new Broker<>(1, 1);
        var s = b.subscribe();
        assertTrue(s.poll().isEmpty());
        assertFalse(s.isClosed());
        assertEquals(new Broker.Delivery(1, 0), b.publish(1));
        assertEquals(Optional.of(1), s.poll());
        assertTrue(s.poll().isEmpty());
        assertFalse(s.isClosed());
    }

    @Test void unsubscribeFreesSlot() {
        Broker<Integer> b = new Broker<>(1, 1);
        var s1 = b.subscribe();
        assertThrows(IllegalStateException.class, b::subscribe);
        s1.unsubscribe();
        assertTrue(s1.isClosed());
        var s2 = b.subscribe();
        assertEquals(new Broker.Delivery(1, 0), b.publish(9));
        assertEquals(Optional.of(9), s2.poll());
        assertEquals(new Broker.Delivery(1, 0), b.publish(10));
    }

    @Test void unsubscribeStopsDeliveryButQueuedMessagesDrain() {
        Broker<Integer> b = new Broker<>(2, 1);
        var slow = b.subscribe();
        var fast = b.subscribe();
        assertEquals(new Broker.Delivery(2, 0), b.publish(1));
        slow.unsubscribe();
        assertTrue(slow.isClosed());
        assertEquals(Optional.of(1), fast.poll());
        assertEquals(new Broker.Delivery(1, 0), b.publish(2));
        assertEquals(Optional.of(1), slow.poll());
        assertTrue(slow.poll().isEmpty());
        assertEquals(Optional.of(2), fast.poll());
        assertTrue(fast.poll().isEmpty());
        fast.unsubscribe();
        assertTrue(fast.isClosed());
        assertEquals(new Broker.Delivery(0, 0), b.publish(3));
    }

    @Test void closeClosesAllSubscriptionsButKeepsQueues() {
        Broker<Integer> b = new Broker<>(2, 2);
        var a = b.subscribe(); var c = b.subscribe();
        assertFalse(a.isClosed());
        assertFalse(c.isClosed());
        assertEquals(new Broker.Delivery(2, 0), b.publish(7));
        b.close();
        b.close();
        assertTrue(a.isClosed());
        assertTrue(c.isClosed());
        assertEquals(Optional.of(7), a.poll());
        assertEquals(Optional.of(7), c.poll());
        assertThrows(IllegalStateException.class, () -> b.publish(8));
        assertThrows(IllegalStateException.class, b::subscribe);
    }

    @Test void concurrentPublishersAllDelivered() throws Exception {
        Broker<Integer> b = new Broker<>(2, 10_000);
        var s = b.subscribe();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var f1 = pool.submit(() -> {
                int n = 0;
                for (int i = 0; i < 500; i++) { assertEquals(new Broker.Delivery(1, 0), b.publish(i)); n++; }
                return n;
            });
            var f2 = pool.submit(() -> {
                int n = 0;
                for (int i = 500; i < 1000; i++) { assertEquals(new Broker.Delivery(1, 0), b.publish(i)); n++; }
                return n;
            });
            assertEquals(500, f1.get(5, TimeUnit.SECONDS));
            assertEquals(500, f2.get(5, TimeUnit.SECONDS));
            int seen = 0;
            while (s.poll().isPresent()) seen++;
            assertEquals(1000, seen);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void publishUnsubscribeRaceStopsDelivery() throws Exception {
        Broker<Integer> b = new Broker<>(2, 5);
        var slow = b.subscribe();
        var other = b.subscribe();
        assertEquals(new Broker.Delivery(2, 0), b.publish(1));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            CountDownLatch go = new CountDownLatch(1);
            var pub = pool.submit(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                for (int i = 0; i < 200; i++) b.publish(i);
                return null;
            });
            go.countDown();
            slow.unsubscribe();
            assertTrue(slow.isClosed());
            pub.get(5, TimeUnit.SECONDS);
            while (slow.poll().isPresent()) { /* drain everything enqueued before the race */ }
            assertEquals(new Broker.Delivery(0, 1), b.publish(99));
            assertTrue(slow.poll().isEmpty());
        } finally {
            pool.shutdownNow();
        }
    }
}