package com.mogakjak.mogakjak.domain.chat.realtime;

import com.mogakjak.mogakjak.domain.chat.security.*;
import com.mogakjak.mogakjak.domain.chat.service.*;
import com.mogakjak.mogakjak.domain.group.entity.Group;
import com.mogakjak.mogakjak.domain.group.repository.GroupRepository;
import com.mogakjak.mogakjak.domain.lounge.service.OfficialLoungePresenceService;
import com.mogakjak.mogakjak.domain.user.entity.*;
import com.mogakjak.mogakjak.domain.user.repository.*;
import com.mogakjak.mogakjak.global.auth.security.CustomUserDetails;
import com.mogakjak.mogakjak.global.config.TimeConfig;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.security.Principal;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest(showSql = false)
@Import({GroupChatMessageService.class, AuthorizedGroupChatService.class, GroupChatStorageService.class,
        GroupChatAccessPolicy.class, TimeConfig.class, ChatOutboxWriter.class, ChatOutboxDelivery.class, GroupChatChanges.class})
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.datasource.url=${ISSUE116_MYSQL_URL}", "spring.datasource.username=root",
        "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop", "spring.datasource.hikari.maximum-pool-size=16"})
@EnabledIfEnvironmentVariable(named = "ISSUE116_MYSQL_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/issue116_verify\\?.+")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ChatOutboxMysqlTest {
    @Autowired GroupChatMessageService service;
    @Autowired GroupRepository groups;
    @Autowired UserRepository users;
    @Autowired UserGroupRepository memberships;
    @Autowired ChatOutboxRepository outbox;
    @Autowired ChatOutboxDelivery delivery;
    @Autowired ApplicationEventPublisher events;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate jdbc;
    @MockBean(name = "chatPubSub") StringRedisTemplate redis;
    @MockBean OfficialLoungePresenceService presence;
    private User me;
    private Group group;
    private Principal actor;
    private TransactionTemplate tx;

    @BeforeEach void setup() {
        outbox.deleteAllInBatch(); reset(redis); tx = new TransactionTemplate(manager);
        me = User.create(UUID.randomUUID() + "@example.com", "original"); me.agreeTerms(); me.agreePrivacy(); users.saveAndFlush(me);
        group = groups.saveAndFlush(Group.builder().name("realtime").build());
        memberships.saveAndFlush(UserGroup.create(me, group, GroupRole.HOST));
        var details = CustomUserDetails.of(me); actor = new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities());
    }
    @Test void committedMessagePublishesSameStableDtoAndRetryDoesNotQueueAgain() {
        UUID request = UUID.randomUUID();
        var first = service.send(actor, group.getId(), request, " \n😀 **raw** ");
        assertFalse(service.send(actor, group.getId(), request, " \n😀 **raw** ").created());
        assertEquals(1, outbox.count());
        var queued = outbox.findAll().getFirst();
        assertFalse(queued.getPayload().contains("raw")); assertFalse(queued.getPayload().contains("original"));
        assertEquals(first.message().id(), ChatEventJson.decode(queued.getPayload(), ChatEvents.MessageReference.class).messageId());
        assertEquals(1, delivery.deliverPending(20)); assertEquals(0, outbox.count());
        var payload = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(eq("group-chat-message"), payload.capture());
        var event = ChatEventJson.decode(payload.getValue(), ChatEvents.MessageCreated.class);
        assertEquals(first.message(), event.message()); assertEquals("CHAT_MESSAGE_CREATED", event.type());
    }
    @Test void uncommittedAndRolledBackMessagesAreNeverPublished() throws Exception {
        var pool = Executors.newSingleThreadExecutor();
        try {
            tx.executeWithoutResult(status -> {
                service.send(actor, group.getId(), UUID.randomUUID(), "rollback body");
                try { assertEquals(0, pool.submit(() -> delivery.deliverPending(20)).get(5, TimeUnit.SECONDS)); }
                catch (Exception e) { throw new AssertionError(e); }
                status.setRollbackOnly();
            });
            assertEquals(0, outbox.count()); assertEquals(0, delivery.deliverPending(20)); verifyNoInteractions(redis);
            assertTrue(service.history(actor, group.getId(), null, null, null, 50).items().isEmpty());
        } finally { pool.shutdownNow(); }
    }
    @Test void redisFailureKeepsCommittedMessageAndRetriesWithoutLeakingContent() {
        var result = service.send(actor, group.getId(), UUID.randomUUID(), "sensitive message");
        when(redis.convertAndSend(anyString(), any())).thenThrow(new IllegalStateException("sensitive connection data"));
        assertEquals(0, delivery.deliverPending(20));
        var row = outbox.findAll().getFirst(); assertEquals(1, row.getAttempts()); assertEquals("IllegalStateException", row.getLastErrorType());
        assertEquals(0, delivery.deliverPending(20)); verify(redis, times(1)).convertAndSend(anyString(), any());
        assertEquals(result.message(), service.history(actor, group.getId(), null, null, null, 50).items().getFirst());
        reset(redis); jdbc.update("update group_chat_outbox set next_attempt_at='2000-01-01'");
        assertEquals(1, delivery.deliverPending(20)); assertEquals(0, outbox.count());
    }
    @Test void delayedMessageUsesCurrentWithdrawnSenderAndProfileInvalidationRollsBack() {
        service.send(actor, group.getId(), UUID.randomUUID(), "preserved");
        tx.executeWithoutResult(status -> {
            users.findById(me.getId()).orElseThrow().updateInfo("changed", me.getEmail(), "https://example.com/new.png");
            events.publishEvent(new ChatLifecycleEvents.ProfileChanged(me.getId())); status.setRollbackOnly();
        });
        assertEquals(1, outbox.count());
        tx.executeWithoutResult(status -> {
            users.findById(me.getId()).orElseThrow().softDelete();
            events.publishEvent(new ChatLifecycleEvents.AccountDeleted(me.getId()));
        });
        assertEquals(3, outbox.count()); assertEquals(3, delivery.deliverPending(20));
        var payloads = ArgumentCaptor.forClass(String.class);
        verify(redis, times(3)).convertAndSend(anyString(), payloads.capture());
        var message = payloads.getAllValues().stream().filter(s -> s.contains("CHAT_MESSAGE_CREATED")).findFirst().orElseThrow();
        var sender = ChatEventJson.decode(message, ChatEvents.MessageCreated.class).message().sender();
        assertEquals("탈퇴한 사용자", sender.nickname()); assertNull(sender.profileUrl()); assertNull(sender.groupRole()); assertTrue(sender.isDeleted());
        assertTrue(payloads.getAllValues().stream().anyMatch(s -> s.contains("CHAT_SENDERS_INVALIDATED")));
        assertTrue(payloads.getAllValues().stream().anyMatch(s -> s.contains("ACCOUNT_DELETED")));
    }
    @Test void membershipHostTransferInvalidatesBothRolesAndQueuesDirectedRevocation() {
        tx.executeWithoutResult(status -> events.publishEvent(new ChatLifecycleEvents.MembershipEnded(group.getId(), me.getId(), List.of(me.getId(), UUID.randomUUID()))));
        assertEquals(2, delivery.deliverPending(20));
        verify(redis).convertAndSend(eq("group-chat-sender-invalidated"), argThat(p -> ChatEventJson.decode((String)p, ChatEvents.SendersInvalidated.class).userIds().size() == 2));
        verify(redis).convertAndSend(eq("group-chat-access-revoked"), argThat(p -> {
            var event = ChatEventJson.decode((String)p, ChatEvents.DirectedRevocation.class);
            return event.userId().equals(me.getId()) && event.event().reason() == ChatEvents.Reason.MEMBERSHIP_ENDED;
        }));
    }
    @Test void concurrentWorkersSkipAlreadyClaimedRowsInsteadOfPublishingTwice() throws Exception {
        service.send(actor, group.getId(), UUID.randomUUID(), "concurrent dispatch");
        var publishing = new CountDownLatch(1); var release = new CountDownLatch(1);
        when(redis.convertAndSend(anyString(), any())).thenAnswer(invocation -> { publishing.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS)); return 1L; });
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> delivery.deliverPending(20)); assertTrue(publishing.await(5, TimeUnit.SECONDS));
            assertEquals(0, pool.submit(() -> delivery.deliverPending(20)).get(3, TimeUnit.SECONDS));
            release.countDown(); assertEquals(1, first.get(5, TimeUnit.SECONDS));
            assertEquals(0, outbox.count()); verify(redis, times(1)).convertAndSend(anyString(), any());
        } finally { release.countDown(); pool.shutdownNow(); }
    }
}
