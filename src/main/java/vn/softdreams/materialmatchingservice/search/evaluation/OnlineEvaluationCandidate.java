package vn.softdreams.materialmatchingservice.search.evaluation;

public class OnlineEvaluationCandidate {
    private final String materialGoodsId;
    private final int rank;
    private final boolean exact;
    private final Double lexicalScore;
    private final Double semanticScore;
    private final Double rrfScore;
    private final Double attributePenalty;
    private final Double rerankerScore;
    private final double finalScore;

    public OnlineEvaluationCandidate(String materialGoodsId, int rank, boolean exact, Double lexicalScore,
        Double semanticScore, Double rrfScore, Double attributePenalty, Double rerankerScore, double finalScore) {
        this.materialGoodsId = materialGoodsId;
        this.rank = rank;
        this.exact = exact;
        this.lexicalScore = lexicalScore;
        this.semanticScore = semanticScore;
        this.rrfScore = rrfScore;
        this.attributePenalty = attributePenalty;
        this.rerankerScore = rerankerScore;
        this.finalScore = finalScore;
    }

    public String getMaterialGoodsId() { return materialGoodsId; }
    public int getRank() { return rank; }
    public boolean isExact() { return exact; }
    public Double getLexicalScore() { return lexicalScore; }
    public Double getSemanticScore() { return semanticScore; }
    public Double getRrfScore() { return rrfScore; }
    public Double getAttributePenalty() { return attributePenalty; }
    public Double getRerankerScore() { return rerankerScore; }
    public double getFinalScore() { return finalScore; }
}
