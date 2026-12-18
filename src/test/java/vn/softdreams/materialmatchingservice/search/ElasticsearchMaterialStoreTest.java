package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.http.entity.ContentType;
import org.apache.http.nio.entity.NStringEntity;
import org.apache.http.util.EntityUtils;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.Response;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ElasticsearchMaterialStoreTest {
    @Test
    void thesisModelCodesReceiveLiteralClausesWithoutRemovingTenantFilters() throws Exception {
        MaterialSearchProperties properties = new MaterialSearchProperties();
        properties.getAdaptive().setModelCodeRetrievalEnabled(true);
        JsonNode should = lexicalShould(properties, new MaterialSearchQuery("BUGI NGK CPR6EA 9", "bugi ngk cpr6ea 9",
            "bugi ngk cpr6ea 9", "bugi ngk", java.util.List.of("CPR6EA-9"), null));
        assertThat(should.toString()).contains("CPR6EA-9", "CPR6EA 9");
        boolean found = false;
        for (JsonNode clause : should) {
            if ("CPR6EA-9".equals(clause.path("match_phrase").path("materialGoodsName").path("query").asText())) {
                found = true;
                assertThat(clause.path("match_phrase").path("materialGoodsName").has("fuzziness")).isFalse();
            }
        }
        assertThat(found).isTrue();
    }

    @Test
    void companySnapshotCountKeepsAllTenantFilters() throws Exception {
        RestClient client = mock(RestClient.class);
        Response response = mock(Response.class);
        when(response.getEntity()).thenReturn(new NStringEntity("{\"count\":1309}", ContentType.APPLICATION_JSON));
        when(client.performRequest(any(Request.class))).thenReturn(response);
        ObjectMapper mapper = new ObjectMapper();
        ElasticsearchMaterialStore store = new ElasticsearchMaterialStore(
            client, mapper, new MaterialSearchProperties(), new SimpleMeterRegistry());
        assertThat(store.countActive("eb99-gr1", "tenant")).isEqualTo(1309L);
        ArgumentCaptor<Request> request = ArgumentCaptor.forClass(Request.class);
        verify(client).performRequest(request.capture());
        JsonNode filters = mapper.readTree(EntityUtils.toByteArray(request.getValue().getEntity()))
            .path("query").path("bool").path("filter");
        assertThat(filters.size()).isEqualTo(3);
        assertThat(filters.toString()).contains("\"sourceId\":{\"value\":\"eb99-gr1\"}",
            "\"companyId\":{\"value\":\"tenant\"}", "\"isActive\":{\"value\":true}");
    }

    @Test
    void exactProofCountsEntireTenantAndRejectsDuplicateOrPartialResults() throws Exception {
        RestClient client = mock(RestClient.class); Response response = mock(Response.class);
        when(response.getEntity()).thenReturn(new NStringEntity("{\"responses\":[" +
            "{\"hits\":{\"total\":{\"value\":1,\"relation\":\"eq\"},\"hits\":[{\"_source\":{\"materialGoodsId\":\"id-1\"}}]}}," +
            "{\"hits\":{\"total\":{\"value\":2,\"relation\":\"eq\"},\"hits\":[]}}," +
            "{\"timed_out\":true,\"hits\":{\"total\":{\"value\":1,\"relation\":\"eq\"},\"hits\":[{\"_source\":{\"materialGoodsId\":\"id-1\"}}]}}]}", ContentType.APPLICATION_JSON));
        when(client.performRequest(any(Request.class))).thenReturn(response);
        ElasticsearchMaterialStore store = new ElasticsearchMaterialStore(client, new ObjectMapper(), new MaterialSearchProperties(), new SimpleMeterRegistry());
        MaterialSearchDocument document = new MaterialSearchDocument(); document.setMaterialGoodsId("id-1");
        document.setMaterialGoodsName("But bi"); document.setMaterialGoodsCode("BB01");
        java.util.List<String> unique = store.uniqueExactCandidates("source", "tenant", java.util.List.of(document, document, document));
        assertThat(unique.get(0)).isEqualTo("id-1"); assertThat(unique.get(1)).isNull(); assertThat(unique.get(2)).isNull();
        ArgumentCaptor<Request> request = ArgumentCaptor.forClass(Request.class); verify(client).performRequest(request.capture());
        String body = EntityUtils.toString(request.getValue().getEntity());
        assertThat(body).contains("track_total_hits", "materialGoodsName.raw", "normalizedName", "normalizedCode",
            "companyId", "tenant", "sourceId", "isActive");
    }

    @Test
    void countActiveBuildsValidTermQuery() throws Exception {
        RestClient client = mock(RestClient.class);
        Response response = mock(Response.class);
        when(response.getEntity()).thenReturn(new NStringEntity("{\"count\":54777}", ContentType.APPLICATION_JSON));
        when(client.performRequest(any(Request.class))).thenReturn(response);
        ObjectMapper mapper = new ObjectMapper();
        MaterialSearchProperties properties = new MaterialSearchProperties();
        properties.setPhysicalIndex("material-goods-v1-000001");
        ElasticsearchMaterialStore store = new ElasticsearchMaterialStore(
            client, mapper, properties, new SimpleMeterRegistry());

        long count = store.countActive();

        ArgumentCaptor<Request> request = ArgumentCaptor.forClass(Request.class);
        verify(client).performRequest(request.capture());
        JsonNode body = mapper.readTree(EntityUtils.toByteArray(request.getValue().getEntity()));
        assertThat(request.getValue().getEndpoint()).isEqualTo("/material-goods-v1-000001/_count");
        assertThat(body.path("query").path("term").path("isActive").path("value").asBoolean()).isTrue();
        assertThat(count).isEqualTo(54777L);
    }

    @Test
    void lexicalQueryRewardsNamesCoveringMostQueryTerms() throws Exception {
        JsonNode should = lexicalShould(8d);
        JsonNode coverage = null;
        for (JsonNode clause : should) {
            if (clause.has("match")) { coverage = clause.path("match").path("materialGoodsName"); }
        }
        assertThat(coverage).isNotNull();
        assertThat(coverage.path("query").asText()).isEqualTo("thuoc la 0");
        assertThat(coverage.path("minimum_should_match").asText()).isEqualTo("2<75%");
        assertThat(coverage.path("boost").asDouble()).isEqualTo(8d);
    }

    @Test
    void zeroCoverageBoostKeepsLegacyLexicalQuery() throws Exception {
        JsonNode should = lexicalShould(0d);
        assertThat(should).hasSize(3);
        for (JsonNode clause : should) { assertThat(clause.has("match")).isFalse(); }
    }

    @Test
    void lexicalQueryAddsAccentBigramAndHeadClausesOnVietnameseSubfields() throws Exception {
        MaterialSearchProperties properties = new MaterialSearchProperties();
        JsonNode should = lexicalShould(properties, new MaterialSearchQuery(
            "BA ROI KHO DAU HU", "ba roi kho dau hu", "ba rọi kho đậu hủ", "ba rọi", null));

        assertThat(clause(should, "match", "materialGoodsName.vi").path("query").asText()).isEqualTo("ba rọi kho đậu hủ");
        assertThat(clause(should, "match", "materialGoodsName.vi").path("boost").asDouble()).isEqualTo(properties.getLexicalAccentBoost());
        assertThat(clause(should, "match", "materialGoodsName.vi_bigram").path("boost").asDouble())
            .isEqualTo(properties.getLexicalBigramBoost() / 2d);
        assertThat(clause(should, "match", "materialGoodsName.bigram").path("query").asText()).isEqualTo("ba rọi kho đậu hủ");
        assertThat(clause(should, "match_phrase", "materialGoodsName.vi").path("query").asText()).isEqualTo("ba rọi");
        assertThat(clause(should, "match_phrase", "materialGoodsName").path("query").asText()).isEqualTo("ba rọi");
        assertThat(clause(should, "match_phrase", "materialGoodsName").path("boost").asDouble())
            .isEqualTo(properties.getLexicalHeadBoost() / 2d);
    }

    @Test
    void zeroVietnameseBoostsDropTheNewClauses() throws Exception {
        MaterialSearchProperties properties = new MaterialSearchProperties();
        properties.setLexicalCoverageBoost(0d);
        properties.setLexicalAccentBoost(0d);
        properties.setLexicalBigramBoost(0d);
        properties.setLexicalHeadBoost(0d);
        JsonNode should = lexicalShould(properties, new MaterialSearchQuery(
            "OC HUONG CHAY TOI", "oc huong chay toi", "ốc hương cháy tỏi", "ốc hương", null));
        assertThat(should).hasSize(3);
    }

    private static JsonNode clause(JsonNode should, String type, String field) {
        for (JsonNode clause : should) {
            if (clause.path(type).has(field)) { return clause.path(type).path(field); }
        }
        throw new AssertionError("Missing " + type + " clause on " + field + ": " + should);
    }

    private JsonNode lexicalShould(double coverageBoost) throws Exception {
        MaterialSearchProperties properties = new MaterialSearchProperties();
        properties.setLexicalCoverageBoost(coverageBoost);
        return lexicalShould(properties, new MaterialSearchQuery("THUOC LA 0", "thuoc la 0", null));
    }

    private JsonNode lexicalShould(MaterialSearchProperties properties, MaterialSearchQuery query) throws Exception {
        RestClient client = mock(RestClient.class);
        Response response = mock(Response.class);
        when(response.getEntity()).thenReturn(new NStringEntity(
            "{\"responses\":[{\"hits\":{\"hits\":[]}}]}", ContentType.APPLICATION_JSON));
        when(client.performRequest(any(Request.class))).thenReturn(response);
        ObjectMapper mapper = new ObjectMapper();
        ElasticsearchMaterialStore store = new ElasticsearchMaterialStore(
            client, mapper, properties, new SimpleMeterRegistry());

        store.search("eb99-gr2", "company", java.util.Collections.singletonList(query));

        ArgumentCaptor<Request> request = ArgumentCaptor.forClass(Request.class);
        verify(client).performRequest(request.capture());
        String[] lines = EntityUtils.toString(request.getValue().getEntity(), java.nio.charset.StandardCharsets.UTF_8).split("\n");
        return mapper.readTree(lines[1]).path("query").path("bool").path("should");
    }
}
