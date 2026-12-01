package vn.softdreams.materialmatchingservice.search;

import java.util.List;

/** Full pre-reranker pool and retrieval evidence; no second embedding/retrieval for hard queries. */
public class HybridBaselineResult {
    private final String sourceId;
    private final List<HybridMaterialCandidate> candidates;
    private final HybridSearchBranches branches;
    public HybridBaselineResult(String sourceId, List<HybridMaterialCandidate> candidates, HybridSearchBranches branches) {
        this.sourceId = sourceId;
        this.candidates = List.copyOf(candidates);
        this.branches = branches;
    }
    public String getSourceId() { return sourceId; }
    public List<HybridMaterialCandidate> getCandidates() { return candidates; }
    public HybridSearchBranches getBranches() { return branches; }
}
