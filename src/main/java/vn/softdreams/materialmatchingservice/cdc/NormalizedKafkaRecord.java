package vn.softdreams.materialmatchingservice.cdc;

public class NormalizedKafkaRecord {
    private final String topic;
    private final String key;
    private final DirtyEventV1 event;

    public NormalizedKafkaRecord(String topic, String key, DirtyEventV1 event) {
        this.topic = topic;
        this.key = key;
        this.event = event;
    }

    public String getTopic() { return topic; }
    public String getKey() { return key; }
    public DirtyEventV1 getEvent() { return event; }
}
