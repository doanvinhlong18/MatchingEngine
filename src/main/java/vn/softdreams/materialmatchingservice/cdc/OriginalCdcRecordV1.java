package vn.softdreams.materialmatchingservice.cdc;

import org.apache.kafka.clients.consumer.ConsumerRecord;

public class OriginalCdcRecordV1 {
    private String topic;
    private int partition;
    private long offset;
    private String key;
    private String value;

    public OriginalCdcRecordV1() {}

    public OriginalCdcRecordV1(String topic, int partition, long offset, String key, String value) {
        this.topic = topic;
        this.partition = partition;
        this.offset = offset;
        this.key = key;
        this.value = value;
    }

    public static OriginalCdcRecordV1 from(ConsumerRecord<String, String> record) {
        return new OriginalCdcRecordV1(record.topic(), record.partition(), record.offset(), record.key(), record.value());
    }

    public ConsumerRecord<String, String> toConsumerRecord() {
        return new ConsumerRecord<>(topic, partition, offset, key, value);
    }

    public String getTopic() { return topic; }
    public void setTopic(String topic) { this.topic = topic; }
    public int getPartition() { return partition; }
    public void setPartition(int partition) { this.partition = partition; }
    public long getOffset() { return offset; }
    public void setOffset(long offset) { this.offset = offset; }
    public String getKey() { return key; }
    public void setKey(String key) { this.key = key; }
    public String getValue() { return value; }
    public void setValue(String value) { this.value = value; }
}
