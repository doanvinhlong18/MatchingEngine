package vn.softdreams.materialmatchingservice.habit;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import vn.softdreams.grpc.materialmatching.InvoiceMatchingResult;
import vn.softdreams.grpc.materialmatching.MatchedMaterialGoods;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.repository.HabitEvidenceRepository;
import vn.softdreams.materialmatchingservice.repository.HabitEvidenceRepository.Evidence;

@Service
public class HabitRankingService {
    private static final Logger log = LoggerFactory.getLogger(HabitRankingService.class);
    private final HabitEvidenceRepository repository;
    private final HabitProperties properties;

    public HabitRankingService(HabitEvidenceRepository repository, HabitProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    public Map<String, InvoiceMatchingResult> apply(UUID companyId, String userId,
        Map<String, QueryFeatures> features, Map<String, InvoiceMatchingResult> baseline,
        Set<String> exactTop1, boolean allowServe) {
        if ((!properties.isShadowEnabled() && !properties.isServeEnabled()) || companyId == null || baseline.isEmpty()) {
            return baseline;
        }
        Set<String> keys = new HashSet<>();
        Set<UUID> ids = new HashSet<>();
        for (Map.Entry<String, InvoiceMatchingResult> entry : baseline.entrySet()) {
            QueryFeatures feature = features.get(entry.getKey());
            if (feature == null || exactTop1.contains(entry.getKey()) || !entry.getValue().hasMatched()) { continue; }
            keys.add(HabitKey.fromLexical(feature.getLexicalKey()));
            for (MatchedMaterialGoods candidate : candidates(entry.getValue())) {
                if (candidate.getRowsCount() > 0) {
                    try {
                        ids.add(UUID.fromString(candidate.getRows(0).getMaterialGoodsId()));
                    } catch (IllegalArgumentException invalidId) {
                        return baseline;
                    }
                }
            }
        }
        if (keys.isEmpty() || ids.isEmpty()) { return baseline; }
        Map<String, List<Evidence>> evidence = new HashMap<>();
        try {
            List<String> keyList = new ArrayList<>(keys);
            List<UUID> idList = new ArrayList<>(ids);
            for (int keyStart = 0; keyStart < keyList.size(); keyStart += 500) {
                for (int idStart = 0; idStart < idList.size(); idStart += 500) {
                    for (Evidence row : repository.find(companyId, HabitKey.VERSION,
                        keyList.subList(keyStart, Math.min(keyStart + 500, keyList.size())),
                        idList.subList(idStart, Math.min(idStart + 500, idList.size())))) {
                        String lookup = row.key + "|" + row.materialId;
                        evidence.computeIfAbsent(lookup, ignored -> new ArrayList<>()).add(row);
                    }
                }
            }
        } catch (Exception error) {
            log.warn("Habit read unavailable; keeping baseline: {}", error.getMessage());
            return baseline;
        }
        Map<String, InvoiceMatchingResult> result = new LinkedHashMap<>(baseline);
        for (Map.Entry<String, InvoiceMatchingResult> entry : baseline.entrySet()) {
            QueryFeatures feature = features.get(entry.getKey());
            InvoiceMatchingResult original = entry.getValue();
            if (feature == null || !original.hasMatched() || exactTop1.contains(entry.getKey())) { continue; }
            List<MatchedMaterialGoods> ordered = candidates(original);
            if (ordered.size() < 2 || ordered.stream().anyMatch(candidate -> candidate.getRowsCount() == 0)) { continue; }
            String key = HabitKey.fromLexical(feature.getLexicalKey());
            Map<String, Double> boosts = new HashMap<>();
            for (MatchedMaterialGoods candidate : ordered) {
                if (candidate.getRowsCount() == 0) { continue; }
                String id = UUID.fromString(candidate.getRows(0).getMaterialGoodsId()).toString();
                boosts.put(id, boost(evidence.getOrDefault(key + "|" + id, java.util.Collections.emptyList()), userId));
            }
            double baseTop = ordered.get(0).getScore();
            ordered.sort(Comparator.comparingInt((MatchedMaterialGoods candidate) ->
                    baseTop - candidate.getScore() > properties.getMaximumGap() ? 1 : 0)
                .thenComparing(Comparator.comparingDouble((MatchedMaterialGoods candidate) ->
                    candidate.getScore() + boosts.getOrDefault(
                        UUID.fromString(candidate.getRows(0).getMaterialGoodsId()).toString(), 0d)).reversed()));
            if (ordered.equals(candidates(original))) { continue; }
            if (!ordered.get(0).getRows(0).getMaterialGoodsId().equals(original.getMatched().getRows(0).getMaterialGoodsId())) {
                log.info("Habit shadow changed Top-1; serve={}", properties.isServeEnabled() && allowServe);
            }
            if (properties.isServeEnabled() && allowServe) {
                InvoiceMatchingResult.Builder updated = original.toBuilder().clearCandidates();
                updated.setMatched(ordered.get(0));
                updated.setConfidence(ordered.get(0).getScore());
                for (int index = 1; index < ordered.size(); index++) { updated.addCandidates(ordered.get(index)); }
                result.put(entry.getKey(), updated.build());
            }
        }
        return result;
    }

    private double boost(Collection<Evidence> rows, String userId) {
        double personal = 0d, companyPositive = 0d, companyNegative = 0d;
        int supporters = 0;
        for (Evidence row : rows) {
            if (row.userId.equals(userId) && row.positive >= 2) {
                personal = properties.getUserMaxBoost() * ratio(row.positive, row.negative);
            }
            if (row.positive > 0) { supporters++; }
            companyPositive += Math.min(3, row.positive);
            companyNegative += Math.min(3, row.negative);
        }
        return personal + (supporters >= 2 ? properties.getCompanyMaxBoost() *
            ratio(companyPositive, companyNegative) : 0d);
    }

    private static double ratio(double positive, double negative) {
        return Math.max(-1d, Math.min(1d, (positive - negative) / (positive + negative + 2d)));
    }

    private static List<MatchedMaterialGoods> candidates(InvoiceMatchingResult result) {
        List<MatchedMaterialGoods> rows = new ArrayList<>();
        rows.add(result.getMatched());
        rows.addAll(result.getCandidatesList());
        return rows;
    }

}
