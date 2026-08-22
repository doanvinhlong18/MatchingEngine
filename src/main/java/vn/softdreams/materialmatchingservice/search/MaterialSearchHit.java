package vn.softdreams.materialmatchingservice.search;

public class MaterialSearchHit {
    private final MaterialSearchDocument document;
    private final int rank;
    private final double score;

    public MaterialSearchHit(MaterialSearchDocument document, int rank, double score) {
        this.document = document;
        this.rank = rank;
        this.score = score;
    }

    public MaterialSearchDocument getDocument() { return document; }
    public int getRank() { return rank; }
    public double getScore() { return score; }
}
