package vn.softdreams.materialmatchingservice.search;

import java.util.Collections;
import java.util.List;

public class JointMatchOutcome {
    private final List<Double> probabilities;
    private final List<Double> logits;
    private final int selectedIndex;
    private final String failureReason;
    private JointMatchOutcome(List<Double> logits, List<Double> probabilities, int selectedIndex, String failureReason) {
        this.logits = logits == null ? Collections.emptyList() : List.copyOf(logits);
        this.probabilities = probabilities == null ? Collections.emptyList() : List.copyOf(probabilities);
        this.selectedIndex = selectedIndex;
        this.failureReason = failureReason;
    }
    public static JointMatchOutcome success(List<Double> logits, List<Double> probabilities, int selectedIndex) {
        return new JointMatchOutcome(logits, probabilities, selectedIndex, null);
    }
    public static JointMatchOutcome failure(String reason) { return new JointMatchOutcome(null, null, -1, reason); }
    public boolean isSuccess() { return failureReason == null; }
    public boolean isNone() { return isSuccess() && selectedIndex == 5; }
    public int getSelectedIndex() { return selectedIndex; }
    public List<Double> getProbabilities() { return probabilities; }
    public List<Double> getLogits() { return logits; }
    public String getFailureReason() { return failureReason; }
}
