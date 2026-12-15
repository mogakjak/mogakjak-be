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
@Import({GroupChatController.class, GroupChatMessageService.class, AuthorizedGroupChatService.class,
        GroupChatAccessPolicy.class, GroupChatStorageService.class, TimeConfig.class,
        com.mogakjak.mogakjak.domain.chat.realtime.ChatOutboxWriter.class})
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.datasource.url=${ISSUE117_MYSQL_URL}", "spring.datasource.username=root",
        "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop", "spring.datasource.hikari.maximum-pool-size=12"})
@EnabledIfEnvironmentVariable(named = "ISSUE117_MYSQL_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/issue117_verify\\?.+")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GroupChatRecoveryMysqlTest {
    @Autowired GroupChatController controller;
    @Autowired GroupRepository groups;
    @Autowired UserRepository users;
    @Autowired UserGroupRepository memberships;
    @Autowired GroupChatStorageService storage;
    @Autowired GroupChatAccessPolicy access;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.mogakjak.mogakjak.domain.chat.realtime.ChatOutboxRepository outbox;
    @MockBean OfficialLoungePresenceService presence;
    private final String key = "issue117-api-test-secret-at-least-32-bytes";
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).setSerializationInclusion(JsonInclude.Include.NON_NULL);
    private MockMvc mvc;
    private User me;
    private Group group;
    private String base;
    @BeforeEach void setup() throws Exception {
        me = user("me");
        group = groups.saveAndFlush(Group.builder().name("api").build());
        memberships.saveAndFlush(UserGroup.create(me, group, GroupRole.MEMBER));
        base = "/api/groups/" + group.getId() + "/chat";
        var config = new JwtConfig(); config.setSecretKey(key); config.setIssuer("issue117");
        var filter = new GroupChatHttpFilter(new ChatTokenAuthenticator(config, Clock.systemUTC()), access, users, mapper);
        var requestWrapper = new SecurityContextHolderAwareRequestFilter(); requestWrapper.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(controller)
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
        return "Bearer " + Jwts.builder().issuer("issue117").claim("typ", "access").claim("userId", user.getId().toString())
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

    @Test void lostSuccessResponseIsRecoveredWithIdenticalIdAndOnePendingEvent() throws Exception {
        UUID request = UUID.randomUUID();
        var lost = send(me, request, " \r\n😀 **original**\t "); // The client discards this successful response.
        var replay = send(me, request, " \r\n😀 **original**\t ");
        assertEquals(201, lost.getResponse().getStatus()); assertEquals(200, replay.getResponse().getStatus());
        assertEquals(json(lost).get("data"), json(replay).get("data"));
        assertEquals(1, storage.page(group.getId(), null, null, null, 100).items().size());
        long pending = outbox.findAll().stream().filter(row -> row.getPayload().contains(group.getId().toString())).count();
        assertEquals(1, pending);
        assertEquals(409, send(me, request, "modified").getResponse().getStatus());
    }
    @Test void initialWindowGapAndInterruptedMultiPageRecoveryUseFixedSnapshotWithoutDuplicates() throws Exception {
        storage.append(group.getId(), me.getId(), UUID.randomUUID(), "initial");
        var initial = json(history("?limit=1")).path("data");
        assertEquals("1", initial.path("snapshotSequence").textValue());
        for (int i = 2; i <= 236; i++) storage.append(group.getId(), me.getId(), UUID.randomUUID(), "m" + i);
        var first = json(history("?afterSequence=1&limit=100")).path("data");
        assertEquals("236", first.path("snapshotSequence").textValue()); assertEquals("101", first.path("nextAfterSequence").textValue());
        // A concurrent socket event may arrive first. It must not become the recovery cursor.
        var live = storage.append(group.getId(), me.getId(), UUID.randomUUID(), "during recovery").message();
        assertEquals(237, live.getSequenceNumber());
        var second = json(history("?afterSequence=101&snapshotSequence=236&limit=100")).path("data");
        var last = json(history("?afterSequence=201&snapshotSequence=236&limit=100")).path("data");
        assertEquals("236", last.path("snapshotSequence").textValue()); assertFalse(last.path("hasMore").booleanValue());
        var ids = new HashSet<String>(); ids.add(initial.path("items").get(0).path("id").textValue());
        long previous = 1;
        for (var page : List.of(first, second, last)) for (var item : page.path("items")) {
            assertEquals(++previous, Long.parseLong(item.path("sequence").textValue())); assertTrue(ids.add(item.path("id").textValue()));
        }
        assertEquals(236, ids.size());
        // A retry after losing the second page may restart at the last completed position.
        assertEquals(first, json(history("?afterSequence=1&snapshotSequence=236&limit=100")).path("data"));
        var tail = json(history("?afterSequence=236&limit=100")).path("data");
        assertEquals(1, tail.path("items").size()); assertEquals(live.getId().toString(), tail.path("items").get(0).path("id").textValue());
        assertEquals("237", tail.path("snapshotSequence").textValue());
        var fixture = mapper.createObjectNode(); fixture.put("groupId", group.getId().toString()); fixture.put("userId", me.getId().toString());
        fixture.set("initial", initial); fixture.set("first", first); fixture.set("second", second); fixture.set("last", last); fixture.set("tail", tail);
        fixture.set("live", tail.path("items").get(0));
        var file = java.nio.file.Files.createTempFile("group-chat-recovery-", ".json");
        Process process = null;
        try {
            java.nio.file.Files.writeString(file, mapper.writeValueAsString(fixture));
            process = new ProcessBuilder("node", "clients/group-chat/verify-server-fixture.mjs", file.toString()).redirectErrorStream(true).start();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Node fixture validation timed out");
            assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            java.nio.file.Files.deleteIfExists(file);
        }
    }
    @Test void eachRecoveryPageRevalidatesCurrentMembershipAndAccount() throws Exception {
        for (int i = 0; i < 101; i++) storage.append(group.getId(), me.getId(), UUID.randomUUID(), "m" + i);
        assertEquals(200, history("?afterSequence=0&limit=100").getResponse().getStatus());
        var membership = memberships.findByUser_IdAndGroup_Id(me.getId(), group.getId()).orElseThrow();
        memberships.deleteById(membership.getId());
        assertEquals(403, history("?afterSequence=100&snapshotSequence=101&limit=100").getResponse().getStatus());
        assertEquals(403, send(me, UUID.randomUUID(), "retry after leave").getResponse().getStatus());
        memberships.saveAndFlush(UserGroup.create(me, group, GroupRole.MEMBER));
        assertEquals(200, history("?afterSequence=100&snapshotSequence=101&limit=100").getResponse().getStatus());
        new TransactionTemplate(manager).executeWithoutResult(status -> users.findById(me.getId()).orElseThrow().softDelete());
        assertEquals(401, history("?afterSequence=100&snapshotSequence=101&limit=100").getResponse().getStatus());
    }
}
