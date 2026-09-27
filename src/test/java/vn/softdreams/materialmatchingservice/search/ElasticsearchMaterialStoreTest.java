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
}
