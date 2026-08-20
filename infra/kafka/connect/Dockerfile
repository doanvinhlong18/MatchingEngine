ARG KAFKA_VERSION=4.0.2

FROM alpine:3.21 AS plugin-download
ARG DEBEZIUM_CONNECTOR_VERSION=3.2.6.Final
ARG DEBEZIUM_CONNECTOR_SHA512=ec025a6b0e69b097ca5b7896af9a0dc3025713f3f82eb931410158747dd83e95912ea46f0bb032b9623b921497122f04db67d47f539b020732455185c9463bc3
RUN wget -q -O /tmp/debezium-sqlserver-plugin.tar.gz \
      "https://repo.maven.apache.org/maven2/io/debezium/debezium-connector-sqlserver/${DEBEZIUM_CONNECTOR_VERSION}/debezium-connector-sqlserver-${DEBEZIUM_CONNECTOR_VERSION}-plugin.tar.gz" \
    && echo "${DEBEZIUM_CONNECTOR_SHA512}  /tmp/debezium-sqlserver-plugin.tar.gz" | sha512sum -c - \
    && mkdir -p /plugin \
    && tar -xzf /tmp/debezium-sqlserver-plugin.tar.gz -C /plugin --strip-components=1

FROM apache/kafka:${KAFKA_VERSION}
USER root
COPY --from=plugin-download /plugin /opt/kafka/plugins/debezium-sqlserver
COPY connect-distributed.properties /opt/kafka/config/material-goods-connect-distributed.properties
RUN chown -R appuser:appuser /opt/kafka/plugins/debezium-sqlserver /opt/kafka/config/material-goods-connect-distributed.properties
USER appuser
ENTRYPOINT ["/opt/kafka/bin/connect-distributed.sh"]
CMD ["/opt/kafka/config/material-goods-connect-distributed.properties"]

