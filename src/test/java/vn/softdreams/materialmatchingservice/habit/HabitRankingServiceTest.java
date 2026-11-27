package vn.softdreams.materialmatchingservice.habit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import vn.softdreams.grpc.materialmatching.InvoiceMatchingResult;
import vn.softdreams.grpc.materialmatching.MatchedMaterialGoods;
import vn.softdreams.grpc.materialmatching.MaterialGoodsRow;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.repository.HabitEvidenceRepository;

class HabitRankingServiceTest {
    private static final UUID COMPANY = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID BASE = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final UUID PREFERRED = UUID.fromString("00000000-0000-0000-0000-000000000202");
    private final List<EntityManager> managers = new ArrayList<>();
    private final List<SessionFactory> factories = new ArrayList<>();

    @AfterEach
    void closeEntityManagers() {
        managers.forEach(EntityManager::close);
        factories.forEach(SessionFactory::close);
    }

    @Test
    void personalEvidencePromotesNearCandidateButShadowAndExactKeepBaseline() {
        String url = "jdbc:h2:mem:habit-ranking-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        jdbc.execute("CREATE TABLE MaterialGoodsMappingMemory (CompanyID UUID, UserID VARCHAR(64), " +
            "QueryKeyVersion INT, QueryKey VARCHAR(64), MaterialGoodsID UUID, " +
            "PositiveCount INT, NegativeCount INT)");
        String key = HabitKey.fromLexical("BUT BI");
        jdbc.update("INSERT INTO MaterialGoodsMappingMemory VALUES (?,?,?,?,?,?,?)",
            COMPANY, "user-1", HabitKey.VERSION, key, PREFERRED, 4, 0);
        HabitProperties properties = new HabitProperties();
        properties.setShadowEnabled(true);
        HabitRankingService service = service(url, properties);
        InvoiceMatchingResult baselineResult = InvoiceMatchingResult.newBuilder()
            .setStatus("SUGGESTED").setConfidence(0.8)
            .setMatched(candidate(BASE, 0.8)).addCandidates(candidate(PREFERRED, 0.79)).build();
        Map<String, InvoiceMatchingResult> baseline = Map.of("but bi", baselineResult);
        Map<String, QueryFeatures> features = Map.of("but bi", new QueryFeatures(
            "but bi", "but bi", "BUT BI", List.of("but", "bi"), Collections.emptyMap()));

        assertThat(service.apply(COMPANY, "user-1", features, baseline, Set.of(), true)).isEqualTo(baseline);
        properties.setServeEnabled(true);
        InvoiceMatchingResult promoted = service.apply(COMPANY, "user-1", features, baseline, Set.of(), true).get("but bi");
        assertThat(promoted.getMatched().getRows(0).getMaterialGoodsId()).isEqualTo(PREFERRED.toString());
        assertThat(promoted.getCandidates(0).getRows(0).getMaterialGoodsId()).isEqualTo(BASE.toString());
        assertThat(service.apply(COMPANY, "user-1", features, baseline, Set.of("but bi"), true)).isEqualTo(baseline);
        assertThat(service.apply(COMPANY, "user-1", features, baseline, Set.of(), false)).isEqualTo(baseline);
        assertThat(service.apply(COMPANY, "user-2", features, baseline, Set.of(), true)).isEqualTo(baseline);
    }

    @Test
    void keyHashesWholeInputRatherThanTruncatingLongDescriptions() {
        String prefix = String.join("", Collections.nCopies(512, "a"));
        assertThat(HabitKey.fromLexical(prefix + "x")).hasSize(64)
            .isNotEqualTo(HabitKey.fromLexical(prefix + "y"));
    }

    @Test
    void companyBoostNeedsTwoDistinctUsersAndNeverCrossesCompanies() {
        String url = "jdbc:h2:mem:habit-company-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        jdbc.execute("CREATE TABLE MaterialGoodsMappingMemory (CompanyID UUID, UserID VARCHAR(64), " +
            "QueryKeyVersion INT, QueryKey VARCHAR(64), MaterialGoodsID UUID, " +
            "PositiveCount INT, NegativeCount INT)");
        String key = HabitKey.fromLexical("BUT BI");
        jdbc.update("INSERT INTO MaterialGoodsMappingMemory VALUES (?,?,?,?,?,?,?)",
            COMPANY, "user-a", HabitKey.VERSION, key, PREFERRED, 3, 0);
        HabitProperties properties = new HabitProperties();
        properties.setServeEnabled(true);
        HabitRankingService service = service(url, properties);
        InvoiceMatchingResult baselineResult = InvoiceMatchingResult.newBuilder()
            .setStatus("SUGGESTED").setMatched(candidate(BASE, 0.8))
            .addCandidates(candidate(PREFERRED, 0.795)).build();
        Map<String, InvoiceMatchingResult> baseline = Map.of("but bi", baselineResult);
        Map<String, QueryFeatures> features = Map.of("but bi", new QueryFeatures(
            "but bi", "but bi", "BUT BI", List.of("but", "bi"), Collections.emptyMap()));

        assertThat(service.apply(COMPANY, "new-user", features, baseline, Set.of(), true)).isEqualTo(baseline);
        jdbc.update("INSERT INTO MaterialGoodsMappingMemory VALUES (?,?,?,?,?,?,?)",
            COMPANY, "user-b", HabitKey.VERSION, key, PREFERRED, 3, 0);
        assertThat(service.apply(COMPANY, "new-user", features, baseline, Set.of(), true)
            .get("but bi").getMatched().getRows(0).getMaterialGoodsId()).isEqualTo(PREFERRED.toString());
        assertThat(service.apply(UUID.randomUUID(), "new-user", features, baseline, Set.of(), true))
            .isEqualTo(baseline);
    }

    private static MatchedMaterialGoods candidate(UUID id, double score) {
        return MatchedMaterialGoods.newBuilder().setScore(score)
            .addRows(MaterialGoodsRow.newBuilder().setMaterialGoodsId(id.toString())).build();
    }

    private HabitRankingService service(String url, HabitProperties properties) {
        SessionFactory factory = new Configuration()
            .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
            .setProperty("hibernate.connection.url", url)
            .setProperty("hibernate.connection.username", "sa")
            .setProperty("hibernate.dialect", "org.hibernate.dialect.H2Dialect")
            .buildSessionFactory();
        factories.add(factory);
        EntityManager manager = factory.createEntityManager();
        managers.add(manager);
        HabitEvidenceRepository repository = new HabitEvidenceRepository();
        ReflectionTestUtils.setField(repository, "entityManager", manager);
        return new HabitRankingService(repository, properties);
    }
}
