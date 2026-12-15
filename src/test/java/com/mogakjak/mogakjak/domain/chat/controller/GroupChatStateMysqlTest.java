package com.mogakjak.mogakjak.domain.chat.controller;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mogakjak.mogakjak.domain.chat.security.*;
import com.mogakjak.mogakjak.domain.chat.service.*;
import com.mogakjak.mogakjak.domain.group.entity.Group;
import com.mogakjak.mogakjak.domain.group.repository.GroupRepository;
import com.mogakjak.mogakjak.domain.lounge.service.OfficialLoungePresenceService;
import com.mogakjak.mogakjak.domain.user.entity.*;
import com.mogakjak.mogakjak.domain.user.repository.*;
import com.mogakjak.mogakjak.global.config.*;
import com.mogakjak.mogakjak.global.exception.GlobalExceptionHandler;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servletapi.SecurityContextHolderAwareRequestFilter;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@DataJpaTest(showSql = false)
@Import({GroupChatController.class, GroupChatStateController.class, GroupChatStateService.class, GroupChatMessageService.class, AuthorizedGroupChatService.class,
        GroupChatAccessPolicy.class, GroupChatStorageService.class, TimeConfig.class,
        com.mogakjak.mogakjak.domain.chat.realtime.ChatOutboxWriter.class, com.mogakjak.mogakjak.domain.chat.realtime.ChatOutboxDelivery.class})
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.datasource.url=${ISSUE118_MYSQL_URL}", "spring.datasource.username=root",
        "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop", "spring.datasource.hikari.maximum-pool-size=12"})
@EnabledIfEnvironmentVariable(named = "ISSUE118_MYSQL_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/issue118_verify\\?.+")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GroupChatStateMysqlTest {
    @Autowired GroupChatController controller;
    @Autowired GroupChatStateController stateController;
    @Autowired GroupChatStateService stateService;
    @Autowired com.mogakjak.mogakjak.domain.chat.realtime.ChatOutboxDelivery delivery;
    @MockBean(name = "chatPubSub") org.springframework.data.redis.core.StringRedisTemplate redis;
    @Autowired com.mogakjak.mogakjak.domain.chat.realtime.ChatOutboxRepository outbox;
    @Autowired GroupRepository groups;
    @Autowired UserRepository users;
    @Autowired UserGroupRepository memberships;
    @Autowired GroupChatStorageService storage;
    @Autowired GroupChatAccessPolicy access;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate jdbc;
    @MockBean OfficialLoungePresenceService presence;
    private final String key = "issue118-api-test-secret-at-least-32-bytes";
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).setSerializationInclusion(JsonInclude.Include.NON_NULL);
    private MockMvc mvc;
    private User me;
    private Group group;
    private String base;
    @BeforeEach void setup() throws Exception {
        outbox.deleteAllInBatch();
        me = user("me");
        group = groups.saveAndFlush(Group.builder().name("api").build());
        memberships.saveAndFlush(UserGroup.create(me, group, GroupRole.MEMBER));
        base = "/api/groups/" + group.getId() + "/chat";
        var config = new JwtConfig(); config.setSecretKey(key); config.setIssuer("issue118");
        var filter = new GroupChatHttpFilter(new ChatTokenAuthenticator(config, Clock.systemUTC()), access, users, mapper);
        var requestWrapper = new SecurityContextHolderAwareRequestFilter(); requestWrapper.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(controller, stateController)
                .setControllerAdvice(new GroupChatExceptionAdvice(), new GlobalExceptionHandler())
                .setMessageConverters(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(mapper))
                .addFilters(filter, requestWrapper).build();
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    private User user(String name) {
        var user = User.create(UUID.randomUUID() + "@example.com", name); user.agreeTerms(); user.agreePrivacy();
        return users.saveAndFlush(user);
    }
    private String token(User user) {
        return "Bearer " + Jwts.builder().issuer("issue118").claim("typ", "access").claim("userId", user.getId().toString())
                .expiration(Date.from(Instant.now().plusSeconds(600)))
                .signWith(Keys.hmacShaKeyFor(key.getBytes(StandardCharsets.UTF_8))).compact();
    }
    private MvcResult send(User user, UUID request, String text) throws Exception {
        return mvc.perform(post(base + "/messages").header("Authorization", token(user)).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("clientMessageId", request, "content", text)))).andReturn();
    }
    private JsonNode json(MvcResult result) throws Exception { return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)); }
    private MvcResult history(String query) throws Exception {
        return mvc.perform(get(base + "/messages" + query).header("Authorization", token(me))).andReturn();
    }

    private MvcResult state() throws Exception { return mvc.perform(get(base + "/state").header("Authorization", token(me))).andReturn(); }
    private MvcResult confirm(String position) throws Exception { return confirmBody(mapper.writeValueAsString(Map.of("lastReadSequence", position))); }
    private MvcResult confirmBody(String body) throws Exception {
        return mvc.perform(put(base + "/read-state").header("Authorization", token(me)).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }
    private User peer() { return user("peer"); }
    private long append(User author) { return storage.append(group.getId(), author.getId(), UUID.randomUUID(), "message").message().getSequenceNumber(); }
    private java.security.Principal actor() {
        var details = com.mogakjak.mogakjak.global.auth.security.CustomUserDetails.of(me);
        return new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(details, null, details.getAuthorities());
    }
    private List<com.mogakjak.mogakjak.domain.chat.realtime.ChatOutbox> readEvents() {
        return outbox.findAll().stream().filter(row -> row.getChannel() == com.mogakjak.mogakjak.domain.chat.realtime.ChatEvents.Channel.READ_STATE
                && row.getPayload().contains(group.getId().toString())).toList();
    }
    @Test void emptyOwnAndOtherMessagesComputeNewWithStringWatermarks() throws Exception {
        var empty = json(state()).path("data"); assertEquals("0", empty.path("lastReadSequence").textValue()); assertFalse(empty.path("hasNew").booleanValue());
        append(me); assertFalse(json(state()).path("data").path("hasNew").booleanValue());
        var other = peer(); append(other); assertTrue(json(state()).path("data").path("hasNew").booleanValue());
        assertTrue(json(confirm("1")).path("data").path("hasNew").booleanValue());
        var confirmed = json(confirm("2")).path("data"); assertEquals("2", confirmed.path("lastReadSequence").textValue()); assertFalse(confirmed.path("hasNew").booleanValue());
        append(other); assertTrue(json(state()).path("data").path("hasNew").booleanValue());
        assertEquals("2", json(confirm("1")).path("data").path("lastReadSequence").textValue());
    }
    @Test void noOpAndReverseRequestsDoNotGenerateExtraEventsAndRollbackIsAtomic() throws Exception {
        append(peer()); var principal = actor();
        new TransactionTemplate(manager).executeWithoutResult(status -> { stateService.confirm(principal, group.getId(), 1); status.setRollbackOnly(); });
        assertEquals(0, readEvents().size()); assertEquals("0", json(state()).path("data").path("lastReadSequence").textValue());
        assertEquals(200, confirm("1").getResponse().getStatus()); confirm("0"); confirm("1");
        assertEquals(1, readEvents().size());
        var directed = com.mogakjak.mogakjak.domain.chat.realtime.ChatEventJson.decode(readEvents().getFirst().getPayload(), com.mogakjak.mogakjak.domain.chat.realtime.ChatEvents.DirectedReadState.class);
        assertEquals(me.getId(), directed.userId()); assertEquals(group.getId(), directed.event().groupId()); assertEquals("1", directed.event().lastReadSequence());
    }
    @Test void strictInputAndExistingSameGroupPositionsOnly() throws Exception {
        assertEquals(200, confirm("0").getResponse().getStatus()); append(me);
        for (String position : List.of("-1", "01", "+1", "1.0", "", "2", "9223372036854775808")) assertEquals(400, confirm(position).getResponse().getStatus(), position);
        for (String body : List.of("{}", "{\"lastReadSequence\":null}", "{\"lastReadSequence\":1}", "{\"lastReadSequence\":\"1\",\"userId\":\""+UUID.randomUUID()+"\"}")) assertEquals(400, confirmBody(body).getResponse().getStatus(), body);
        jdbc.update("update group_chat_sequence set last_sequence=2 where group_id=?", binary(group.getId())); append(me);
        assertEquals(400, confirm("2").getResponse().getStatus()); assertEquals("CHAT_INVALID_READ_POSITION", json(confirm("2")).path("code").textValue());
        assertEquals(200, confirm("3").getResponse().getStatus());
    }
    @Test void concurrentReverseRequestsNeverRegressAndNewMessageAfterConfirmationSurvives() throws Exception {
        var other = peer(); for (int i=0;i<30;i++) append(other);
        var pool = Executors.newFixedThreadPool(6); var start = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<MvcResult>>();
            for (int position : List.of(5,30,15,2,29,1)) futures.add(pool.submit(() -> { start.await(); try { return confirm(Integer.toString(position)); } finally { SecurityContextHolder.clearContext(); } }));
            start.countDown(); for (var future : futures) assertEquals(200, future.get(20, TimeUnit.SECONDS).getResponse().getStatus());
            assertEquals("30", json(state()).path("data").path("lastReadSequence").textValue()); append(other);
            assertTrue(json(state()).path("data").path("hasNew").booleanValue());
            var positions = readEvents().stream().map(row -> com.mogakjak.mogakjak.domain.chat.realtime.ChatEventJson.decode(row.getPayload(), com.mogakjak.mogakjak.domain.chat.realtime.ChatEvents.DirectedReadState.class).event().lastReadSequence()).toList();
            assertEquals(positions.size(), new HashSet<>(positions).size()); assertTrue(positions.contains("30"));
        } finally { start.countDown(); pool.shutdownNow(); }
    }
    @Test void groupRoundTripAndNewHttpRequestsPreserveIndependentConfirmation() throws Exception {
        append(peer()); confirm("1"); append(peer());
        var second = groups.saveAndFlush(Group.builder().name("second").build()); memberships.saveAndFlush(UserGroup.create(me, second, GroupRole.MEMBER));
        storage.append(second.getId(), peer().getId(), UUID.randomUUID(), "other room");
        var result = mvc.perform(get("/api/groups/"+second.getId()+"/chat/state").header("Authorization", token(me))).andReturn(); assertTrue(json(result).path("data").path("hasNew").booleanValue());
        var membership = memberships.findByUser_IdAndGroup_Id(me.getId(), group.getId()).orElseThrow();
        new TransactionTemplate(manager).executeWithoutResult(status -> memberships.findById(membership.getId()).orElseThrow().leaveGroupSession());
        assertEquals("1", json(state()).path("data").path("lastReadSequence").textValue()); assertTrue(json(state()).path("data").path("hasNew").booleanValue());
        confirm("2"); assertEquals("2", json(state()).path("data").path("lastReadSequence").textValue()); assertFalse(json(state()).path("data").path("hasNew").booleanValue());
        assertTrue(json(mvc.perform(get("/api/groups/"+second.getId()+"/chat/state").header("Authorization", token(me))).andReturn()).path("data").path("hasNew").booleanValue());
    }
    @Test void newMembershipAndRejoinExcludePreviousHistoryButKeepItQueryable() throws Exception {
        var other = peer(); append(other); confirm("1");
        var membership = memberships.findByUser_IdAndGroup_Id(me.getId(), group.getId()).orElseThrow(); memberships.deleteById(membership.getId()); append(other);
        assertEquals(403, state().getResponse().getStatus());
        new TransactionTemplate(manager).executeWithoutResult(status -> { storage.resetReadStateOnJoin(group.getId(), me.getId()); memberships.save(UserGroup.create(me, group, GroupRole.MEMBER)); });
        assertEquals("2", json(state()).path("data").path("lastReadSequence").textValue()); assertFalse(json(state()).path("data").path("hasNew").booleanValue());
        assertEquals(2, json(history("")).path("data").path("items").size()); append(other); assertTrue(json(state()).path("data").path("hasNew").booleanValue());
        var joined = user("new member");
        new TransactionTemplate(manager).executeWithoutResult(status -> { storage.resetReadStateOnJoin(group.getId(), joined.getId()); memberships.save(UserGroup.create(joined, group, GroupRole.MEMBER)); });
        var initial = json(mvc.perform(get(base+"/state").header("Authorization", token(joined))).andReturn()).path("data");
        assertEquals("3", initial.path("lastReadSequence").textValue()); assertFalse(initial.path("hasNew").booleanValue());
        append(other);
        assertTrue(json(mvc.perform(get(base+"/state").header("Authorization", token(joined))).andReturn()).path("data").path("hasNew").booleanValue());
    }
    @Test void loungeInitialBaselineIsCapturedOnceAndReentryKeepsUnread() throws Exception {
        new TransactionTemplate(manager).executeWithoutResult(status -> groups.findById(group.getId()).orElseThrow().markAsOfficialLounge(10));
        var other = peer(); append(other); org.mockito.Mockito.when(presence.contains(me.getId())).thenReturn(true);
        assertEquals("1", json(state()).path("data").path("lastReadSequence").textValue());
        org.mockito.Mockito.when(presence.contains(me.getId())).thenReturn(false); append(other); assertEquals(403, state().getResponse().getStatus());
        org.mockito.Mockito.when(presence.contains(me.getId())).thenReturn(true);
        assertEquals("1", json(state()).path("data").path("lastReadSequence").textValue()); assertTrue(json(state()).path("data").path("hasNew").booleanValue());
    }
    @Test void staleRepeatableReadSnapshotDoesNotHideNewlyCommittedConfirmation() throws Exception {
        append(peer()); storage.readSnapshot(group.getId(), me.getId()); var principal = actor(); var pool = Executors.newSingleThreadExecutor();
        try {
            new TransactionTemplate(manager).executeWithoutResult(status -> {
                assertEquals(0, storage.readSnapshot(group.getId(), me.getId()).lastReadSequence());
                try { pool.submit(() -> stateService.confirm(principal, group.getId(), 1)).get(10, TimeUnit.SECONDS); } catch(Exception e) { throw new AssertionError(e); }
                assertEquals("1", stateService.state(principal, group.getId()).lastReadSequence());
            });
        } finally { pool.shutdownNow(); }
    }
    @Test void authOwnershipAndFrameworkErrorsApplyToBothStateRoutes() throws Exception {
        append(peer()); assertEquals(401, mvc.perform(get(base+"/state")).andReturn().getResponse().getStatus());
        assertEquals(403, mvc.perform(put(base+"/read-state").header("Authorization", token(peer())).contentType(MediaType.APPLICATION_JSON).content("{\"lastReadSequence\":\"1\"}")).andReturn().getResponse().getStatus());
        assertEquals(405, mvc.perform(post(base+"/state").header("Authorization", token(me))).andReturn().getResponse().getStatus());
        assertEquals(415, mvc.perform(put(base+"/read-state").header("Authorization", token(me)).contentType(MediaType.TEXT_PLAIN).content("1")).andReturn().getResponse().getStatus());
        new TransactionTemplate(manager).executeWithoutResult(status -> users.findById(me.getId()).orElseThrow().softDelete()); assertEquals(401, state().getResponse().getStatus());
    }
    @Test void largeWatermarksRemainJsonStrings() throws Exception {
        storage.resetReadStateOnJoin(group.getId(), me.getId()); jdbc.update("update group_chat_sequence set last_sequence=9007199254740992 where group_id=?", binary(group.getId())); append(peer());
        var result = json(confirm("9007199254740993")).path("data"); assertTrue(result.path("lastReadSequence").isTextual()); assertEquals("9007199254740993", result.path("latestOtherSequence").textValue());
    }
    @Test void committedReadEventRetriesAfterRedisFailureWithoutRevertingConfirmedPosition() throws Exception {
        append(peer()); confirm("1"); org.mockito.Mockito.verifyNoInteractions(redis);
        org.mockito.Mockito.when(redis.convertAndSend(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any())).thenThrow(new IllegalStateException("private failure details"));
        assertEquals(0, delivery.deliverPending(20)); assertEquals("1", json(state()).path("data").path("lastReadSequence").textValue());
        assertEquals(1, readEvents().getFirst().getAttempts()); org.mockito.Mockito.reset(redis);
        jdbc.update("update group_chat_outbox set next_attempt_at='2000-01-01'"); assertEquals(1, delivery.deliverPending(20)); assertTrue(readEvents().isEmpty());
        org.mockito.Mockito.verify(redis).convertAndSend(org.mockito.ArgumentMatchers.eq("group-chat-read-state"), org.mockito.ArgumentMatchers.argThat(payload -> {
            var value = com.mogakjak.mogakjak.domain.chat.realtime.ChatEventJson.decode((String)payload, com.mogakjak.mogakjak.domain.chat.realtime.ChatEvents.DirectedReadState.class);
            return value.userId().equals(me.getId()) && value.event().groupId().equals(group.getId()) && value.event().lastReadSequence().equals("1");
        }));
    }
    private byte[] binary(UUID id) { return java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
}
