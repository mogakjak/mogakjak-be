package com.mogakjak.mogakjak.domain.chat.realtime;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ChatOutboxScheduler {
    private final ChatOutboxDelivery delivery;
    @Scheduled(scheduler = "chatOutboxTaskScheduler", fixedDelayString = "${chat.outbox.poll-delay-ms:250}")
    public void dispatch() {
        try { delivery.deliverPending(20); }
        catch (RuntimeException e) { log.warn("Chat outbox dispatch unavailable: {}", e.getClass().getSimpleName()); }
    }

    @Configuration(proxyBeanMethods = false)
    static class SchedulerConfig {
        // Providing a TaskScheduler disables Boot's default scheduler. Restore its named
        // default for existing unqualified @Scheduled jobs, using Boot's configured builder.
        @Bean("taskScheduler")
        @ConditionalOnMissingBean(name = "taskScheduler")
        ThreadPoolTaskScheduler defaultScheduler(ThreadPoolTaskSchedulerBuilder builder) { return builder.build(); }

        @Bean("chatOutboxTaskScheduler")
        ThreadPoolTaskScheduler scheduler() {
            var scheduler = new ThreadPoolTaskScheduler(); scheduler.setPoolSize(1);
            scheduler.setThreadNamePrefix("chat-outbox-"); scheduler.setAwaitTerminationSeconds(5); return scheduler;
        }
    }
}
