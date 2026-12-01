package vn.softdreams.materialmatchingservice.search;

import java.util.List;

public class JointMatchRequest {
    private final String queryId;
    private final String query;
    private final List<MaterialSearchDocument> candidates;
    public JointMatchRequest(String queryId, String query, List<MaterialSearchDocument> candidates) {
        if (candidates.size() != 5 || candidates.stream().map(MaterialSearchDocument::getMaterialGoodsId).distinct().count() != 5) {
            throw new IllegalArgumentException("Joint matcher requires five distinct materials");
        }
        this.queryId = queryId;
        this.query = query;
        this.candidates = List.copyOf(candidates);
    }
    public String getQueryId() { return queryId; }
    public String getQuery() { return query; }
    public List<MaterialSearchDocument> getCandidates() { return candidates; }
}
