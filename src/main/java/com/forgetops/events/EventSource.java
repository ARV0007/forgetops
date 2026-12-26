package com.forgetops.events;

/** Day 17: a company system that announces its copies through Kafka. */
public interface EventSource {

    /** Send everything that is still waiting to be sent, now. Throws if Kafka can't be reached. */
    void flush();

    /** Announcements written down but not sent yet. */
    long pending();
}
