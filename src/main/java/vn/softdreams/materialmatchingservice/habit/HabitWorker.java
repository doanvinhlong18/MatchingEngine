package vn.softdreams.materialmatchingservice.habit;

import java.util.UUID;
import javax.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import vn.softdreams.materialmatchingservice.config.multirouting.MaterialMatchingDataSourceContextHolder;
import vn.softdreams.materialmatchingservice.query.QueryProcessor;
import vn.softdreams.materialmatchingservice.repository.HabitMappingRepository;
import vn.softdreams.materialmatchingservice.repository.HabitMappingRepository.Current;
import vn.softdreams.materialmatchingservice.repository.HabitMappingRepository.Event;
import vn.softdreams.materialmatchingservice.search.CdcSourceRegistry;

@Component
@EnableScheduling
public class HabitWorker {
    private static final Logger log = LoggerFactory.getLogger(HabitWorker.class);
    private final HabitProperties properties;
    private final CdcSourceRegistry sources;
    private final HabitBatchProcessor processor;

    public HabitWorker(HabitProperties properties, CdcSourceRegistry sources, HabitBatchProcessor processor) {
        this.properties = properties;
        this.sources = sources;
        this.processor = processor;
    }

    @PostConstruct
    public void validateSources() {
        if (properties.isWorkerEnabled() &&
            sources.all().stream().noneMatch(source -> source.getPrimaryRoutingKey() != null)) {
            throw new IllegalStateException("Habit worker requires configured routed business databases");
        }
    }

    @Scheduled(fixedDelayString = "${material-matching.habit.poll-delay-ms:1000}")
    public void poll() {
        if (!properties.isWorkerEnabled()) { return; }
        for (CdcSourceRegistry.Source source : sources.all()) {
            if (source.getPrimaryRoutingKey() == null) { continue; }
            try {
                MaterialMatchingDataSourceContextHolder.set(source.getPrimaryRoutingKey());
                processor.processBatch();
            } catch (Exception error) {
                log.error("Habit worker failed for source {}", source.getSourceId(), error);
            } finally {
                MaterialMatchingDataSourceContextHolder.clear();
            }
        }
    }
}

@Component
class HabitBatchProcessor {
    private final HabitMappingRepository repository;
    private final QueryProcessor queryProcessor;

    HabitBatchProcessor(HabitMappingRepository repository, QueryProcessor queryProcessor) {
        this.repository = repository;
        this.queryProcessor = queryProcessor;
    }

    @Transactional
    public void processBatch() {
        if (!repository.tryAcquireBatchLock()) { return; }
        for (Event event : repository.findPending()) {
            boolean deletion = "DELETE".equals(event.actionType);
            if (event.userId == null || event.invoiceId == null || event.itemId == null ||
                (!deletion && (event.rawInput == null || event.materialId == null || event.actionType == null))) {
                repository.markProcessed(event.id);
                continue;
            }
            String normalized = deletion ? null : queryProcessor.process(event.rawInput, event.companyId).getLexicalKey();
            String key = deletion ? "" : HabitKey.fromLexical(normalized);
            apply(event, key);
            repository.markProcessed(event.id,
                normalized == null ? null : normalized.substring(0, Math.min(512, normalized.length())));
        }
    }

    void apply(Event event, String key) {
        Current old = repository.findCurrent(event.companyId, event.invoiceId, event.itemId);
        if (old != null) {
            if (old.eventId.equals(event.eventId) || old.createdAt.isAfter(event.createdAt) ||
                (old.materialId == null && old.createdAt.equals(event.createdAt))) { return; }
            if (old.materialId != null) {
                repository.adjust(event.companyId, old.userId, old.version, old.key, old.materialId, -1, 0);
            }
            if (old.rejectedId != null) {
                repository.adjust(event.companyId, old.userId, old.version, old.key, old.rejectedId, 0, -1);
            }
        }
        boolean deletion = "DELETE".equals(event.actionType);
        UUID rejected = !deletion && event.top1 != null && !event.top1.equals(event.materialId) ? event.top1 : null;
        if (!deletion) {
            repository.adjust(event.companyId, event.userId, HabitKey.VERSION, key, event.materialId, 1, 0);
        }
        if (rejected != null) {
            repository.adjust(event.companyId, event.userId, HabitKey.VERSION, key, rejected, 0, 1);
        }
        String storedKey = deletion && old != null ? old.key : key;
        if (old == null) {
            repository.insertCurrent(event, HabitKey.VERSION, storedKey, rejected);
        } else {
            repository.updateCurrent(event, HabitKey.VERSION, storedKey, rejected);
        }
    }
}
