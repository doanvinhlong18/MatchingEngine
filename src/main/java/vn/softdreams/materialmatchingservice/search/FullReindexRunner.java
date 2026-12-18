package vn.softdreams.materialmatchingservice.search;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.boot.SpringApplication;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "material-matching.search.reindex", name = "enabled", havingValue = "true")
public class FullReindexRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(FullReindexRunner.class);
    private final MaterialSearchProperties properties;
    private final FullReindexCoordinator coordinator;
    private final ConfigurableApplicationContext context;

    public FullReindexRunner(MaterialSearchProperties properties, FullReindexCoordinator coordinator,
        ConfigurableApplicationContext context) {
        this.properties = properties;
        this.coordinator = coordinator;
        this.context = context;
    }

    @Override public void run(ApplicationArguments args) {
        if (!properties.getReindex().isExecute()) {
            log.warn("Full reindex is in dry-run mode. Set MATERIAL_SEARCH_REINDEX_EXECUTE=true to scan and switch aliases.");
            exitIfConfigured();
            return;
        }
        FullReindexCoordinator.ReindexReport report = coordinator.execute();
        log.info("Reindex READY scope={} index={} active={} source={} companyId={} L1={}", report.scope,
            report.physicalIndex, report.elasticsearchActiveDocuments, report.sourceId, report.companyId, report.l1);
        exitIfConfigured();
    }

    private void exitIfConfigured() {
        if (properties.getReindex().isExitAfterRun()) {
            int exitCode = SpringApplication.exit(context, () -> 0);
            System.exit(exitCode);
        }
    }
}
