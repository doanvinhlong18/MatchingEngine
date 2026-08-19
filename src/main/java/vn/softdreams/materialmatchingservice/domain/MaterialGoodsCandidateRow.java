package vn.softdreams.materialmatchingservice.domain;

import java.util.UUID;

/**
 * One distinct MaterialGoods row from the scoring candidate pool (no per-unit fan-out - see
 * MaterialGoodsCandidateRepository). Phase-1-only: this is a plain JDBC/JPA projection, not an
 * Elasticsearch document.
 */
public class MaterialGoodsCandidateRow {

    private final UUID id;
    private final String materialGoodsCode;
    private final String materialGoodsName;

    public MaterialGoodsCandidateRow(UUID id, String materialGoodsCode, String materialGoodsName) {
        this.id = id;
        this.materialGoodsCode = materialGoodsCode;
        this.materialGoodsName = materialGoodsName;
    }

    public UUID getId() {
        return id;
    }

    public String getMaterialGoodsCode() {
        return materialGoodsCode;
    }

    public String getMaterialGoodsName() {
        return materialGoodsName;
    }
}
