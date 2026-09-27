package vn.softdreams.materialmatchingservice.cdc;

import io.micrometer.core.instrument.MeterRegistry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import vn.softdreams.materialmatchingservice.config.multirouting.MaterialMatchingDataSourceContextHolder;
import vn.softdreams.materialmatchingservice.util.SqlServerUuidCodec;

@Repository
public class CdcImpactRepository {
    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final MeterRegistry meterRegistry;

    public CdcImpactRepository(NamedParameterJdbcTemplate jdbcTemplate, MeterRegistry meterRegistry) {
        this.jdbcTemplate = jdbcTemplate;
        this.meterRegistry = meterRegistry;
    }

    public Map<UUID, UUID> findCompanyIds(String routingKey, Set<UUID> materialGoodsIds) {
        if (materialGoodsIds == null || materialGoodsIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return timed(routingKey, "material_company", () -> withRouting(routingKey, () -> {
            String sql = "SELECT ID, CompanyID FROM MaterialGoods WHERE ID IN (:ids)";
            List<UUID> databaseIds = materialGoodsIds.stream()
                .map(SqlServerUuidCodec::toDatabaseUuid)
                .collect(java.util.stream.Collectors.toList());
            MapSqlParameterSource parameters = new MapSqlParameterSource("ids", databaseIds);
            Map<UUID, UUID> result = new LinkedHashMap<>();
            List<ImpactTarget> rows = jdbcTemplate.query(
                sql,
                parameters,
                (rs, rowNum) -> new ImpactTarget(readUuid(rs, "ID"), readUuid(rs, "CompanyID"))
            );
            for (ImpactTarget row : rows) {
                result.put(row.getMaterialGoodsId(), row.getCompanyId());
            }
            return result;
        }));
    }

    public List<ImpactTarget> findMaterialGoodsUsingUnit(
        String routingKey,
        UUID unitId,
        UUID lastMaterialGoodsId,
        int pageSize
    ) {
        return timed(routingKey, "unit_fanout", () -> withRouting(routingKey, () -> {
            StringBuilder sql = new StringBuilder(
                "SELECT mg.ID, mg.CompanyID FROM MaterialGoods mg " +
                "WHERE (mg.UnitID = :unitId OR EXISTS (" +
                "SELECT 1 FROM MaterialGoodsConvertUnit mgu " +
                "WHERE mgu.MaterialGoodsID = mg.ID AND mgu.UnitID = :unitId)) "
            );
            MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue("unitId", SqlServerUuidCodec.toDatabaseUuid(unitId))
                .addValue("pageSize", pageSize);
            if (lastMaterialGoodsId != null) {
                sql.append("AND mg.ID > :lastId ");
                parameters.addValue("lastId", SqlServerUuidCodec.toDatabaseUuid(lastMaterialGoodsId));
            }
            sql.append("ORDER BY mg.ID OFFSET 0 ROWS FETCH NEXT :pageSize ROWS ONLY");
            return jdbcTemplate.query(
                sql.toString(),
                parameters,
                (rs, rowNum) -> new ImpactTarget(readUuid(rs, "ID"), readUuid(rs, "CompanyID"))
            );
        }));
    }

    private <T> T timed(String routingKey, String query, QueryWork<T> work) {
        long startedAt = System.nanoTime();
        try {
            return work.execute();
        } finally {
            meterRegistry.timer(
                "material_matching.cdc.normalizer.db_lookup",
                "routing", routingKey,
                "query", query
            ).record(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS);
        }
    }

    private <T> T withRouting(String routingKey, QueryWork<T> work) {
        String previous = MaterialMatchingDataSourceContextHolder.get();
        MaterialMatchingDataSourceContextHolder.set(routingKey);
        try {
            return work.execute();
        } finally {
            if (previous == null) {
                MaterialMatchingDataSourceContextHolder.clear();
            } else {
                MaterialMatchingDataSourceContextHolder.set(previous);
            }
        }
    }

    private static UUID readUuid(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        if (value == null) {
            throw new SQLException("Required UUID column is null: " + column);
        }
        UUID databaseUuid = value instanceof UUID ? (UUID) value : UUID.fromString(value.toString());
        return SqlServerUuidCodec.toApplicationUuid(databaseUuid);
    }

    @FunctionalInterface
    private interface QueryWork<T> {
        T execute();
    }
}
