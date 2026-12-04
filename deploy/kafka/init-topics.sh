#!/bin/bash
set -euo pipefail

: "${KAFKA_BOOTSTRAP_SERVERS:?set KAFKA_BOOTSTRAP_SERVERS}"
: "${KAFKA_TOPIC_RETENTION_MS:?set KAFKA_TOPIC_RETENTION_MS}"

for topic in otlp-traces otlp-traces.dlq; do
    /opt/kafka/bin/kafka-topics.sh \
        --bootstrap-server "$KAFKA_BOOTSTRAP_SERVERS" \
        --create --if-not-exists --topic "$topic" \
        --partitions 3 --replication-factor 1 \
        --config "retention.ms=$KAFKA_TOPIC_RETENTION_MS"
    /opt/kafka/bin/kafka-configs.sh \
        --bootstrap-server "$KAFKA_BOOTSTRAP_SERVERS" \
        --alter --entity-type topics --entity-name "$topic" \
        --add-config "retention.ms=$KAFKA_TOPIC_RETENTION_MS"
    /opt/kafka/bin/kafka-topics.sh \
        --bootstrap-server "$KAFKA_BOOTSTRAP_SERVERS" \
        --describe --topic "$topic"
done
