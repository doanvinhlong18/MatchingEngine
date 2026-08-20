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
- Produce-consume correlation IDs:
  - `1afaed1a841c4e0c831fe2122ffe9dd1`
  - `9757692407db496ba76394aca7ea868d` after container restart.
  - `8c11201ece6f4eba8a9a4c371cb5b01b` after adding Kafka UI.
- Topic bootstrap rerun completed successfully.
- `stop.ps1` followed by `start.ps1` preserved the named volume; smoke topic end offset was `4` after restart.

## Not covered yet

- Connecting to a real non-production SQL Server.
- Enabling and validating SQL Server CDC/Agent jobs.
- Registering a live connector and validating `INSERT`/`UPDATE`/`DELETE` envelopes and LSN values.
- Dev/UAT security, monitoring and multi-broker topology.
