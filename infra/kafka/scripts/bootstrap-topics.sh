#!/usr/bin/env bash
set -euo pipefail

BOOTSTRAP_SERVERS="${KAFKA_BOOTSTRAP_SERVERS:-kafka:29092}"
DEFAULT_PARTITIONS="${KAFKA_DEFAULT_PARTITIONS:-6}"
RAW_RETENTION_MS="${KAFKA_RAW_RETENTION_MS:-604800000}"
DLQ_RETENTION_MS="${KAFKA_DLQ_RETENTION_MS:-2592000000}"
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
create_topic "schemahistory.material-goods-local" 1 compact -1

create_topic "cdc.local.dbo.MaterialGoods" "$DEFAULT_PARTITIONS" delete "$RAW_RETENTION_MS"
create_topic "cdc.local.dbo.MaterialGoodsConvertUnit" "$DEFAULT_PARTITIONS" delete "$RAW_RETENTION_MS"
create_topic "cdc.local.dbo.Unit" "$DEFAULT_PARTITIONS" delete "$RAW_RETENTION_MS"

create_topic "material-goods-dirty-v1" "$DEFAULT_PARTITIONS" compact -1
create_topic "material-goods-index-retry-1m-v1" "$DEFAULT_PARTITIONS" delete "$RAW_RETENTION_MS"
create_topic "material-goods-index-retry-10m-v1" "$DEFAULT_PARTITIONS" delete "$RAW_RETENTION_MS"
create_topic "material-goods-index-dlq-v1" "$DEFAULT_PARTITIONS" delete "$DLQ_RETENTION_MS"
create_topic "material-goods-infra-smoke-v1" 1 delete 3600000

echo "Kafka topics are ready on ${BOOTSTRAP_SERVERS}:"
"$KAFKA_TOPICS" --bootstrap-server "$BOOTSTRAP_SERVERS" --list

