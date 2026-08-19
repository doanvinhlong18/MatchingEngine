package vn.softdreams.materialmatchingservice.domain;

import java.util.UUID;

/** One scored candidate MaterialGoods produced by a {@link vn.softdreams.materialmatchingservice.retrieval.CandidateRetriever}. */
public class Candidate {

    public enum Source {
        EXACT,
        TOKEN_SET,
        FUZZY,
    }

    private final UUID materialGoodsId;
    private final String materialGoodsCode;
    private final String materialGoodsName;
    private final double score;
    private final Source source;

    public Candidate(UUID materialGoodsId, String materialGoodsCode, String materialGoodsName, double score, Source source) {
        this.materialGoodsId = materialGoodsId;
        this.materialGoodsCode = materialGoodsCode;
        this.materialGoodsName = materialGoodsName;
        this.score = score;
        this.source = source;
    }

    public UUID getMaterialGoodsId() {
        return materialGoodsId;
    }

    public String getMaterialGoodsCode() {
        return materialGoodsCode;
    }

    public String getMaterialGoodsName() {
        return materialGoodsName;
    }

    public double getScore() {
        return score;
    }

    public Source getSource() {
        return source;
    }
}
