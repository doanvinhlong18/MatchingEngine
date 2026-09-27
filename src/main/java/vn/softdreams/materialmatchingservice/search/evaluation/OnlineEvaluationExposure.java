package vn.softdreams.materialmatchingservice.search.evaluation;

public class OnlineEvaluationExposure {
    private final String exposureId;
    private final boolean evaluationRequired;

    public OnlineEvaluationExposure(String exposureId, boolean evaluationRequired) {
        this.exposureId = exposureId;
        this.evaluationRequired = evaluationRequired;
    }

    public String getExposureId() { return exposureId; }
    public boolean isEvaluationRequired() { return evaluationRequired; }
}
