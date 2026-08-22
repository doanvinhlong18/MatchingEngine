package vn.softdreams.materialmatchingservice.cdc;

import java.util.UUID;

public class ImpactTarget {
    private final UUID materialGoodsId;
    private final UUID companyId;

    public ImpactTarget(UUID materialGoodsId, UUID companyId) {
        this.materialGoodsId = materialGoodsId;
        this.companyId = companyId;
    }

    public UUID getMaterialGoodsId() { return materialGoodsId; }
    public UUID getCompanyId() { return companyId; }
}
