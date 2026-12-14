package com.mogakjak.mogakjak.domain.chat.security;

import com.mogakjak.mogakjak.domain.chat.service.GroupChatStorageService;
import com.mogakjak.mogakjak.domain.group.entity.Group;
import com.mogakjak.mogakjak.domain.group.repository.GroupRepository;
import com.mogakjak.mogakjak.domain.lounge.service.OfficialLoungePresenceService;
import com.mogakjak.mogakjak.domain.user.entity.*;
import com.mogakjak.mogakjak.domain.user.repository.*;
import com.mogakjak.mogakjak.global.auth.security.CustomUserDetails;
import com.mogakjak.mogakjak.global.config.TimeConfig;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.RedisConnectionFailureException;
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
@Import({GroupChatAccessPolicy.class, AuthorizedGroupChatService.class, GroupChatStorageService.class, TimeConfig.class})
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.datasource.url=${ISSUE114_MYSQL_URL}", "spring.datasource.username=root",
        "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop", "spring.datasource.hikari.maximum-pool-size=12"})
@EnabledIfEnvironmentVariable(named = "ISSUE114_MYSQL_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/issue114_verify\\?.+")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GroupChatAccessMysqlTest {
    @Autowired GroupChatAccessPolicy access;
    @Autowired AuthorizedGroupChatService facade;
    @Autowired GroupChatStorageService storage;
    @Autowired GroupRepository groups;
    @Autowired UserRepository users;
    @Autowired UserGroupRepository memberships;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate jdbc;
    @MockBean OfficialLoungePresenceService presence;
    Group group;
    User me;
    Principal actor;

    @BeforeEach void setup() {
        group = groups.saveAndFlush(Group.builder().name("access-test").build());
        me = User.create(UUID.randomUUID() + "@example.com", "member"); me.agreeTerms(); me.agreePrivacy();
        me = users.saveAndFlush(me);
        var details = CustomUserDetails.of(me);
        actor = new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities());
    }
    @Test void nonmemberCannotReadSendOrConfirmAndSenderComesOnlyFromAuthentication() {
        assertEquals(403, assertThrows(ChatAccessException.class, () -> facade.append(actor, group.getId(), UUID.randomUUID(), "forbidden")).getStatus().value());
        assertThrows(ChatAccessException.class, () -> facade.page(actor, group.getId(), null, null, null, 50));
        assertThrows(ChatAccessException.class, () -> facade.state(actor, group.getId()));
        assertThrows(ChatAccessException.class, () -> facade.advance(actor, group.getId(), 0));
        memberships.saveAndFlush(UserGroup.create(me, group, GroupRole.MEMBER));
        var message = facade.append(actor, group.getId(), UUID.randomUUID(), "authenticated").message();
        assertEquals(me.getId(), message.getSenderId());
        assertThrows(ChatAccessException.class, () -> facade.append(() -> me.getId().toString(), group.getId(), UUID.randomUUID(), "forged principal"));
    }
    @Test void currentMembershipAccountAndGroupDeletionImmediatelyRevokeCachedActor() {
        var membership = memberships.saveAndFlush(UserGroup.create(me, group, GroupRole.MEMBER));
        assertDoesNotThrow(() -> access.requireAccess(me.getId(), group.getId()));
        memberships.deleteById(membership.getId());
        assertEquals(403, assertThrows(ChatAccessException.class, () -> facade.state(actor, group.getId())).getStatus().value());
        memberships.saveAndFlush(UserGroup.create(me, group, GroupRole.MEMBER));
        new TransactionTemplate(manager).executeWithoutResult(status -> users.findById(me.getId()).orElseThrow().softDelete());
        assertEquals(401, assertThrows(ChatAccessException.class, () -> facade.state(actor, group.getId())).getStatus().value());
        groups.deleteById(group.getId());
        assertEquals(404, assertThrows(ChatAccessException.class, () -> access.requireLockedAccess(me.getId(), group.getId())).getStatus().value());
    }
    @Test void officialLoungeUsesPresenceAndFailsClosedWhenRedisFails() {
        var lounge = Group.builder().name("lounge").build(); lounge.markAsOfficialLounge(10); lounge = groups.saveAndFlush(lounge);
        UUID id = lounge.getId();
        memberships.saveAndFlush(UserGroup.create(me, lounge, GroupRole.MEMBER));
        assertEquals(403, assertThrows(ChatAccessException.class, () -> access.requireAccess(me.getId(), id)).getStatus().value());
        when(presence.contains(me.getId())).thenReturn(true);
        assertDoesNotThrow(() -> facade.append(actor, id, UUID.randomUUID(), "entered"));
        when(presence.contains(me.getId())).thenReturn(false);
        assertEquals(403, assertThrows(ChatAccessException.class, () -> facade.state(actor, id)).getStatus().value());
        when(presence.contains(me.getId())).thenThrow(new RedisConnectionFailureException("unavailable"));
        assertEquals(503, assertThrows(ChatAccessException.class, () -> facade.state(actor, id)).getStatus().value());
    }
    @Test void freshPermissionReadSeesRevocationInsideOlderRepeatableReadCaller() {
        var membership = memberships.saveAndFlush(UserGroup.create(me, group, GroupRole.MEMBER));
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            assertEquals(1, jdbc.queryForObject("select count(*) from user_group where group_id=?", Integer.class, ChatIdentity.bytes(group.getId())));
            var pool = Executors.newSingleThreadExecutor();
            try { pool.submit(() -> memberships.deleteById(membership.getId())).get(10, TimeUnit.SECONDS); }
            catch (Exception e) { throw new AssertionError(e); }
            finally { pool.shutdownNow(); }
            assertEquals(1, jdbc.queryForObject("select count(*) from user_group where group_id=?", Integer.class, ChatIdentity.bytes(group.getId())));
            assertEquals(403, assertThrows(ChatAccessException.class, () -> access.requireAccess(me.getId(), group.getId())).getStatus().value());
        });
    }
    @Test void membershipRemovalWaitsForAuthorizedStorageTransaction() throws Exception {
        var membership = memberships.saveAndFlush(UserGroup.create(me, group, GroupRole.MEMBER));
        var stored = new CountDownLatch(1); var release = new CountDownLatch(1); var removing = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var send = pool.submit(() -> new TransactionTemplate(manager).execute(status -> {
                facade.append(actor, group.getId(), UUID.randomUUID(), "before revoke"); stored.countDown();
                try { if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("timeout"); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return true;
            }));
            assertTrue(stored.await(10, TimeUnit.SECONDS));
            var remove = pool.submit(() -> { removing.countDown(); new TransactionTemplate(manager).executeWithoutResult(status -> {
                groups.findByIdForUpdate(group.getId()).orElseThrow(); memberships.deleteById(membership.getId());
            }); });
            assertTrue(removing.await(5, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> remove.get(150, TimeUnit.MILLISECONDS));
            release.countDown(); send.get(10, TimeUnit.SECONDS); remove.get(10, TimeUnit.SECONDS);
            assertThrows(ChatAccessException.class, () -> facade.append(actor, group.getId(), UUID.randomUUID(), "after revoke"));
            assertEquals(1, storage.page(group.getId(), null, null, null, 50).items().size());
        } finally { release.countDown(); pool.shutdownNow(); }
    }
}
