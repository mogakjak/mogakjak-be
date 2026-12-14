package com.mogakjak.mogakjak.domain.chat.realtime;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import static org.junit.jupiter.api.Assertions.*;

class ChatSchedulerIsolationTest {
    @Test void legacyDefaultAndChatUseDifferentSchedulersAndPreserveBootSettings() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
                .withUserConfiguration(ChatOutboxScheduler.SchedulerConfig.class)
                .withPropertyValues("spring.task.scheduling.pool.size=3", "spring.task.scheduling.thread-name-prefix=legacy-")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    var legacy = context.getBean("taskScheduler", ThreadPoolTaskScheduler.class);
                    var chat = context.getBean("chatOutboxTaskScheduler", ThreadPoolTaskScheduler.class);
                    assertNotSame(legacy, chat); assertEquals(3, legacy.getScheduledThreadPoolExecutor().getCorePoolSize()); assertEquals("legacy-", legacy.getThreadNamePrefix());
                    assertEquals(1, chat.getScheduledThreadPoolExecutor().getCorePoolSize()); assertEquals("chat-outbox-", chat.getThreadNamePrefix());
                });
    }
}
