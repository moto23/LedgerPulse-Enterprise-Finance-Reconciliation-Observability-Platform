package com.portfolio.billingreconciliation.events;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="app.events.enabled", havingValue="true")
class CorrectionListener {
    private final InvestigationActivity activity;

    CorrectionListener(InvestigationActivity activity) { this.activity = activity; }

    @KafkaListener(topics="${app.events.topic:ledgerpulse.corrections.v1}", groupId="${app.events.group:investigation-activity-v1}")
    void receive(ConsumerRecord<String,String> record) {
        activity.consume(record.key(), record.value());
    }

    @Bean
    DefaultErrorHandler correctionErrors(JdbcTemplate db, EventMetrics metrics) {
        var handler = new DefaultErrorHandler((record, failure) -> {
            // Independent autocommit. A failed quarantine write must propagate to the container.
            try {
                db.update("insert into public.correction_event_quarantine(topic,partition_id,record_offset) values(?,?,?)",
                        record.topic(), record.partition(), record.offset());
                metrics.quarantined.increment();
            } catch (DuplicateKeyException alreadyRecorded) {
                // The process may have stopped between quarantine commit and offset commit.
            }
        }, new FixedBackOff(500, 2));
        handler.addNotRetryableExceptions(InvestigationActivity.InvalidEvent.class);
        return handler;
    }
}
