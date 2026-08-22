package vn.softdreams.materialmatchingservice.search;

public class HybridMaterialCandidate {
    private final MaterialSearchDocument document;
    private final double score;
    private final boolean exact;
    private final double lexicalTieBreak;

    public HybridMaterialCandidate(MaterialSearchDocument document, double score, boolean exact, double lexicalTieBreak) {
        this.document = document;
        this.score = score;
        this.exact = exact;
        this.lexicalTieBreak = lexicalTieBreak;
    }

    public MaterialSearchDocument getDocument() { return document; }
    public double getScore() { return score; }
    public boolean isExact() { return exact; }
    public double getLexicalTieBreak() { return lexicalTieBreak; }
}
