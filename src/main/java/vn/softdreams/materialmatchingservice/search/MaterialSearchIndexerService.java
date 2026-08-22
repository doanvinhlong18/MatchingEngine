package vn.softdreams.materialmatchingservice.search;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Collections;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnExpression("${material-matching.search.indexer.enabled:false} && ${material-matching.search.indexer.workers-enabled:true}")
public class MaterialSearchIndexerService {
    private final MaterialDirtyEventParser parser;
    private final CdcSourceRegistry sourceRegistry;
    private final MaterialSearchAggregateRepository aggregateRepository;
    private final EmbeddingProvider embeddingProvider;
    private final ElasticsearchMaterialStore store;
    private final MaterialSearchProperties properties;
    private final MeterRegistry meterRegistry;

    public MaterialSearchIndexerService(MaterialDirtyEventParser parser, CdcSourceRegistry sourceRegistry,
        MaterialSearchAggregateRepository aggregateRepository, EmbeddingProvider embeddingProvider,
        ElasticsearchMaterialStore store, MaterialSearchProperties properties, MeterRegistry meterRegistry) {
        this.parser = parser;
        this.sourceRegistry = sourceRegistry;
        this.aggregateRepository = aggregateRepository;
        this.embeddingProvider = embeddingProvider;
        this.store = store;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
    }

    public MaterialDirtyEvent parse(ConsumerRecord<String, String> record) { return parser.parse(record); }

    public void index(ConsumerRecord<String, String> record, MaterialDirtyEvent event) {
        CdcSourceRegistry.Source source = sourceRegistry.requireBySourceId(event.getSourceId());
        MaterialSearchDocument document = aggregateRepository.reload(source, event.getCompanyId(), event.getMaterialGoodsId(),
            event.getSourcePosition(), record.topic(), record.partition(), record.offset());
        if (document.isActive()) {
            float[] vector = embeddingProvider.embedPassages(Collections.singletonList(document.getSemanticText())).get(0);
            if (vector.length != properties.getEmbedding().getDimensions()) {
                throw new EmbeddingException("Unexpected embedding dimension: " + vector.length);
            }
            document.setEmbedding(vector);
            document.setEmbeddingModelId(embeddingProvider.modelId());
        }
        store.bulkUpsert(Collections.singletonList(new ElasticsearchMaterialStore.VersionedDocument(document, record.offset() + 2L)));
        meterRegistry.counter("material_matching.search.indexer", "outcome", document.isActive() ? "upsert" : "tombstone").increment();
    }
}
