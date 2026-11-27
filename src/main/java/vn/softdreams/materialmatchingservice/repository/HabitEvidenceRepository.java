package vn.softdreams.materialmatchingservice.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import org.hibernate.query.NativeQuery;
import org.springframework.stereotype.Repository;

@Repository
public class HabitEvidenceRepository {
    @PersistenceContext
    private EntityManager entityManager;

    public List<Evidence> find(UUID company, int version, List<String> keys, List<UUID> ids) {
        NativeQuery<?> query = entityManager.createNativeQuery(
            "SELECT UserID, QueryKey, CAST(MaterialGoodsID AS varchar(36)), PositiveCount, NegativeCount " +
                "FROM MaterialGoodsMappingMemory WHERE CompanyID=:company AND QueryKeyVersion=:version " +
                "AND QueryKey IN (:keys) AND MaterialGoodsID IN (:ids)")
            .unwrap(NativeQuery.class);
        query.setParameter("company", company.toString());
        query.setParameter("version", version);
        query.setParameterList("keys", keys);
        query.setParameterList("ids", ids.stream().map(UUID::toString).collect(Collectors.toList()));
        List<Evidence> evidence = new ArrayList<>();
        for (Object result : query.getResultList()) {
            Object[] row = (Object[]) result;
            evidence.add(new Evidence((String) row[0], (String) row[1], UUID.fromString(row[2].toString()),
                ((Number) row[3]).intValue(), ((Number) row[4]).intValue()));
        }
        return evidence;
    }

    public static class Evidence {
        public final String userId, key;
        public final UUID materialId;
        public final int positive, negative;

        public Evidence(String userId, String key, UUID materialId, int positive, int negative) {
            this.userId = userId; this.key = key; this.materialId = materialId;
            this.positive = positive; this.negative = negative;
        }
    }
}
