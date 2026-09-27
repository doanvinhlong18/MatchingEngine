package vn.softdreams.materialmatchingservice.search;

public class HybridMaterialCandidate {
    private final MaterialSearchDocument document;
    private final double score;
    private final boolean exact;
    private final double lexicalTieBreak;
    private final double rrfScore;
    private final double attributePenalty;
    private final boolean reranked;
    private final Double lexicalScore;
    private final Double semanticScore;
    private final Double rerankerScore;

    public HybridMaterialCandidate(MaterialSearchDocument document, double score, boolean exact, double lexicalTieBreak) {
        this(document, score, exact, lexicalTieBreak, score, 0d, false, null, null, null);
    }

    public HybridMaterialCandidate(MaterialSearchDocument document, double score, boolean exact, double lexicalTieBreak,
        double rrfScore, double attributePenalty) {
        this(document, score, exact, lexicalTieBreak, rrfScore, attributePenalty, false, null, null, null);
    }

    public HybridMaterialCandidate(MaterialSearchDocument document, double score, boolean exact, double lexicalTieBreak,
        double rrfScore, double attributePenalty, Double lexicalScore, Double semanticScore) {
        this(document, score, exact, lexicalTieBreak, rrfScore, attributePenalty, false,
            lexicalScore, semanticScore, null);
    }

    private HybridMaterialCandidate(MaterialSearchDocument document, double score, boolean exact, double lexicalTieBreak,
        double rrfScore, double attributePenalty, boolean reranked, Double lexicalScore,
        Double semanticScore, Double rerankerScore) {
        this.document = document;
        this.score = score;
        this.exact = exact;
        this.lexicalTieBreak = lexicalTieBreak;
        this.rrfScore = rrfScore;
        this.attributePenalty = attributePenalty;
        this.reranked = reranked;
        this.lexicalScore = lexicalScore;
        this.semanticScore = semanticScore;
        this.rerankerScore = rerankerScore;
    }

    public MaterialSearchDocument getDocument() { return document; }
    public double getScore() { return score; }
    public boolean isExact() { return exact; }
    public double getLexicalTieBreak() { return lexicalTieBreak; }
    public double getRrfScore() { return rrfScore; }
    public double getAttributePenalty() { return attributePenalty; }
    public boolean isReranked() { return reranked; }
    public Double getLexicalScore() { return lexicalScore; }
    public Double getSemanticScore() { return semanticScore; }
    public Double getRerankerScore() { return rerankerScore; }

    public HybridMaterialCandidate withAttributeScore(double value, double penalty) {
        return new HybridMaterialCandidate(document, value, exact, lexicalTieBreak, rrfScore, penalty, reranked,
            lexicalScore, semanticScore, rerankerScore);
    }

    public HybridMaterialCandidate withRerankerScore(double value) {
        return withRerankerScore(value, value + attributePenalty);
    }

    public HybridMaterialCandidate withRerankerScore(double value, double rawRerankerScore) {
        return new HybridMaterialCandidate(document, value, exact, lexicalTieBreak, rrfScore, attributePenalty, true,
            lexicalScore, semanticScore, rawRerankerScore);
    }
}
