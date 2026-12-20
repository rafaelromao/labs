package labs.ratelimiter;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class RateLimiterTest {
    private static final long SEC = 1_000_000_000L;

    @Timeout(5)
    @Test void burstRefillAndCardinality() {
        var now = new AtomicLong();
        var limiter = new RateLimiter(2, 2, 1, Duration.ofMinutes(1), now::get);
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("a"));
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("a"));
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("a"));
        now.set(500_000_000);
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("a"));
        assertEquals(RateLimiter.Result.CLIENT_LIMIT, limiter.allow("b"));
        now.addAndGet(Duration.ofMinutes(1).toNanos());
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("b"));
    }

    @Timeout(5)
    @Test void concurrentAdmission() throws Exception {
        var limiter = new RateLimiter(1, 5, 1, Duration.ofMinutes(1), () -> 0L);
        int allowed = 0;
        try (var executor = Executors.newFixedThreadPool(8)) {
            var futures = new ArrayList<java.util.concurrent.Future<RateLimiter.Result>>();
            for (int i = 0; i < 100; i++) futures.add(executor.submit(() -> limiter.allow("a")));
            for (var future : futures) if (future.get() == RateLimiter.Result.ALLOWED) allowed++;
        }
        assertEquals(5, allowed);
    }

    @Timeout(5)
    @Test void firstSightGetsFullBurst() {
        var now = new AtomicLong();
        var limiter = new RateLimiter(1, 3, 1, Duration.ofMinutes(1), now::get);
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("x"));
    }

    @Timeout(5)
    @Test void workedExample() {
        // Page example: rate = 1/s, burst = 2.
        var now = new AtomicLong();
        var limiter = new RateLimiter(1, 2, 1, Duration.ofMinutes(1), now::get);
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x")); // 1 left
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x")); // 0 left
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("x"));
        now.set((long) (0.5 * SEC));
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("x")); // refilled to 0.5
        now.set((long) (1.5 * SEC));
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x")); // 0.5 + 1.0 = 1.5 -> 0.5 left
        // With maxClients = 1, allow(y) while x is still tracked -> CLIENT_LIMIT.
        now.set(0);
        var capped = new RateLimiter(1, 2, 1, Duration.ofMinutes(1), () -> 0L);
        capped.allow("x");
        assertEquals(RateLimiter.Result.CLIENT_LIMIT, capped.allow("y"));
    }

    @Timeout(5)
    @Test void halfTokenClockAdvanceVariation() {
        // rate = 2/s, burst = 2: deny several requests between half-token advances.
        var now = new AtomicLong();
        var limiter = new RateLimiter(2, 2, 1, Duration.ofMinutes(1), now::get);
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("a"));
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("a"));
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("a"));
        now.addAndGet((long) (0.1 * SEC)); // 0.2 tokens
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("a"));
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("a")); // denial keeps credit
        now.addAndGet((long) (0.15 * SEC)); // 0.5 tokens
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("a"));
        now.addAndGet((long) (0.35 * SEC)); // 1.0 tokens -> spendable
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("a"));
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("a"));
    }

    @Timeout(5)
    @Test void refillNeverExceedsBurst() {
        var now = new AtomicLong();
        var limiter = new RateLimiter(1000, 3, 1, Duration.ofMinutes(1), now::get);
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x")); // t=0, drain the bucket
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("x"));
        now.set(10 * SEC); // 10s idle would mint 10000 tokens; refill must cap at burst = 3
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("x"));
    }

    @Timeout(5)
    @Test void deniedRequestsUpdateLastActivity() {
        // burst = 1, rate = 0.1/s, idle = 2s.
        var now = new AtomicLong();
        var limiter = new RateLimiter(0.1, 1, 1, Duration.ofSeconds(2), now::get);
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x")); // t=0, tokens 0
        now.set((long) (1.9 * SEC));
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("x")); // 0.19 tokens
        now.set((long) (3.5 * SEC)); // 1.6s since denial < idle: still tracked, 0.35 tokens
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("x"));
        // Had the denial not updated last activity, x would already be evicted at t=3.5.
    }

    @Timeout(5)
    @Test void idleBoundaryIsInclusive() {
        // Client is dropped when last call was AT LEAST idle ago.
        var now = new AtomicLong();
        var limiter = new RateLimiter(0.0001, 1, 1, Duration.ofSeconds(1), now::get);
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x")); // t=0, tokens 0
        now.set(SEC - 1); // 1ns before idle: x still tracked, so its slot is not free
        assertEquals(RateLimiter.Result.CLIENT_LIMIT, limiter.allow("y"));
        now.set(SEC); // x idle-evicted exactly at the boundary; returns with full bucket
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x"));
    }

    @Timeout(5)
    @Test void idleEvictionFreesSlotAndRestoresFullBucket() {
        // Step 5: advance to the idle boundary to reclaim the old identity and admit a new one.
        var now = new AtomicLong();
        var limiter = new RateLimiter(1, 1, 1, Duration.ofSeconds(1), now::get);
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("x"));
        now.set(500_000_000L); // still tracked, slot taken
        assertEquals(RateLimiter.Result.CLIENT_LIMIT, limiter.allow("y"));
        now.set(SEC); // x idle-evicted exactly at the boundary
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("y")); // new identity, full bucket
    }

    @Timeout(5)
    @Test void clientLimitDoesNotEvictTrackedClient() {
        var now = new AtomicLong();
        var limiter = new RateLimiter(1, 1, 1, Duration.ofMinutes(1), now::get);
        assertEquals(RateLimiter.Result.ALLOWED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.CLIENT_LIMIT, limiter.allow("y"));
        now.set(500_000_000L); // x still tracked (last call now), y never created
        assertEquals(RateLimiter.Result.LIMITED, limiter.allow("x"));
        assertEquals(RateLimiter.Result.CLIENT_LIMIT, limiter.allow("y"));
    }

    @Timeout(5)
    @Test void clockMovingBackwardsThrowsIllegalState() {
        var now = new AtomicLong();
        var limiter = new RateLimiter(1, 1, 1, Duration.ofMinutes(1), now::get);
        limiter.allow("x");
        now.set(-1);
        assertThrows(IllegalStateException.class, () -> limiter.allow("x"));
    }

    @Timeout(5)
    @Test void invalidConfigurationThrowsIllegalArgument() {
        Duration ok = Duration.ofSeconds(1);
        LongSupplier okClock = () -> 0L;
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(0, 1, 1, ok, okClock));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(-0.5, 1, 1, ok, okClock));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(Double.NaN, 1, 1, ok, okClock));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(Double.POSITIVE_INFINITY, 1, 1, ok, okClock));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(1, 0, 1, ok, okClock));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(1, -1, 1, ok, okClock));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(1, 1, 0, ok, okClock));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(1, 1, -1, ok, okClock));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(1, 1, 1, Duration.ZERO, okClock));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(1, 1, 1, Duration.ofSeconds(-1), okClock));
        // Valid minimal configuration is accepted.
        assertDoesNotThrow(() -> new RateLimiter(0.1, 1, 1, Duration.ofMillis(1), okClock));
    }
}