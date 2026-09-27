package vn.softdreams.materialmatchingservice.search.evaluation;

public class OnlineEvaluationAssignment {
    private static final OnlineEvaluationAssignment INELIGIBLE =
        new OnlineEvaluationAssignment(false, OnlineEvaluationVariant.UNKNOWN, null, null);

    private final boolean eligible;
    private final OnlineEvaluationVariant variant;
    private final String assignmentKeyHash;
    private final String sourceId;

    public OnlineEvaluationAssignment(boolean eligible, OnlineEvaluationVariant variant,
        String assignmentKeyHash, String sourceId) {
        this.eligible = eligible;
        this.variant = variant;
        this.assignmentKeyHash = assignmentKeyHash;
        this.sourceId = sourceId;
    }

    public static OnlineEvaluationAssignment ineligible() { return INELIGIBLE; }
    public boolean isEligible() { return eligible; }
    public OnlineEvaluationVariant getVariant() { return variant; }
    public boolean isTreatment() { return variant == OnlineEvaluationVariant.TREATMENT; }
    public String getAssignmentKeyHash() { return assignmentKeyHash; }
    public String getSourceId() { return sourceId; }
}
