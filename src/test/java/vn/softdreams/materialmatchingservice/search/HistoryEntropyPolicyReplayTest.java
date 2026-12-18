package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import vn.softdreams.materialmatchingservice.query.*;

/** Checks Python calibration routing against the actual Java gate, without SQL/ES/model calls. */
class HistoryEntropyPolicyReplayTest {
    @Test void replayStoredShortlistsThroughActualGate() throws Exception {
        String directory=System.getProperty("gate.replay");
        Assumptions.assumeTrue(directory!=null,"Stored gate replay is opt-in");
        ObjectMapper mapper=new ObjectMapper();Path root=Path.of(directory);
        JsonNode expected=mapper.readTree(root.resolve("routing-expectations.json").toFile());
        JsonNode rows=mapper.readTree(root.resolve("baseline-after-all.json").toFile()).path("rows");
        java.util.Map<String,String> codes=new java.util.HashMap<>();
        for(JsonNode item:mapper.readTree(root.resolve("catalog-after.json").toFile())){
            String id=vn.softdreams.materialmatchingservice.util.SqlServerUuidCodec.toApplicationUuid(
                java.util.UUID.fromString(item.path("id_db").asText())).toString();
            codes.put(id,item.path("code").asText());
        }
        MaterialSearchProperties p=new MaterialSearchProperties();
        p.getAdaptive().setRequireRetrievalEvidence(true);
        p.getAdaptive().setGatePolicyFile(root.resolve("calibrated-policy.json").toString());
        ConfidenceGate gate=new ConfidenceGate(p,mapper);
        QueryNormalizer normalizer=new QueryNormalizer();AttributeExtractor extractor=new AttributeExtractor();
        int accepted=0;
        for(JsonNode row:rows){
            String text=row.path("query").asText();String sem=normalizer.toEmbeddingText(text);
            String working=new UnitNormalizer().normalize(normalizer.toUnaccentedLower(sem));
            QueryFeatures q=new QueryFeatures(text,sem,working.toUpperCase(java.util.Locale.ROOT),working,
                normalizer.tokenize(working),extractor.extract(text));
            JsonNode f=row.path("features");int exact=f.path("exactCount").asInt();
            List<HybridMaterialCandidate> pool=new ArrayList<>();
            for(int i=0;i<row.path("top5").size();i++){
                JsonNode c=row.path("top5").get(i);MaterialSearchDocument d=new MaterialSearchDocument();
                d.setMaterialGoodsId(c.path("id").asText());d.setMaterialGoodsName(c.path("name").asText());
                d.setMaterialGoodsCode(codes.get(d.getMaterialGoodsId()));
                pool.add(new HybridMaterialCandidate(d,c.path("score").asDouble(),i<exact,0));
            }
            MaterialSearchDocument first=pool.get(0).getDocument(),second=pool.get(1).getDocument();
            List<MaterialSearchHit> lexical=List.of(new MaterialSearchHit(first,1,.9),new MaterialSearchHit(second,2,.8));
            List<MaterialSearchHit> semantic=f.path("branchAgreement").asBoolean()?lexical:
                List.of(new MaterialSearchHit(second,1,.9),new MaterialSearchHit(first,2,.8));
            AttributeValidationResult validation=new AttributeValidationResult();
            if(f.path("hardConflict").asBoolean()){validation.hardConflict("stored_conflict");}
            boolean easy=gate.evaluate(q,pool,new HybridSearchBranches(lexical,semantic,f.path("semanticAvailable").asBoolean()),
                row.path("reason").asText().equals("unique_literal_exact"),validation).isEasy();
            assertThat(easy).as(row.path("queryId").asText()+": "+text).isEqualTo(expected.path(row.path("queryId").asText()).asBoolean());
            if(easy){accepted++;}
        }
        assertThat(rows.size()).isEqualTo(expected.size());
        System.out.println("JAVA GATE REPLAY rows="+rows.size()+" baselineAccepted="+accepted);
    }
}
