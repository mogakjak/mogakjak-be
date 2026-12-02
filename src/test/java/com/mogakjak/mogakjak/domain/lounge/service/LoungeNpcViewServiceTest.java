package com.mogakjak.mogakjak.domain.lounge.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mogakjak.mogakjak.domain.lounge.dto.LoungeNpcMemberResponse;
import com.mogakjak.mogakjak.domain.lounge.npc.*;
import com.mogakjak.mogakjak.domain.user.entity.ImageCharacter;
import com.mogakjak.mogakjak.domain.user.repository.ImageCharacterRepository;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LoungeNpcViewServiceTest {
    private final LoungeNpcService service = mock(LoungeNpcService.class);
    private final ImageCharacterRepository images = mock(ImageCharacterRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-04T09:00:30Z"), ZoneOffset.UTC);
    private final LoungeNpcViewService view = new LoungeNpcViewService(service, images, clock);

    @Test
    void emptyStateDoesNotReadImages() {
        assertTrue(view.members(0, 10).isEmpty());
        verifyNoInteractions(images);
    }

    @Test
    void rendersAssignedCharacterLevelsAndImagesWithSeoulTimeAndElapsedSeconds() throws Exception {
        when(service.states()).thenReturn(List.of(state(LoungeNpcType.A), state(LoungeNpcType.B), state(LoungeNpcType.C)));
        when(images.findAllByLevelInAndIsActiveTrueOrderByCreatedAtAsc(List.of(11, 7, 2)))
                .thenReturn(List.of(image(2, "방울뽀모"), image(7, "시크오렝"), image(11, "상큼레몽")));
        List<LoungeNpcMemberResponse> members = view.members(1, 10);
        assertEquals(3, members.size()); // 감축 지연 중에는 목표 인원을 일시적으로 초과할 수 있다.
        LoungeNpcMemberResponse first = members.getFirst();
        assertEquals("A", first.npcId());
        assertEquals("모각이", first.nickname());
        assertEquals(11, first.level());
        assertEquals("https://example.com/lv11.png", first.profileUrl());
        assertEquals("집중이", members.get(1).nickname());
        assertEquals(7, members.get(1).level());
        assertEquals("https://example.com/lv7.png", members.get(1).profileUrl());
        assertEquals("동동이", members.get(2).nickname());
        assertEquals(2, members.get(2).level());
        assertEquals("https://example.com/lv2.png", members.get(2).profileUrl());
        assertEquals(LocalDateTime.of(2026, 11, 4, 18, 0), first.enteredAt());
        assertEquals(30L, first.personalTimerSeconds());
        assertEquals("코딩테스트 준비", first.todoTitle());
        var json = new ObjectMapper().registerModule(new JavaTimeModule()).valueToTree(first);
        assertFalse(json.has("userId"));
        assertFalse(json.has("todoId"));
        verify(images, times(1)).findAllByLevelInAndIsActiveTrueOrderByCreatedAtAsc(List.of(11, 7, 2));
        verifyNoMoreInteractions(images);
    }

    @Test
    void characterAssignmentsStayFixedAfterActivityEndsAndOnReentry() {
        long now = clock.millis();
        when(service.states()).thenReturn(List.of(
                new LoungeNpcState(LoungeNpcType.A, 0, now - 10_000_000, now - 1, null, null),
                new LoungeNpcState(LoungeNpcType.B, 1, now - 10_000_000, now - 1, null, null),
                new LoungeNpcState(LoungeNpcType.C, 2, now - 10_000_000, now - 1, null, null)
        ), List.of(state(LoungeNpcType.A), state(LoungeNpcType.B), state(LoungeNpcType.C)));
        when(images.findAllByLevelInAndIsActiveTrueOrderByCreatedAtAsc(List.of(11, 7, 2)))
                .thenReturn(List.of(image(11, "상큼레몽"), image(7, "시크오렝"), image(2, "방울뽀모")));

        var completed = view.members(0, 10);
        var reentered = view.members(0, 10);

        assertEquals(List.of(11, 7, 2), completed.stream().map(LoungeNpcMemberResponse::level).toList());
        assertEquals(completed.stream().map(LoungeNpcMemberResponse::level).toList(),
                reentered.stream().map(LoungeNpcMemberResponse::level).toList());
        assertEquals(completed.stream().map(LoungeNpcMemberResponse::profileUrl).toList(),
                reentered.stream().map(LoungeNpcMemberResponse::profileUrl).toList());
    }

    @Test
    void missingAssignedImageDoesNotHideOtherNpcOrChangeAssignedLevel() {
        when(service.states()).thenReturn(List.of(state(LoungeNpcType.A), state(LoungeNpcType.B), state(LoungeNpcType.C)));
        when(images.findAllByLevelInAndIsActiveTrueOrderByCreatedAtAsc(List.of(11, 7, 2)))
                .thenReturn(List.of(image(11, "상큼레몽"), image(2, "방울뽀모")));

        var members = view.members(0, 10);

        assertEquals(3, members.size());
        assertEquals("https://example.com/lv11.png", members.get(0).profileUrl());
        assertEquals(7, members.get(1).level());
        assertNull(members.get(1).profileUrl());
        assertEquals("https://example.com/lv2.png", members.get(2).profileUrl());
    }

    @Test
    void usesOldestActiveCharacterWhenAssignedLevelHasDuplicates() {
        when(service.states()).thenReturn(List.of(state(LoungeNpcType.A)));
        when(images.findAllByLevelInAndIsActiveTrueOrderByCreatedAtAsc(List.of(11)))
                .thenReturn(List.of(image(11, "상큼레몽"),
                        ImageCharacter.builder().level(11).imageUrl("https://example.com/newer.png").build()));

        assertEquals("https://example.com/lv11.png", view.members(0, 10).getFirst().profileUrl());
    }

    @Test
    void limitsVisibleNpcByRealUserCapacity() {
        when(service.states()).thenReturn(List.of(state(LoungeNpcType.A), state(LoungeNpcType.B), state(LoungeNpcType.C)));
        assertEquals("A", view.members(9, 10).getFirst().npcId());
        assertTrue(view.members(10, 10).isEmpty());
    }

    @Test
    void missingImageFallsBackToNullAndElapsedTimeIsBounded() {
        long now = clock.millis();
        when(service.states()).thenReturn(List.of(
                new LoungeNpcState(LoungeNpcType.A, 0, now + 1000, now + 10_000, null, null),
                new LoungeNpcState(LoungeNpcType.B, 1, now - 20_000, now - 10_000, null, null)));
        var members = view.members(0, 10);
        assertNull(members.getFirst().profileUrl());
        assertEquals(11, members.getFirst().level());
        assertEquals(0L, members.get(0).personalTimerSeconds());
        assertEquals(10L, members.get(1).personalTimerSeconds());
    }

    @Test
    void npcFailureDoesNotPreventRealUserResponseOrEntry() {
        when(service.states()).thenThrow(new IllegalStateException("redis unavailable"));
        doThrow(new IllegalStateException("redis unavailable")).when(service).reconcile(10);
        assertTrue(view.members(1, 10).isEmpty());
        assertDoesNotThrow(() -> view.reconcile(10));
    }

    private LoungeNpcState state(LoungeNpcType type) {
        long entered = clock.millis() - 30_000;
        return new LoungeNpcState(type, 0, entered, entered + type.minActivitySeconds() * 1000L, null, null);
    }

    private ImageCharacter image(int level, String name) {
        return ImageCharacter.builder().level(level).name(name)
                .imageUrl("https://example.com/lv" + level + ".png").isActive(true).build();
    }
}
