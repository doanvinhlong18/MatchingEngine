package vn.softdreams.materialmatchingservice.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class AttributeValidationResult {
    private final List<String> hardConflicts = new ArrayList<>();
    private final List<String> softConflicts = new ArrayList<>();
    private double penalty;

    void hardConflict(String type) { hardConflicts.add(type); }
    void softConflict(String type) { softConflicts.add(type); }
    void setPenalty(double penalty) { this.penalty = penalty; }

    public boolean isHardRejected() { return !hardConflicts.isEmpty(); }
    public double getPenalty() { return penalty; }
    public List<String> getHardConflicts() { return Collections.unmodifiableList(hardConflicts); }
    public List<String> getSoftConflicts() { return Collections.unmodifiableList(softConflicts); }
}
