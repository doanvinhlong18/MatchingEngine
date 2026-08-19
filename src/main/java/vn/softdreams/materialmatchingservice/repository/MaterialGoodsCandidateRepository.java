package vn.softdreams.materialmatchingservice.repository;

import core.eb.model.dto.MaterialGoodsDTO;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import org.hibernate.query.NativeQuery;
import org.hibernate.type.UUIDCharType;
import org.springframework.stereotype.Repository;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;

/**
 * Doc du lieu tu bang MaterialGoods co san (BE quan ly, khong phai Material Matching Service) -
 * MaterialGoods/Unit/MaterialGoodsConvertUnit da la JPA entity co san trong core-model.jar va da
 * duoc entityManagerFactory scan (xem DatabaseConfiguration) nen khong dinh nghia lai entity,
 * dung EntityManager.createNativeQuery truc tiep giong cach BE/dbtservice tu lam. SQL Server co
 * byte-order rieng cho uniqueidentifier, vi vay cac cot UUID duoc SELECT thanh varchar(36) va map
 * thu cong; de Hibernate map thang sang UUID se lam dao byte va khong resolve lai duoc Top-K.
 *
 * Phase 1 CHUA dung Elasticsearch (chua ton tai toi Phase 2) - day la truy van SQL Server tam
 * thoi, gioi han theo tung company (khong quet toan bo catalog nhieu company, dung mục 0.7).
 */
@Repository
public class MaterialGoodsCandidateRepository {
    @PersistenceContext
    private EntityManager entityManager;

    @SuppressWarnings("unchecked")
    public List<MaterialGoodsCandidateRow> findCandidatePool(UUID companyId) {
        String CANDIDATE_POOL_SQL =
                "SELECT CONVERT(varchar(36), ID) AS MaterialGoodsID, MaterialGoodsCode, MaterialGoodsName " +
                "FROM MaterialGoods WHERE CompanyID = :companyId AND IsActive = 1";
        NativeQuery<Object[]> query = (NativeQuery<Object[]>) entityManager.createNativeQuery(CANDIDATE_POOL_SQL).unwrap(NativeQuery.class);
        query.setParameter("companyId", companyId, UUIDCharType.INSTANCE);
        List<MaterialGoodsCandidateRow> result = new ArrayList<>();
        for (Object[] row : query.getResultList()) {
            result.add(new MaterialGoodsCandidateRow(toUuid(row[0]), toStringValue(row[1]), toStringValue(row[2])));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    public List<MaterialGoodsDTO> resolveUnitRows(List<UUID> materialGoodsIds) {
        if (materialGoodsIds == null || materialGoodsIds.isEmpty()) {
            return Collections.emptyList();
        }
        String BULK_RESOLVE_UNIT_ROWS_SQL =
                "SELECT CONVERT(varchar(36), mt.ID) AS MaterialGoodsID, mt.MaterialGoodsCode, mt.MaterialGoodsName, mt.MaterialGoodsType, " +
                        "       CONVERT(varchar(36), u.ID) AS UnitID, u.UnitName, " +
                        "       CAST(1 AS DECIMAL(25,10)) AS ConvertRate, CAST(1 AS BIT) AS IsMainUnit, '*' AS Formula, " +
                        "       CONVERT(varchar(36), mt.RepositoryID) AS RepositoryID, mt.ReponsitoryAccount, mt.RevenueAccount, mt.ExpenseAccount " +
                        "FROM MaterialGoods mt " +
                        "LEFT JOIN Unit u ON mt.UnitID = u.ID " +
                        "WHERE mt.ID IN (:ids) " +
                        "UNION ALL " +
                        "SELECT CONVERT(varchar(36), mt.ID) AS MaterialGoodsID, mt.MaterialGoodsCode, mt.MaterialGoodsName, mt.MaterialGoodsType, " +
                        "       CONVERT(varchar(36), u.ID) AS UnitID, u.UnitName, " +
                        "       mgu.ConvertRate, CAST(0 AS BIT) AS IsMainUnit, mgu.Formula, " +
                        "       CONVERT(varchar(36), mt.RepositoryID) AS RepositoryID, mt.ReponsitoryAccount, mt.RevenueAccount, mt.ExpenseAccount " +
                        "FROM MaterialGoods mt " +
                        "INNER JOIN MaterialGoodsConvertUnit mgu ON mgu.MaterialGoodsID = mt.ID " +
                        "LEFT JOIN Unit u ON u.ID = mgu.UnitID " +
                        "WHERE mt.ID IN (:ids)";
        NativeQuery<Object[]> query = (NativeQuery<Object[]>) entityManager.createNativeQuery(BULK_RESOLVE_UNIT_ROWS_SQL).unwrap(NativeQuery.class);
        query.setParameterList("ids", materialGoodsIds, UUIDCharType.INSTANCE);
        List<MaterialGoodsDTO> result = new ArrayList<>();
        for (Object[] row : query.getResultList()) {
            MaterialGoodsDTO dto = new MaterialGoodsDTO();
            dto.setId(toUuid(row[0]));
            dto.setMaterialGoodsCode(toStringValue(row[1]));
            dto.setMaterialGoodsName(toStringValue(row[2]));
            dto.setMaterialGoodsType(toInteger(row[3]));
            dto.setUnitID(toUuid(row[4]));
            dto.setUnitName(toStringValue(row[5]));
            dto.setConvertRate(toBigDecimal(row[6]));
            dto.setMainUnit(toBoolean(row[7]));
            dto.setFormula(toStringValue(row[8]));
            dto.setRepositoryID(toUuid(row[9]));
            dto.setReponsitoryAccount(toStringValue(row[10]));
            dto.setRevenueAccount(toStringValue(row[11]));
            dto.setExpenseAccount(toStringValue(row[12]));
            result.add(dto);
        }
        return result;
    }

    private static UUID toUuid(Object value) {
        return value == null ? null : UUID.fromString(value.toString());
    }

    private static String toStringValue(Object value) {
        return value == null ? null : value.toString();
    }

    private static Integer toInteger(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    private static BigDecimal toBigDecimal(Object value) {
        return value == null ? null : value instanceof BigDecimal ? (BigDecimal) value : new BigDecimal(value.toString());
    }

    private static Boolean toBoolean(Object value) {
        if (value == null || value instanceof Boolean) {
            return (Boolean) value;
        }
        return ((Number) value).intValue() != 0;
    }
}
