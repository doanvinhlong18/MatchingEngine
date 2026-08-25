package vn.softdreams.materialmatchingservice.search;

public class HybridMaterialCandidate {
    private final MaterialSearchDocument document;
    private final double score;
    private final boolean exact;
    private final double lexicalTieBreak;
    private final double rrfScore;
    private final double attributePenalty;
    private final boolean reranked;

    public HybridMaterialCandidate(MaterialSearchDocument document, double score, boolean exact, double lexicalTieBreak) {
        this(document, score, exact, lexicalTieBreak, score, 0d);
    }

    public HybridMaterialCandidate(MaterialSearchDocument document, double score, boolean exact, double lexicalTieBreak,
        double rrfScore, double attributePenalty) {
        this(document, score, exact, lexicalTieBreak, rrfScore, attributePenalty, false);
    }

    private HybridMaterialCandidate(MaterialSearchDocument document, double score, boolean exact, double lexicalTieBreak,
        double rrfScore, double attributePenalty, boolean reranked) {
        this.document = document;
        this.score = score;
        this.exact = exact;
        this.lexicalTieBreak = lexicalTieBreak;
        this.rrfScore = rrfScore;
        this.attributePenalty = attributePenalty;
        this.reranked = reranked;
    }

    public MaterialSearchDocument getDocument() { return document; }
    public double getScore() { return score; }
    public boolean isExact() { return exact; }
    public double getLexicalTieBreak() { return lexicalTieBreak; }
    public double getRrfScore() { return rrfScore; }
    public double getAttributePenalty() { return attributePenalty; }
    public boolean isReranked() { return reranked; }

    public HybridMaterialCandidate withAttributeScore(double value, double penalty) {
        return new HybridMaterialCandidate(document, value, exact, lexicalTieBreak, rrfScore, penalty, reranked);
    }

    public HybridMaterialCandidate withRerankerScore(double value) {
        return new HybridMaterialCandidate(document, value, exact, lexicalTieBreak, rrfScore, attributePenalty, true);
    }
}
