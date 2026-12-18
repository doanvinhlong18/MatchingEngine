package vn.softdreams.materialmatchingservice.search;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import vn.softdreams.materialmatchingservice.config.multirouting.MaterialMatchingDataSourceContextHolder;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;
import vn.softdreams.materialmatchingservice.util.SqlServerUuidCodec;

@Repository
public class MaterialSearchAggregateRepository {
    private final JdbcTemplate jdbcTemplate;
    private final QueryNormalizer normalizer;

    public MaterialSearchAggregateRepository(JdbcTemplate jdbcTemplate, QueryNormalizer normalizer) {
        this.jdbcTemplate = jdbcTemplate;
        this.normalizer = normalizer;
    }

    public MaterialSearchDocument reload(
        CdcSourceRegistry.Source source,
        UUID expectedCompanyId,
        UUID materialGoodsId,
        Map<String, Object> sourcePosition,
        String indexTopic,
        int indexPartition,
        long indexOffset
    ) {
        return withRouting(source.getPrimaryRoutingKey(), () -> {
            Optional<MaterialSearchDocument> current = findMaterial(source, materialGoodsId);
            if (!current.isPresent() || !expectedCompanyId.toString().equals(current.get().getCompanyId()) || !current.get().isActive()) {
                return tombstone(source, expectedCompanyId, materialGoodsId, sourcePosition, indexTopic, indexPartition, indexOffset);
            }
            MaterialSearchDocument document = current.get();
            document.setUnits(findUnits(materialGoodsId));
            String unitNames = document.getUnits().stream()
                .map(MaterialSearchUnit::getUnitName)
                .filter(value -> value != null && !value.isEmpty())
                .distinct()
                .reduce((left, right) -> left + " " + right)
                .orElse("");
            document.setNormalizedCode(normalizer.toLexicalKey(document.getMaterialGoodsCode()));
            document.setNormalizedName(normalizer.toLexicalKey(document.getMaterialGoodsName()));
            document.setSearchText(join(document.getMaterialGoodsCode(), document.getMaterialGoodsName(), unitNames));
            // Cung quy tac voi query (QueryNormalizer.toEmbeddingText): chu thuong de vector khong phu thuoc hoa/thuong.
            document.setSemanticText(join(document.getMaterialGoodsName(), document.getMaterialGoodsCode(), unitNames).toLowerCase(Locale.ROOT));
            applyIndexMetadata(document, sourcePosition, indexTopic, indexPartition, indexOffset);
            return document;
        });
    }

    public List<MaterialIdentity> findActivePage(CdcSourceRegistry.Source source, UUID lastId, int pageSize) {
        return findActivePage(source, null, lastId, pageSize);
    }

    public List<MaterialIdentity> findActivePage(CdcSourceRegistry.Source source, UUID companyId, UUID lastId, int pageSize) {
        return withRouting(source.getPrimaryRoutingKey(), () -> {
            String sql = "SELECT ID, CompanyID FROM MaterialGoods WHERE IsActive = 1 " +
                (companyId == null ? "" : "AND CompanyID = ? ") +
                (lastId == null ? "" : "AND ID > ? ") +
                "ORDER BY ID OFFSET 0 ROWS FETCH NEXT ? ROWS ONLY";
            List<Object> args = new ArrayList<>();
            if (companyId != null) { args.add(SqlServerUuidCodec.toDatabaseUuid(companyId)); }
            if (lastId != null) { args.add(SqlServerUuidCodec.toDatabaseUuid(lastId)); }
            args.add(pageSize);
            return jdbcTemplate.query(sql, args.toArray(), (rs, rowNum) -> new MaterialIdentity(readUuid(rs, "ID"), readUuid(rs, "CompanyID")));
        });
    }

    private Optional<MaterialSearchDocument> findMaterial(CdcSourceRegistry.Source source, UUID id) {
        List<MaterialSearchDocument> rows = jdbcTemplate.query(
            "SELECT ID, CompanyID, MaterialGoodsCode, MaterialGoodsName, MaterialGoodsType, IsActive, " +
            "RepositoryID, ReponsitoryAccount, RevenueAccount, ExpenseAccount FROM MaterialGoods WHERE ID = ?",
            new Object[] { SqlServerUuidCodec.toDatabaseUuid(id) },
            (rs, rowNum) -> {
                MaterialSearchDocument document = new MaterialSearchDocument();
                String companyId = nullableUuid(rs, "CompanyID");
                document.setSourceId(source.getSourceId());
                document.setDatabase(source.getDatabase());
                document.setCompanyId(companyId);
                document.setMaterialGoodsId(readUuid(rs, "ID").toString());
                document.setDocumentId(MaterialSearchDocument.documentId(source.getSourceId(), companyId, document.getMaterialGoodsId()));
                document.setActive(rs.getBoolean("IsActive"));
                document.setTombstone(false);
                document.setMaterialGoodsCode(rs.getString("MaterialGoodsCode"));
                document.setMaterialGoodsName(nfc(rs.getString("MaterialGoodsName")));
                Object type = rs.getObject("MaterialGoodsType");
                document.setMaterialGoodsType(type == null ? null : ((Number) type).intValue());
                document.setRepositoryId(nullableUuid(rs, "RepositoryID"));
                document.setReponsitoryAccount(rs.getString("ReponsitoryAccount"));
                document.setRevenueAccount(rs.getString("RevenueAccount"));
                document.setExpenseAccount(rs.getString("ExpenseAccount"));
                return document;
            }
        );
        return rows.stream().findFirst();
    }

    private List<MaterialSearchUnit> findUnits(UUID id) {
        String sql =
            "SELECT u.ID AS UnitID, u.UnitName, CAST(1 AS DECIMAL(25,10)) AS ConvertRate, " +
            "CAST(1 AS BIT) AS IsMainUnit, '*' AS Formula FROM MaterialGoods mg LEFT JOIN Unit u ON u.ID = mg.UnitID WHERE mg.ID = ? " +
            "UNION ALL " +
            "SELECT u.ID AS UnitID, u.UnitName, mgu.ConvertRate, CAST(0 AS BIT) AS IsMainUnit, mgu.Formula " +
            "FROM MaterialGoodsConvertUnit mgu LEFT JOIN Unit u ON u.ID = mgu.UnitID WHERE mgu.MaterialGoodsID = ?";
        UUID databaseId = SqlServerUuidCodec.toDatabaseUuid(id);
        return jdbcTemplate.query(sql, new Object[] { databaseId, databaseId }, (rs, rowNum) -> {
            MaterialSearchUnit unit = new MaterialSearchUnit();
            unit.setUnitId(nullableUuid(rs, "UnitID"));
            unit.setUnitName(rs.getString("UnitName"));
            BigDecimal convertRate = rs.getBigDecimal("ConvertRate");
            unit.setConvertRate(convertRate == null ? 0d : convertRate.doubleValue());
            unit.setMainUnit(rs.getBoolean("IsMainUnit"));
            unit.setFormula(rs.getString("Formula"));
            unit.setOrderNumber(rowNum);
            return unit;
        });
    }

    private MaterialSearchDocument tombstone(
        CdcSourceRegistry.Source source,
        UUID companyId,
        UUID materialGoodsId,
        Map<String, Object> sourcePosition,
        String indexTopic,
        int indexPartition,
        long indexOffset
    ) {
        MaterialSearchDocument document = new MaterialSearchDocument();
        document.setSourceId(source.getSourceId());
        document.setDatabase(source.getDatabase());
        document.setCompanyId(companyId.toString());
        document.setMaterialGoodsId(materialGoodsId.toString());
        document.setDocumentId(MaterialSearchDocument.documentId(source.getSourceId(), companyId.toString(), materialGoodsId.toString()));
        document.setActive(false);
        document.setTombstone(true);
        document.setUnits(Collections.emptyList());
        applyIndexMetadata(document, sourcePosition, indexTopic, indexPartition, indexOffset);
        return document;
    }

    private void applyIndexMetadata(MaterialSearchDocument document, Map<String, Object> sourcePosition, String topic, int partition, long offset) {
        document.setSourcePosition(sourcePosition);
        document.setIndexTopic(topic);
        document.setIndexPartition(partition);
        document.setIndexOffset(offset);
        document.setIndexedAt(System.currentTimeMillis());
    }

    private <T> T withRouting(String routingKey, Work<T> work) {
        String previous = MaterialMatchingDataSourceContextHolder.get();
        MaterialMatchingDataSourceContextHolder.set(routingKey);
        try { return work.run(); }
        finally {
            if (previous == null) { MaterialMatchingDataSourceContextHolder.clear(); }
            else { MaterialMatchingDataSourceContextHolder.set(previous); }
        }
    }

    private static UUID readUuid(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        UUID databaseUuid = value instanceof UUID ? (UUID) value : UUID.fromString(String.valueOf(value));
        return SqlServerUuidCodec.toApplicationUuid(databaseUuid);
    }

    private static String nullableUuid(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        if (value == null) { return null; }
        UUID databaseUuid = value instanceof UUID ? (UUID) value : UUID.fromString(value.toString());
        return SqlServerUuidCodec.toApplicationUuid(databaseUuid).toString();
    }

    /** Ten luu NFD trong DB se khong khop truong lexical giu dau (materialGoodsName.vi*) voi query NFC. */
    private static String nfc(String value) {
        return value == null ? null : java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFC);
    }

    private static String join(String... values) {
        List<String> present = new ArrayList<>();
        for (String value : values) { if (value != null && !value.trim().isEmpty()) { present.add(value.trim()); } }
        return String.join(" | ", present);
    }

    @FunctionalInterface private interface Work<T> { T run(); }

    public static class MaterialIdentity {
        private final UUID materialGoodsId;
        private final UUID companyId;
        MaterialIdentity(UUID materialGoodsId, UUID companyId) { this.materialGoodsId = materialGoodsId; this.companyId = companyId; }
        public UUID getMaterialGoodsId() { return materialGoodsId; }
        public UUID getCompanyId() { return companyId; }
    }
}
