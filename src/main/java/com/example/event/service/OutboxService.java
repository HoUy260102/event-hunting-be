package com.example.event.service;

public interface OutboxService {
    void publish(String aggregateType, String aggregateId, String eventType, String destination, Object payload);
}
