package vn.softdreams.materialmatchingservice.repository;

import core.eb.model.dto.MaterialGoodsDTO;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import javax.persistence.Query;
import org.springframework.stereotype.Repository;
import vn.softdreams.materialmatchingservice.domain.MaterialGoodsCandidateRow;

/**
 * Doc du lieu tu bang MaterialGoods co san (BE quan ly, khong phai Material Matching Service) -
 * MaterialGoods/Unit/MaterialGoodsConvertUnit da la JPA entity co san trong core-model.jar va da
 * duoc entityManagerFactory scan (xem DatabaseConfiguration) nen khong dinh nghia lai entity,
 * dung EntityManager.createNativeQuery truc tiep giong cach BE/dbtservice tu lam. UUID phai giu
 * nguyen Hibernate mapping hien co cua he thong vi token/BE cung dung cung SQL Server byte-order.
 */
@Repository
public class MaterialGoodsCandidateRepository {
    @PersistenceContext
    private EntityManager entityManager;

    @SuppressWarnings("unchecked")
    public List<MaterialGoodsCandidateRow> findCandidatePool(UUID companyId) {
        String CANDIDATE_POOL_SQL =
                "SELECT ID, MaterialGoodsCode, MaterialGoodsName " + "FROM MaterialGoods " + "WHERE CompanyID = :companyId AND IsActive = 1";
        Query query = entityManager
            .createNativeQuery(CANDIDATE_POOL_SQL, "MaterialGoodsCandidatePoolMapping")
            .setParameter("companyId", companyId);
        return query.getResultList();
    }

    @SuppressWarnings("unchecked")
    public List<MaterialGoodsDTO> resolveUnitRows(List<UUID> materialGoodsIds) {
        if (materialGoodsIds == null || materialGoodsIds.isEmpty()) {
            return Collections.emptyList();
        }
        String BULK_RESOLVE_UNIT_ROWS_SQL =
                "SELECT mt.ID, mt.MaterialGoodsCode, mt.MaterialGoodsName, mt.MaterialGoodsType, " +
                        "       u.ID AS UnitID, u.UnitName, " +
                        "       CAST(1 AS DECIMAL(25,10)) AS ConvertRate, CAST(1 AS BIT) AS IsMainUnit, '*' AS Formula, " +
                        "       mt.RepositoryID, mt.ReponsitoryAccount, mt.RevenueAccount, mt.ExpenseAccount " +
                        "FROM MaterialGoods mt " +
                        "LEFT JOIN Unit u ON mt.UnitID = u.ID " +
                        "WHERE mt.ID IN (:ids) " +
                        "UNION ALL " +
                        "SELECT mt.ID, mt.MaterialGoodsCode, mt.MaterialGoodsName, mt.MaterialGoodsType, " +
                        "       u.ID AS UnitID, u.UnitName, " +
                        "       mgu.ConvertRate, CAST(0 AS BIT) AS IsMainUnit, mgu.Formula, " +
                        "       mt.RepositoryID, mt.ReponsitoryAccount, mt.RevenueAccount, mt.ExpenseAccount " +
                        "FROM MaterialGoods mt " +
                        "INNER JOIN MaterialGoodsConvertUnit mgu ON mgu.MaterialGoodsID = mt.ID " +
                        "LEFT JOIN Unit u ON u.ID = mgu.UnitID " +
                        "WHERE mt.ID IN (:ids)";
        Query query = entityManager
            .createNativeQuery(BULK_RESOLVE_UNIT_ROWS_SQL, "MaterialGoodsUnitRowMapping")
            .setParameter("ids", materialGoodsIds);
        return query.getResultList();
    }
}
