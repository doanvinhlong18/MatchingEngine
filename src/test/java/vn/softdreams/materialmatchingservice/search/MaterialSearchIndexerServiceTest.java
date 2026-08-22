package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Collections;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import vn.softdreams.materialmatchingservice.cdc.CdcNormalizerProperties;

class MaterialSearchIndexerServiceTest {
    @Test
    void dirtyOffset100UsesVersion102AndKeepsTombstone() {
        UUID companyId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        MaterialDirtyEvent event = new MaterialDirtyEvent("eb99-gr1", "EB99_GR1", companyId, materialId, Collections.emptyMap());
        MaterialSearchAggregateRepository repository = mock(MaterialSearchAggregateRepository.class);
        MaterialSearchDocument tombstone = new MaterialSearchDocument();
        tombstone.setSourceId("eb99-gr1"); tombstone.setCompanyId(companyId.toString());
        tombstone.setMaterialGoodsId(materialId.toString()); tombstone.setDocumentId(event.aggregateKey());
        tombstone.setActive(false); tombstone.setTombstone(true);
        when(repository.reload(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(companyId),
            org.mockito.ArgumentMatchers.eq(materialId), org.mockito.ArgumentMatchers.anyMap(),
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong()))
            .thenReturn(tombstone);
        ElasticsearchMaterialStore store = mock(ElasticsearchMaterialStore.class);
        MaterialSearchIndexerService service = new MaterialSearchIndexerService(mock(MaterialDirtyEventParser.class), registry(),
            repository, mock(EmbeddingProvider.class), store, new MaterialSearchProperties(), new SimpleMeterRegistry());

        service.index(new ConsumerRecord<>("material-goods-dirty-v1", 1, 100L, event.aggregateKey(), "{}"), event);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.List<ElasticsearchMaterialStore.VersionedDocument>> captor = ArgumentCaptor.forClass(java.util.List.class);
        verify(store).bulkUpsert(captor.capture());
        assertThat(captor.getValue().get(0).getVersion()).isEqualTo(102L);
        assertThat(captor.getValue().get(0).getDocument().isTombstone()).isTrue();
    }

    private CdcSourceRegistry registry() {
        CdcNormalizerProperties properties = new CdcNormalizerProperties();
        CdcNormalizerProperties.Source source = new CdcNormalizerProperties.Source();
        source.setDatabase("EB99_GR1"); source.setRoutingKey("133_1");
        properties.setSources(Collections.singletonMap("eb99-gr1", source));
        return new CdcSourceRegistry(properties);
    }
}
