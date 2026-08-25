package vn.softdreams.materialmatchingservice.search;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;

final class RerankerCircuitBreaker {
    enum State { CLOSED, OPEN, HALF_OPEN }

    private final int windowSize;
    private final int minimumCalls;
    private final double failureRateThreshold;
    private final Duration openDuration;
    private final int halfOpenCalls;
    private final Clock clock;
    private final Deque<Boolean> outcomes = new ArrayDeque<>();

    private State state = State.CLOSED;
    private long openUntilMillis;
    private int halfOpenPermits;
    private int halfOpenSuccesses;

    RerankerCircuitBreaker(MaterialSearchProperties.Reranker properties) {
        this(properties, Clock.systemUTC());
    }

    RerankerCircuitBreaker(MaterialSearchProperties.Reranker properties, Clock clock) {
        this.windowSize = Math.max(1, properties.getCircuitWindowSize());
        this.minimumCalls = Math.max(1, Math.min(windowSize, properties.getCircuitMinimumCalls()));
        this.failureRateThreshold = clamp(properties.getCircuitFailureRateThreshold());
        this.openDuration = positive(properties.getCircuitOpenDuration(), Duration.ofSeconds(30));
        this.halfOpenCalls = Math.max(1, properties.getCircuitHalfOpenCalls());
        this.clock = clock;
    }

    synchronized boolean tryAcquire() {
        if (state == State.OPEN) {
            if (clock.millis() < openUntilMillis) {
                return false;
            }
            state = State.HALF_OPEN;
            halfOpenPermits = 0;
            halfOpenSuccesses = 0;
        }
        if (state == State.HALF_OPEN) {
            if (halfOpenPermits >= halfOpenCalls) {
                return false;
            }
            halfOpenPermits++;
        }
        return true;
    }

    synchronized void recordSuccess() {
        if (state == State.HALF_OPEN) {
            halfOpenSuccesses++;
            if (halfOpenSuccesses >= halfOpenCalls) {
                close();
            }
        } else if (state == State.CLOSED) {
            record(false);
        }
    }

    synchronized void recordFailure() {
        if (state == State.HALF_OPEN) {
            open();
        } else if (state == State.CLOSED) {
            record(true);
            if (outcomes.size() >= minimumCalls && failureRate() >= failureRateThreshold) {
                open();
            }
        }
    }

    synchronized State getState() {
        return state == State.OPEN && clock.millis() >= openUntilMillis ? State.HALF_OPEN : state;
    }

    private void record(boolean failed) {
        outcomes.addLast(failed);
        while (outcomes.size() > windowSize) {
            outcomes.removeFirst();
        }
    }

    private double failureRate() {
        int failures = 0;
        for (Boolean outcome : outcomes) {
            if (Boolean.TRUE.equals(outcome)) {
                failures++;
            }
        }
        return failures / (double) outcomes.size();
    }

    private void open() {
        state = State.OPEN;
        openUntilMillis = clock.millis() + openDuration.toMillis();
        halfOpenPermits = 0;
        halfOpenSuccesses = 0;
    }

    private void close() {
        state = State.CLOSED;
        outcomes.clear();
        halfOpenPermits = 0;
        halfOpenSuccesses = 0;
    }

    private static double clamp(double value) { return Math.max(0d, Math.min(1d, value)); }
    private static Duration positive(Duration value, Duration fallback) {
        return value == null || value.isZero() || value.isNegative() ? fallback : value;
    }
}
