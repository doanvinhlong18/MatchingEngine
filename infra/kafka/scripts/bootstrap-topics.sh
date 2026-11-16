#!/usr/bin/env bash
set -euo pipefail

BOOTSTRAP_SERVERS="${KAFKA_BOOTSTRAP_SERVERS:-kafka:29092}"
DEFAULT_PARTITIONS="${KAFKA_DEFAULT_PARTITIONS:-6}"
RAW_RETENTION_MS="${KAFKA_RAW_RETENTION_MS:-604800000}"
DLQ_RETENTION_MS="${KAFKA_DLQ_RETENTION_MS:-2592000000}"
NORMALIZER_RETRY_RETENTION_MS="${KAFKA_NORMALIZER_RETRY_RETENTION_MS:-2592000000}"
KAFKA_TOPICS="/opt/kafka/bin/kafka-topics.sh"
KAFKA_CONFIGS="/opt/kafka/bin/kafka-configs.sh"

create_topic() {
  local name="$1"
  local partitions="$2"
  local cleanup_policy="$3"
  local retention_ms="$4"

  "$KAFKA_TOPICS" \
    --bootstrap-server "$BOOTSTRAP_SERVERS" \
    --create \
    --if-not-exists \
    --topic "$name" \
    --partitions "$partitions" \
    --replication-factor 1

  "$KAFKA_CONFIGS" \
    --bootstrap-server "$BOOTSTRAP_SERVERS" \
    --alter \
    --entity-type topics \
    --entity-name "$name" \
    --add-config "cleanup.policy=${cleanup_policy},retention.ms=${retention_ms}"
}

create_topic "__material_goods_connect_configs" 1 compact -1
create_topic "__material_goods_connect_offsets" 1 compact -1
create_topic "__material_goods_connect_status" 1 compact -1
create_topic "schemahistory.material-goods-eb99-gr1-local-v2" 1 delete -1
create_topic "schemahistory.material-goods-eb99-gr2-local-v2" 1 delete -1

for source in "eb99-gr1:EB99_GR1" "eb99-gr2:EB99_GR2"; do
  source_id="${source%%:*}"
  database_name="${source##*:}"
  for table in MaterialGoods MaterialGoodsConvertUnit Unit MaterialAlias; do
    create_topic "cdc.${source_id}.${database_name}.dbo.${table}" "$DEFAULT_PARTITIONS" delete "$RAW_RETENTION_MS"
  done
  create_topic "cdc.${source_id}.transaction" "$DEFAULT_PARTITIONS" delete "$RAW_RETENTION_MS"
  create_topic "__debezium-heartbeat.cdc.${source_id}" 1 delete "$RAW_RETENTION_MS"
done

create_topic "material-goods-dirty-v1" "$DEFAULT_PARTITIONS" compact -1
create_topic "material-alias-dirty-v1" "$DEFAULT_PARTITIONS" compact -1
create_topic "material-change-normalizer-retry-1m-v1" "$DEFAULT_PARTITIONS" delete "$NORMALIZER_RETRY_RETENTION_MS"
create_topic "material-change-normalizer-retry-10m-v1" "$DEFAULT_PARTITIONS" delete "$NORMALIZER_RETRY_RETENTION_MS"
create_topic "material-change-normalizer-retry-1h-v1" "$DEFAULT_PARTITIONS" delete "$NORMALIZER_RETRY_RETENTION_MS"
create_topic "material-change-normalizer-dlq-v1" "$DEFAULT_PARTITIONS" delete -1
create_topic "material-goods-index-retry-1m-v1" "$DEFAULT_PARTITIONS" delete "$RAW_RETENTION_MS"
create_topic "material-goods-index-retry-10m-v1" "$DEFAULT_PARTITIONS" delete "$RAW_RETENTION_MS"
create_topic "material-goods-index-retry-1h-v1" "$DEFAULT_PARTITIONS" delete "$NORMALIZER_RETRY_RETENTION_MS"
create_topic "material-goods-index-dlq-v1" "$DEFAULT_PARTITIONS" delete -1
create_topic "material-goods-infra-smoke-v1" 1 delete 3600000

echo "Kafka topics are ready on ${BOOTSTRAP_SERVERS}:"
"$KAFKA_TOPICS" --bootstrap-server "$BOOTSTRAP_SERVERS" --list
