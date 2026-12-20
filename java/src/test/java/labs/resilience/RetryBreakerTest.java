package labs.resilience;
import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntToLongFunction;
import org.junit.jupiter.api.Test;
@org.junit.jupiter.api.Timeout(5)
class RetryBreakerTest{
    /** Records every delay handed to the sleeper, in order, without sleeping. */
    private static final class RecordingSleeper implements RetryBreaker.Sleeper{
        final List<Long> delays=new ArrayList<>();
        @Override public void sleep(long nanos){delays.add(nanos);}
    }

    @Test void boundedRetryAndRecovery()throws Exception{
        var now=new AtomicLong();var calls=new AtomicInteger();var b=new RetryBreaker(2,100,now::get);
        assertThrows(RetryBreaker.OpenCircuit.class,()->b.execute(5,()->{calls.incrementAndGet();throw new IllegalStateException();},e->true,n->0,()->false,n->{}));
        assertEquals(2,calls.get());now.set(100);
        assertEquals(7,b.execute(1,()->7,e->false,n->0,()->false,n->{}));
    }

    @Test void cancellationSkipsAttempt(){
        var b=new RetryBreaker(1,100,()->0L);
        assertThrows(java.util.concurrent.CancellationException.class,()->b.execute(1,()->{fail("ran");return 0;},e->false,n->0,()->true,n->{}));
    }

    @Test void successResetsConsecutiveFailureCount()throws Exception{
        var b=new RetryBreaker(2,100,()->0L);var calls=new AtomicInteger();
        Callable<Integer> fail=()->{calls.incrementAndGet();throw new IllegalStateException("boom");};
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        b.execute(1,()->{calls.incrementAndGet();return 0;},e->false,n->0L,()->false,n->{});
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertThrows(RetryBreaker.OpenCircuit.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertEquals(4,calls.get());
    }

    @Test void opensExactlyAtThresholdNotOneBefore()throws Exception{
        var b=new RetryBreaker(3,100,()->0L);var calls=new AtomicInteger();
        Callable<Integer> fail=()->{calls.incrementAndGet();throw new IllegalStateException("boom");};
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertEquals(9,b.execute(1,()->{calls.incrementAndGet();return 9;},e->false,n->0L,()->false,n->{}));
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertThrows(RetryBreaker.OpenCircuit.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertEquals(6,calls.get());
    }

    @Test void retriesAreObservedAndCanOpenCircuitMidCall()throws Exception{
        var b=new RetryBreaker(2,100,()->0L);var calls=new AtomicInteger();var sleeps=new RecordingSleeper();
        assertThrows(IllegalStateException.class,()->b.execute(2,()->{calls.incrementAndGet();throw new IllegalStateException("boom");},e->true,n->0L,()->false,sleeps));
        assertEquals(2,calls.get());
        assertEquals(List.of(0L),sleeps.delays);
        assertThrows(RetryBreaker.OpenCircuit.class,()->b.execute(2,()->{calls.incrementAndGet();return 0;},e->true,n->0L,()->false,sleeps));
        assertEquals(2,calls.get());
        assertEquals(1,sleeps.delays.size());
    }

    @Test void openCircuitRejectsFastWithoutRetryOrSleep()throws Exception{
        var b=new RetryBreaker(1,100,()->0L);var calls=new AtomicInteger();var sleeps=new RecordingSleeper();
        assertThrows(IllegalStateException.class,()->b.execute(1,()->{calls.incrementAndGet();throw new IllegalStateException("boom");},e->true,n->7L,()->false,sleeps));
        assertThrows(RetryBreaker.OpenCircuit.class,()->b.execute(5,()->{calls.incrementAndGet();return 0;},e->true,n->7L,()->false,sleeps));
        assertEquals(1,calls.get());
        assertTrue(sleeps.delays.isEmpty());
    }

    @Test void retrySucceedsSleepingBackoffOfFailedAttempt()throws Exception{
        var b=new RetryBreaker(5,100,()->0L);var calls=new AtomicInteger();var sleeps=new RecordingSleeper();
        var backoffCalls=new ArrayList<Integer>();
        IntToLongFunction backoff=n->{backoffCalls.add(n);return n*100L;};
        assertEquals(42,b.execute(3,()->{int c=calls.incrementAndGet();if(c<3)throw new TimeoutException("flaky");return 42;},e->e instanceof TimeoutException,backoff,()->false,sleeps));
        assertEquals(3,calls.get());
        assertEquals(List.of(1,2),backoffCalls);
        assertEquals(List.of(100L,200L),sleeps.delays);
    }

    @Test void lastAttemptFailureIsRethrownWithoutRetry()throws Exception{
        var b=new RetryBreaker(5,100,()->0L);var calls=new AtomicInteger();var sleeps=new RecordingSleeper();
        assertThrows(IllegalStateException.class,()->b.execute(2,()->{calls.incrementAndGet();throw new IllegalStateException("boom");},e->true,n->n*10L,()->false,sleeps));
        assertEquals(2,calls.get());
        assertEquals(List.of(10L),sleeps.delays);
    }

    @Test void nonRetryableFailureIsRethrownWithoutRetry()throws Exception{
        var b=new RetryBreaker(5,100,()->0L);var calls=new AtomicInteger();var sleeps=new RecordingSleeper();
        var backoffCalls=new ArrayList<Integer>();
        var original=new IllegalStateException("declined");
        assertSame(original,assertThrows(IllegalStateException.class,()->b.execute(3,()->{calls.incrementAndGet();throw original;},e->false,n->{backoffCalls.add(n);return 0L;},()->false,sleeps)));
        assertEquals(1,calls.get());
        assertTrue(backoffCalls.isEmpty());
        assertTrue(sleeps.delays.isEmpty());
    }

    @Test void singleAttemptFailureNeverRetriesOrSleeps()throws Exception{
        var b=new RetryBreaker(5,100,()->0L);var calls=new AtomicInteger();var sleeps=new RecordingSleeper();
        var backoffCalls=new ArrayList<Integer>();
        assertThrows(IllegalStateException.class,()->b.execute(1,()->{calls.incrementAndGet();throw new IllegalStateException("boom");},e->true,n->{backoffCalls.add(n);return 0L;},()->false,sleeps));
        assertEquals(1,calls.get());
        assertTrue(backoffCalls.isEmpty());
        assertTrue(sleeps.delays.isEmpty());
    }

    @Test void nonPositiveAttemptsRejectedWithoutCallingTask()throws Exception{
        var b=new RetryBreaker(2,100,()->0L);var calls=new AtomicInteger();
        assertThrows(IllegalArgumentException.class,()->b.execute(0,()->{calls.incrementAndGet();return 0;},e->true,n->0L,()->false,n->{}));
        assertThrows(IllegalArgumentException.class,()->b.execute(-1,()->{calls.incrementAndGet();return 0;},e->true,n->0L,()->false,n->{}));
        assertEquals(0,calls.get());
    }

    @Test void negativeBackoffDelayRejectedWithoutSleep()throws Exception{
        var b=new RetryBreaker(5,100,()->0L);var calls=new AtomicInteger();var sleeps=new RecordingSleeper();
        assertThrows(IllegalArgumentException.class,()->b.execute(2,()->{calls.incrementAndGet();throw new IllegalStateException("boom");},e->true,n->-1L,()->false,sleeps));
        assertEquals(1,calls.get());
        assertTrue(sleeps.delays.isEmpty());
    }

    @Test void cancellationBeforeFirstAttemptSkipsTaskAndLeavesBreakerClosed()throws Exception{
        var b=new RetryBreaker(2,100,()->0L);var calls=new AtomicInteger();
        assertThrows(java.util.concurrent.CancellationException.class,()->b.execute(3,()->{calls.incrementAndGet();return 0;},e->true,n->0L,()->true,n->{}));
        assertEquals(0,calls.get());
        assertEquals(7,b.execute(1,()->7,e->true,n->0L,()->false,n->{}));
    }

    @Test void cancellationBetweenRetriesStopsLoop()throws Exception{
        var b=new RetryBreaker(5,100,()->0L);var calls=new AtomicInteger();var sleeps=new RecordingSleeper();
        boolean[] flags={false,true};var idx=new AtomicInteger();
        assertThrows(java.util.concurrent.CancellationException.class,()->b.execute(3,()->{calls.incrementAndGet();throw new IllegalStateException("boom");},e->true,n->100L,()->flags[Math.min(idx.getAndIncrement(),flags.length-1)],sleeps));
        assertEquals(1,calls.get());
        assertEquals(List.of(100L),sleeps.delays);
    }

    @Test void interruptIsRethrownAndRestoresFlagWithoutRetry()throws Exception{
        var b=new RetryBreaker(5,100,()->0L);var calls=new AtomicInteger();var sleeps=new RecordingSleeper();
        var boom=new InterruptedException("stop");
        try{
            assertSame(boom,assertThrows(InterruptedException.class,()->b.execute(3,()->{calls.incrementAndGet();throw boom;},e->true,n->0L,()->false,sleeps)));
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1,calls.get());
            assertTrue(sleeps.delays.isEmpty());
        }finally{Thread.interrupted();}
    }

    @Test void openRejectsUntilExactlyCooldownElapsed()throws Exception{
        var now=new AtomicLong();var b=new RetryBreaker(1,100,now::get);var calls=new AtomicInteger();
        assertThrows(IllegalStateException.class,()->b.execute(1,()->{calls.incrementAndGet();throw new IllegalStateException("boom");},e->true,n->0L,()->false,n->{}));
        now.set(99);
        assertThrows(RetryBreaker.OpenCircuit.class,()->b.execute(1,()->{calls.incrementAndGet();return 0;},e->true,n->0L,()->false,n->{}));
        assertEquals(1,calls.get());
        now.set(100);
        assertEquals("probe",b.execute(1,()->{calls.incrementAndGet();return "probe";},e->true,n->0L,()->false,n->{}));
        assertEquals(2,calls.get());
    }

    @Test void failedProbeOpensForAnotherFullCooldown()throws Exception{
        var now=new AtomicLong();var b=new RetryBreaker(2,100,now::get);var calls=new AtomicInteger();
        Callable<Integer> fail=()->{calls.incrementAndGet();throw new IllegalStateException("boom");};
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        now.set(100);
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        now.set(199);
        assertThrows(RetryBreaker.OpenCircuit.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertEquals(3,calls.get());
        now.set(200);
        assertEquals("probe",b.execute(1,()->{calls.incrementAndGet();return "probe";},e->false,n->0L,()->false,n->{}));
        assertEquals(4,calls.get());
    }

    @Test void halfOpenAdmitsExactlyOneProbeAtCooldownBoundary()throws Exception{
        var now=new AtomicLong();var b=new RetryBreaker(2,100,now::get);var calls=new AtomicInteger();
        Callable<Integer> fail=()->{calls.incrementAndGet();throw new IllegalStateException("boom");};
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        now.set(100);
        var started=new CountDownLatch(1);var release=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try{
            Future<String> probe=pool.submit(()->b.execute(1,()->{calls.incrementAndGet();started.countDown();release.await();return "probe";},e->true,n->0L,()->false,n->{}));
            assertTrue(started.await(5,TimeUnit.SECONDS));
            assertThrows(RetryBreaker.OpenCircuit.class,()->b.execute(1,()->{calls.incrementAndGet();return 0;},e->true,n->0L,()->false,n->{}));
            assertEquals(3,calls.get());
            release.countDown();
            assertEquals("probe",probe.get(5,TimeUnit.SECONDS));
        }finally{pool.shutdownNow();}
        assertEquals(3,calls.get());
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertEquals(5,calls.get());
        assertThrows(RetryBreaker.OpenCircuit.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
        assertEquals(5,calls.get());
    }

    @Test void staleSuccessAfterOpenIsIgnored()throws Exception{
        var b=new RetryBreaker(2,100,()->0L);var calls=new AtomicInteger();
        var started=new CountDownLatch(1);var release=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try{
            Future<String> slow=pool.submit(()->b.execute(1,()->{calls.incrementAndGet();started.countDown();release.await();return "slow";},e->true,n->0L,()->false,n->{}));
            assertTrue(started.await(5,TimeUnit.SECONDS));
            Callable<Integer> fail=()->{calls.incrementAndGet();throw new IllegalStateException("boom");};
            assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
            assertThrows(IllegalStateException.class,()->b.execute(1,fail,e->false,n->0L,()->false,n->{}));
            release.countDown();
            assertEquals("slow",slow.get(5,TimeUnit.SECONDS));
            assertThrows(RetryBreaker.OpenCircuit.class,()->b.execute(1,()->{calls.incrementAndGet();return 0;},e->true,n->0L,()->false,n->{}));
            assertEquals(3,calls.get());
        }finally{pool.shutdownNow();}
    }

    @Test void staleFailureAfterFullRecoveryIsIgnored()throws Exception{
        var now=new AtomicLong();var b=new RetryBreaker(1,100,now::get);var calls=new AtomicInteger();
        var started=new CountDownLatch(1);var release=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try{
            Future<String> late=pool.submit(()->b.execute(1,()->{calls.incrementAndGet();started.countDown();release.await();throw new IllegalStateException("late");},e->true,n->0L,()->false,n->{}));
            assertTrue(started.await(5,TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class,()->b.execute(1,()->{calls.incrementAndGet();throw new IllegalStateException("boom");},e->true,n->0L,()->false,n->{}));
            now.set(100);
            assertThrows(IllegalStateException.class,()->b.execute(1,()->{calls.incrementAndGet();throw new IllegalStateException("boom");},e->true,n->0L,()->false,n->{}));
            now.set(200);
            assertEquals("ok",b.execute(1,()->{calls.incrementAndGet();return "ok";},e->true,n->0L,()->false,n->{}));
            release.countDown();
            assertThrows(java.util.concurrent.ExecutionException.class,()->late.get(5,TimeUnit.SECONDS));
            assertEquals("ok",b.execute(1,()->{calls.incrementAndGet();return "ok";},e->true,n->0L,()->false,n->{}));
            assertEquals(5,calls.get());
        }finally{pool.shutdownNow();}
    }

    @Test void constructorRejectsNonPositiveThresholdAndCooldown(){
        assertThrows(IllegalArgumentException.class,()->new RetryBreaker(0,100,()->0L));
        assertThrows(IllegalArgumentException.class,()->new RetryBreaker(-1,100,()->0L));
        assertThrows(IllegalArgumentException.class,()->new RetryBreaker(2,0,()->0L));
        assertThrows(IllegalArgumentException.class,()->new RetryBreaker(2,-5,()->0L));
        assertDoesNotThrow(()->new RetryBreaker(1,1,()->0L));
    }
}
