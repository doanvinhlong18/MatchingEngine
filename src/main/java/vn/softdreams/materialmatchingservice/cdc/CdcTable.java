package vn.softdreams.materialmatchingservice.cdc;

public enum CdcTable {
    MATERIAL_GOODS("MaterialGoods"),
    MATERIAL_GOODS_CONVERT_UNIT("MaterialGoodsConvertUnit"),
    UNIT("Unit"),
    MATERIAL_ALIAS("MaterialAlias");

    private final String tableName;

    CdcTable(String tableName) {
        this.tableName = tableName;
    }

    public String getTableName() {
        return tableName;
    }

    public static CdcTable fromTableName(String tableName) {
        for (CdcTable table : values()) {
            if (table.tableName.equals(tableName)) {
                return table;
            }
        }
        throw new PoisonCdcRecordException("Unsupported CDC table: " + tableName);
    }
}
