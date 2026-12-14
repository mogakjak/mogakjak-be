package com.mogakjak.mogakjak.domain.chat.service;

import com.mogakjak.mogakjak.domain.chat.entity.GroupChatMessage;
import com.mogakjak.mogakjak.domain.chat.repository.*;
import com.mogakjak.mogakjak.domain.group.entity.Group;
import com.mogakjak.mogakjak.domain.group.repository.GroupRepository;
import com.mogakjak.mogakjak.domain.user.entity.*;
import com.mogakjak.mogakjak.domain.user.repository.*;
import com.mogakjak.mogakjak.global.config.TimeConfig;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.LongStream;
import static org.junit.jupiter.api.Assertions.*;
import static com.mogakjak.mogakjak.domain.chat.service.GroupChatStorageException.Reason.*;

@DataJpaTest(showSql = false)
@Import({GroupChatStorageService.class, TimeConfig.class})
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=${ISSUE113_MYSQL_URL}", "spring.datasource.username=root", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.datasource.hikari.maximum-pool-size=12"
})
@EnabledIfEnvironmentVariable(named = "ISSUE113_MYSQL_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/issue113_verify\\?.+")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GroupChatStorageMysqlTest {
    @Autowired GroupChatStorageService storage;
    @Autowired GroupRepository groups;
    @Autowired UserRepository users;
    @Autowired UserGroupRepository memberships;
    @Autowired GroupChatMessageRepository messages;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;
    UUID group;
    UUID me;
    UUID other;

    @BeforeEach
    void setup() {
        group = groups.saveAndFlush(Group.builder().name("chat-test").build()).getId();
        me = users.saveAndFlush(User.create(UUID.randomUUID() + "@example.com", "me")).getId();
        other = users.saveAndFlush(User.create(UUID.randomUUID() + "@example.com", "other")).getId();
    }

    @Test
    void concurrentDuplicateRequestStoresOnceAndScopesKeysByGroupAndSender() throws Exception {
        UUID request = UUID.randomUUID();
        var results = parallel(8, () -> storage.append(group, me, request, "동시 전송 😀"));
        assertEquals(1, results.stream().filter(GroupChatStorageService.StoredMessage::created).count());
        assertEquals(1, results.stream().map(r -> r.message().getId()).distinct().count());
        assertEquals(1, storage.snapshotSequence(group));
        assertEquals(IDEMPOTENCY_CONFLICT, assertThrows(GroupChatStorageException.class,
                () -> storage.append(group, me, request, "다른 내용")).getReason());
        assertEquals(2, storage.append(group, other, request, "다른 발신자").message().getSequenceNumber());
        UUID second = groups.saveAndFlush(Group.builder().name("second").build()).getId();
        assertEquals(1, storage.append(second, me, request, "다른 그룹").message().getSequenceNumber());
    }

    @Test
    void secondWriterWaitsForFirstCommitAndUncommittedHeadIsInvisible() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var firstSaved = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        try {
            var first = pool.submit(() -> new TransactionTemplate(transactionManager).execute(status -> {
                var value = append(me, "first");
                firstSaved.countDown();
                await(release);
                return value;
            }));
            assertTrue(firstSaved.await(10, TimeUnit.SECONDS));
            var second = pool.submit(() -> { secondStarted.countDown(); return append(other, "second"); });
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> second.get(200, TimeUnit.MILLISECONDS));
            assertEquals(0, storage.snapshotSequence(group));
            release.countDown();
            assertEquals(1, first.get(10, TimeUnit.SECONDS).message().getSequenceNumber());
            assertEquals(2, second.get(10, TimeUnit.SECONDS).message().getSequenceNumber());
            assertEquals(List.of(1L, 2L), numbers(storage.page(group, null, 0L, null, 50)));
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test
    void writerRefreshesPreviouslyReadCounterAndReadStateInSameTransaction() {
        append(other, "first");
        storage.advanceReadPosition(group, me, 1);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertEquals(1, storage.readSnapshot(group, me).lastReadSequence());
            var pool = Executors.newSingleThreadExecutor();
            try {
                pool.submit(() -> {
                    append(other, "second");
                    storage.advanceReadPosition(group, me, 2);
                }).get(10, TimeUnit.SECONDS);
            } catch (Exception e) { throw new AssertionError(e); }
            finally { pool.shutdownNow(); }
            assertEquals(3, append(me, "third").message().getSequenceNumber());
            assertEquals(2, storage.advanceReadPosition(group, me, 0).lastReadSequence());
        });
        assertEquals(3, storage.snapshotSequence(group));
    }

    @Test
    void rollbackAlsoRollsBackSequenceAndIdempotencyRecord() {
        UUID request = UUID.randomUUID();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            storage.append(group, me, request, "rollback");
            status.setRollbackOnly();
        });
        assertEquals(0, storage.snapshotSequence(group));
        assertTrue(storage.page(group, null, null, null, 10).items().isEmpty());
        var retry = storage.append(group, me, request, "rollback");
        assertTrue(retry.created());
        assertEquals(1, retry.message().getSequenceNumber());
    }

    @Test
    void paginationKeepsAscendingOrderAndFixedRecoveryUpperBound() {
        for (int i = 1; i <= 105; i++) append(other, "m" + i);
        var latest = storage.page(group, null, null, null, 5);
        assertEquals(List.of(101L, 102L, 103L, 104L, 105L), numbers(latest));
        assertTrue(latest.hasMore());
        assertEquals(101L, latest.nextBeforeSequence());
        var previous = storage.page(group, latest.nextBeforeSequence(), null, null, 5);
        assertEquals(List.of(96L, 97L, 98L, 99L, 100L), numbers(previous));
        var first = storage.page(group, null, 0L, null, 50);
        assertEquals(105, first.snapshotSequence());
        append(other, "after snapshot");
        var received = new ArrayList<>(numbers(first));
        Long cursor = first.nextAfterSequence();
        do {
            var page = storage.page(group, null, cursor, first.snapshotSequence(), 50);
            received.addAll(numbers(page));
            cursor = page.nextAfterSequence();
        } while (cursor != null);
        assertEquals(LongStream.rangeClosed(1, 105).boxed().toList(), received);
        assertEquals(List.of(106L), numbers(storage.page(group, null, 105L, null, 50)));
        assertEquals(INVALID_CURSOR, assertThrows(GroupChatStorageException.class,
                () -> storage.page(group, 1L, 0L, null, 50)).getReason());
        assertEquals(INVALID_CURSOR, assertThrows(GroupChatStorageException.class,
                () -> storage.page(group, null, 106L, 105L, 50)).getReason());
    }

    @Test
    void readPositionIsMonotonicAndRejoinDiffersFromLoungeReentry() throws Exception {
        append(other, "before join");
        assertEquals(1, storage.resetReadStateOnJoin(group, me));
        assertFalse(storage.readSnapshot(group, me).hasNew());
        append(me, "own message");
        assertFalse(storage.readSnapshot(group, me).hasNew());
        append(other, "new other message");
        assertTrue(storage.readSnapshot(group, me).hasNew());
        assertEquals(1, storage.initializeReadStateIfAbsent(group, me));
        parallel(6, new Callable<GroupChatStorageService.ReadSnapshot>() {
            private final java.util.concurrent.atomic.AtomicInteger index = new java.util.concurrent.atomic.AtomicInteger();
            public GroupChatStorageService.ReadSnapshot call() {
                return storage.advanceReadPosition(group, me, index.getAndIncrement() % 4);
            }
        });
        assertEquals(3, storage.readSnapshot(group, me).lastReadSequence());
        assertEquals(3, storage.advanceReadPosition(group, me, 0).lastReadSequence());
        assertEquals(INVALID_READ_POSITION, assertThrows(GroupChatStorageException.class,
                () -> storage.advanceReadPosition(group, me, 4)).getReason());
        append(other, "before rejoin");
        assertEquals(4, storage.resetReadStateOnJoin(group, me));
        assertFalse(storage.readSnapshot(group, me).hasNew());
        assertEquals(4, storage.page(group, null, null, null, 50).items().size());
    }

    @Test
    void storesTwoThousandEmojiAndOriginalTextAndReadsCurrentDepartedSender() {
        String original = " \r\n**가** e\u0301 😀\t ";
        append(me, "😀".repeat(2000));
        var stored = append(other, original).message();
        assertEquals(original, messages.findById(stored.getId()).orElseThrow().getContent());
        var membership = memberships.saveAndFlush(UserGroup.create(users.findById(other).orElseThrow(),
                groups.findById(group).orElseThrow(), GroupRole.HOST));
        assertEquals(GroupRole.HOST, storage.senders(group, List.of(other)).getFirst().groupRole());
        memberships.deleteById(membership.getId());
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var sender = users.findById(other).orElseThrow();
            sender.updateInfo("새 닉네임", sender.getEmail(), "https://example.com/new.png");
        });
        var departed = storage.senders(group, List.of(other)).getFirst();
        assertEquals("새 닉네임", departed.nickname());
        assertEquals("https://example.com/new.png", departed.profileUrl());
        assertNull(departed.groupRole());
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> users.findById(other).orElseThrow().softDelete());
        var withdrawn = storage.senders(group, List.of(other)).getFirst();
        assertTrue(withdrawn.isDeleted());
        assertEquals("탈퇴한 사용자", withdrawn.nickname());
        assertNull(withdrawn.profileUrl());
        assertEquals(2, storage.page(group, null, null, null, 50).items().size());
        groups.deleteById(group);
        assertTrue(messages.findById(stored.getId()).isPresent());
        assertEquals(GROUP_NOT_FOUND, assertThrows(GroupChatStorageException.class,
                () -> append(me, "removed group")).getReason());
    }

    @Test
    void databaseHasBothUniquenessConstraintsAndNoMembershipCascade() {
        append(me, "constraints");
        assertEquals(2, jdbc.queryForObject("""
                select count(distinct constraint_name) from information_schema.table_constraints
                where table_schema=database() and table_name='group_chat_message'
                  and constraint_type='UNIQUE' and constraint_name in ('uk_group_chat_sequence','uk_group_chat_request')
                """, Integer.class));
        assertEquals(0, jdbc.queryForObject("""
                select count(*) from information_schema.referential_constraints
                where constraint_schema=database() and table_name like 'group_chat_%'
                """, Integer.class));
        assertEquals("utf8mb4", jdbc.queryForObject("""
                select character_set_name from information_schema.columns
                where table_schema=database() and table_name='group_chat_message' and column_name='content'
                """, String.class));
    }

    private GroupChatStorageService.StoredMessage append(UUID sender, String text) {
        return storage.append(group, sender, UUID.randomUUID(), text);
    }
    private List<Long> numbers(GroupChatStorageService.MessagePage page) {
        return page.items().stream().map(GroupChatMessage::getSequenceNumber).toList();
    }
    private static void await(CountDownLatch latch) {
        try { if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("latch timed out"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }
    private <T> List<T> parallel(int count, Callable<T> task) throws Exception {
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(count);
        try {
            var futures = new ArrayList<Future<T>>();
            for (int i = 0; i < count; i++) futures.add(pool.submit(() -> { await(start); return task.call(); }));
            start.countDown();
            var results = new ArrayList<T>();
            for (var future : futures) results.add(future.get(20, TimeUnit.SECONDS));
            return results;
        } finally { start.countDown(); pool.shutdownNow(); }
    }
}
