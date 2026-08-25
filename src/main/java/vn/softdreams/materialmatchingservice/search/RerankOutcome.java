package vn.softdreams.materialmatchingservice.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class RerankOutcome {
    private final List<Double> scores;
    private final String failureReason;

    private RerankOutcome(List<Double> scores, String failureReason) {
        this.scores = scores == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(scores));
        this.failureReason = failureReason;
    }

    public static RerankOutcome success(List<Double> scores) { return new RerankOutcome(scores, null); }
    public static RerankOutcome failure(String reason) { return new RerankOutcome(null, reason == null ? "unknown" : reason); }
    public boolean isSuccess() { return failureReason == null; }
    public List<Double> getScores() { return scores; }
    public String getFailureReason() { return failureReason; }
}
