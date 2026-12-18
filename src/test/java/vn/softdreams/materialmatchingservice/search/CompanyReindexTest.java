package vn.softdreams.materialmatchingservice.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import vn.softdreams.materialmatchingservice.util.SqlServerUuidCodec;

class CompanyReindexTest {
    private static final UUID COMPANY = UUID.fromString("47806828-dd34-4a14-877c-f0e80b680294");
    private static final UUID ITEM = UUID.fromString("12345678-1234-4567-89ab-123456789abc");
    private final CdcSourceRegistry.Source source = new CdcSourceRegistry.Source(
        "eb99-gr1", "EB133_GR1", "133_1", List.of("133_1", "200_1"));
    private final MaterialSearchProperties properties = new MaterialSearchProperties();
    private final CdcSourceRegistry registry = mock(CdcSourceRegistry.class);
    private final MaterialSearchAggregateRepository repository = mock(MaterialSearchAggregateRepository.class);
    private final EmbeddingProvider embeddings = mock(EmbeddingProvider.class);
    private final ElasticsearchMaterialStore store = mock(ElasticsearchMaterialStore.class);

    CompanyReindexTest() {
        properties.getReindex().setCompanyId(COMPANY);
        properties.getReindex().setSourceId(source.getSourceId());
        // No Kafka broker is needed for a company snapshot.
        properties.getIndexer().setBootstrapServers("invalid:1");
        when(registry.requireBySourceId(source.getSourceId())).thenReturn(source);
    }

    @Test
    void companyAndCursorAreBoundAsDatabaseUuidsInEveryPage() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        MaterialSearchAggregateRepository actual = new MaterialSearchAggregateRepository(jdbc, null);
        actual.findActivePage(source, COMPANY, ITEM, 500);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(), args.capture(), any(RowMapper.class));
        assertThat(sql.getValue()).contains("CompanyID = ?", "ID > ?");
        assertThat(args.getValue()).containsExactly(
            SqlServerUuidCodec.toDatabaseUuid(COMPANY), SqlServerUuidCodec.toDatabaseUuid(ITEM), 500);
    }

    @Test
    void scansOnlySelectedCompanyAndActivatesAliasAfterValidation() {
        stubItem(COMPANY);
        when(store.countActive(source.getSourceId(), COMPANY.toString())).thenReturn(1L);
        when(store.countActive()).thenReturn(1L);
        FullReindexCoordinator.ReindexReport report = coordinator().execute();
        verify(registry, never()).all();
        verify(repository, never()).findActivePage(any(), any(), anyInt());
        verify(repository).findActivePage(source, COMPANY, ITEM, 500);
        InOrder order = inOrder(store);
        order.verify(store).refresh();
        order.verify(store).countActive(source.getSourceId(), COMPANY.toString());
        order.verify(store).countActive();
        order.verify(store).activateReadAlias();
        assertThat(report.scope).isEqualTo("COMPANY_SNAPSHOT");
        assertThat(report.companyId).isEqualTo(COMPANY);
        assertThat(report.snapshotActiveDocuments).isEqualTo(1L);
        assertThat(report.l0).isEmpty();
        assertThat(report.l1).isEmpty();
    }

    @Test
    void missingSourceCannotFallBackToAFullScan() {
        properties.getReindex().setSourceId(null);
        assertThatThrownBy(() -> coordinator().execute()).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(repository, store);
    }

    @Test
    void globalCdcWorkersCannotWriteIntoCompanySnapshot() {
        properties.getIndexer().setEnabled(true);
        assertThatThrownBy(() -> coordinator().execute()).hasMessageContaining("Disable indexer workers");
        verifyNoInteractions(repository, store);
    }

    @Test
    void rejectsRowsOfAnotherCompanyBeforeIndexing() {
        stubItem(UUID.randomUUID());
        assertThatThrownBy(() -> coordinator().execute()).hasMessageContaining("different company");
        verify(store, never()).bulkUpsert(any());
        verify(store, never()).activateReadAlias();
    }

    @Test
    void emptyCompanyCannotReplaceReadAlias() {
        when(repository.findActivePage(source, COMPANY, null, 500)).thenReturn(Collections.emptyList());
        assertThatThrownBy(() -> coordinator().execute()).hasMessageContaining("Company reindex validation failed");
        verify(store, never()).activateReadAlias();
    }

    @Test
    void indexContainingAnotherTenantCannotReplaceReadAlias() {
        stubItem(COMPANY);
        when(store.countActive(source.getSourceId(), COMPANY.toString())).thenReturn(1L);
        when(store.countActive()).thenReturn(2L);
        assertThatThrownBy(() -> coordinator().execute()).hasMessageContaining("Company reindex validation failed");
        verify(store, never()).activateReadAlias();
    }

    private void stubItem(UUID returnedCompany) {
        when(repository.findActivePage(source, COMPANY, null, 500)).thenReturn(
            List.of(new MaterialSearchAggregateRepository.MaterialIdentity(ITEM, returnedCompany)));
        when(repository.findActivePage(source, COMPANY, ITEM, 500)).thenReturn(Collections.emptyList());
        MaterialSearchDocument document = new MaterialSearchDocument();
        document.setSourceId(source.getSourceId()); document.setCompanyId(returnedCompany.toString());
        document.setMaterialGoodsId(ITEM.toString()); document.setActive(true); document.setSemanticText("item");
        when(repository.reload(eq(source), eq(COMPANY), eq(ITEM), anyMap(), anyString(), anyInt(), anyLong()))
            .thenReturn(document);
        when(embeddings.embedPassages(List.of("item"))).thenReturn(List.of(new float[384]));
    }

    private FullReindexCoordinator coordinator() {
        return new FullReindexCoordinator(properties, registry, repository, embeddings, store,
            new ObjectMapper(), new SimpleMeterRegistry());
    }
}
