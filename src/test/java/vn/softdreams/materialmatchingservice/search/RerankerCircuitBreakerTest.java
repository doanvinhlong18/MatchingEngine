package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class RerankerCircuitBreakerTest {
    @Test
    void opensAfterConfiguredFailureRateAndClosesAfterHalfOpenSuccesses() {
        MaterialSearchProperties properties = new MaterialSearchProperties();
        properties.getReranker().setCircuitWindowSize(20);
        properties.getReranker().setCircuitMinimumCalls(10);
        properties.getReranker().setCircuitFailureRateThreshold(0.5d);
        properties.getReranker().setCircuitOpenDuration(Duration.ofSeconds(30));
        properties.getReranker().setCircuitHalfOpenCalls(3);
        MutableClock clock = new MutableClock();
        RerankerCircuitBreaker breaker = new RerankerCircuitBreaker(properties.getReranker(), clock);

        for (int i = 0; i < 5; i++) { assertThat(breaker.tryAcquire()).isTrue(); breaker.recordSuccess(); }
        for (int i = 0; i < 5; i++) { assertThat(breaker.tryAcquire()).isTrue(); breaker.recordFailure(); }

        assertThat(breaker.getState()).isEqualTo(RerankerCircuitBreaker.State.OPEN);
        assertThat(breaker.tryAcquire()).isFalse();

        clock.advance(Duration.ofSeconds(30));
        for (int i = 0; i < 3; i++) { assertThat(breaker.tryAcquire()).isTrue(); breaker.recordSuccess(); }

        assertThat(breaker.getState()).isEqualTo(RerankerCircuitBreaker.State.CLOSED);
        assertThat(breaker.tryAcquire()).isTrue();
    }

    @Test
    void halfOpenFailureReopensImmediately() {
        MaterialSearchProperties properties = new MaterialSearchProperties();
        properties.getReranker().setCircuitMinimumCalls(1);
        properties.getReranker().setCircuitFailureRateThreshold(1d);
        properties.getReranker().setCircuitOpenDuration(Duration.ofSeconds(1));
        MutableClock clock = new MutableClock();
        RerankerCircuitBreaker breaker = new RerankerCircuitBreaker(properties.getReranker(), clock);

        assertThat(breaker.tryAcquire()).isTrue(); breaker.recordFailure();
        clock.advance(Duration.ofSeconds(1));
        assertThat(breaker.tryAcquire()).isTrue(); breaker.recordFailure();

        assertThat(breaker.getState()).isEqualTo(RerankerCircuitBreaker.State.OPEN);
        assertThat(breaker.tryAcquire()).isFalse();
    }

    private static final class MutableClock extends Clock {
        private Instant instant = Instant.parse("2026-08-24T00:00:00Z");
        void advance(Duration duration) { instant = instant.plus(duration); }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }
}
