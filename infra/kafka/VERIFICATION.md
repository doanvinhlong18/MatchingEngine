# Kafka local runtime verification

Verified on 2026-08-20 with Docker Engine `29.7.2`.

## Passed

- `docker compose config --quiet`.
- Kafka broker runtime: `4.0.2`.
- Kafka Connect runtime: `4.0.2`.
- Debezium SQL Server connector plugin: `3.2.6.Final`.
- Kafbat Kafka UI: `v1.5.0`, healthy at `http://localhost:8081`.
- Plugin archive SHA-512: `ec025a6b0e69b097ca5b7896af9a0dc3025713f3f82eb931410158747dd83e95912ea46f0bb032b9623b921497122f04db67d47f539b020732455185c9463bc3`.
- Broker, Kafka Connect and Kafka UI health checks.
- Required Connect internal, schema-history, CDC raw, dirty, retry, DLQ and smoke topics.
- Phase 2.3 two-source config: `eb99-gr1/EB99_GR1` and `eb99-gr2/EB99_GR2`.
- Eight Debezium raw topics, two isolated schema-history topics, two transaction topics, two heartbeat topics và `material-alias-dirty-v1` were bootstrapped successfully.
- Schema-history topics use one partition and `cleanup.policy=delete`; compacted schema history is invalid because Debezium can write records with null keys.
- Connector template statically verified with `snapshot.mode=no_data`, four captured tables, raw envelope, transaction metadata and tombstones disabled.
- PowerShell parser, connector/source JSON and `docker compose config --quiet` pass.
- Produce-consume correlation IDs:
  - `1afaed1a841c4e0c831fe2122ffe9dd1`
  - `9757692407db496ba76394aca7ea868d` after container restart.
  - `8c11201ece6f4eba8a9a4c371cb5b01b` after adding Kafka UI.
  - `bd79de1855f24b8d99be39366724fc4c` after Phase 2.3 topic/config expansion.
  - `1e5d9bd7ae1246c2a35e451b33f90e9d` after transaction/heartbeat topic expansion.
  - `08775ef26bff49428fad25ae98382d0d` after Kafka/Connect/UI container restart.
  - `07a182408b854164b2ee672165584d5b` after adding SQLCMD-variable regression validation.
  - `70924c682e634b46a6e5e587fa5a7f77` after Phase 2.4 topics and bounded smoke-consumer timeout.
- Topic bootstrap rerun completed successfully.
- Phase 2.3 bootstrap rerun over every existing topic completed without duplicate-topic errors.
- `stop.ps1` followed by `start.ps1` preserved the named volume; smoke topic end offset was `4` after restart.
- Direct container restart preserved the Phase 2.3 topic set and smoke-topic end offset before the post-restart correlation test.
- Both live connectors, `material-goods-eb99-gr1-local` and `material-goods-eb99-gr2-local`, and their tasks reached `RUNNING`; GR1 schema-history offset reached `3`, heartbeat was reported and no new Connect error appeared after the heartbeat interval.
- Registration polling now treats an immediate status `404` as a transient creation race and fails fast on a real connector/task `FAILED` state.
- SQL scripts no longer declare inline `:setvar` placeholders, which previously overrode the database name passed by `sqlcmd -v`; infrastructure validation rejects this regression.
- `dbo.MaterialAlias` migration was applied idempotently to both sources; all four source tables have primary keys and table-level CDC enabled.
- Source preflight passes on both databases with SQL Server Agent `Running`.
- GR1 probe `4e68f7f3e3c9` and GR2 probe `202288334e69` completed exact-ID cleanup.
- All eight source/table probe checks contain `c/u/d`, valid `before/after`, `change_lsn`, `commit_lsn` and transaction metadata.
- Probe and cleanup scripts set the SQL Server session options required by indexed views/computed-column indexes; infrastructure validation protects this requirement.
- Phase 2.4 bootstrapped `material-change-normalizer-retry-{1m,10m,1h}-v1` with 30-day local retention and `material-change-normalizer-dlq-v1` with `retention.ms=-1`.
- `mvn -Dtest=RawCdcParserTest,CdcChangeMapperTest,CdcNormalizerOffsetTest test`: 11 tests passed for four tables, `c/u/d/r`, company/parent/scope changes, paged Unit fan-out, offset `100` poison/transient/unknown behavior, publish failure and the post-publish/pre-commit crash window.
- DLQ replay CLI dry-run matched the GR2 poison record with `execute=false`, republished nothing and exited one-shot successfully.
- `mvn -Dtest=CdcKafkaClientIT test`: Java client `4.0.2` produced with idempotence/`acks=all`, two consumers rebalanced, manual offset commit succeeded and a restarted consumer observed the committed offset against broker `apache/kafka:4.0.2`.
- Live normalizer joined `material-change-normalizer-v1` with six raw workers and `material-change-normalizer-retry-v1` with three retry workers; Kafka UI/consumer-group output showed zero lag after catch-up.
- Staged GR1/GR2 probe emitted `MATERIAL_GOODS_CHANGED`, `CONVERT_UNIT_CHANGED`, `UNIT_CHANGED` and alias upsert/change/removal events. Every inspected dirty event had `schemaVersion=1`, deterministic `eventId`, `changeLsn`, `commitLsn` and transaction ID.
- Post-probe read-only checks found no `CDC_PROBE_` rows in `Unit`, `MaterialGoods`, `MaterialGoodsConvertUnit` or `MaterialAlias` on either database.
- Compile and PowerShell parser validation passed for normalizer, staged probe, dirty-event consumer/verifier and dry-run-first DLQ replay CLI.
- Full `mvn test`: 34 tests, 0 failures, 0 errors, 1 skipped opt-in offline benchmark.

## Not covered yet

- Connectors currently use `sa` temporarily for local/dev verification; migration to dedicated least-privilege CDC readers remains required.
- Dev/UAT security, monitoring and multi-broker topology.
- Retention-vs-recovery-SLA alerting and production monitoring rules; metrics are emitted by the service but alert provisioning is environment work.
- Search indexer, full reindex/barrier, VectorDB, embedding and semantic retrieval.
