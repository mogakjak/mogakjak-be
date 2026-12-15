package com.mogakjak.mogakjak.domain.chat.controller;

import com.mogakjak.mogakjak.domain.chat.controller.dto.GroupChatResponses.State;
import com.mogakjak.mogakjak.domain.chat.controller.dto.UpdateGroupChatReadStateRequest;
import com.mogakjak.mogakjak.domain.chat.service.GroupChatStateService;
import com.mogakjak.mogakjak.global.common.ApiResponse;
import com.mogakjak.mogakjak.global.exception.status.SuccessCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@Tag(name = "Group chat 3.05")
@RequestMapping("/api/groups/{groupId}/chat")
public class GroupChatStateController {
    private final GroupChatStateService service;
    @Operation(summary = "내 그룹 채팅 New 상태", description = "본인 발신 제외. 확인 위치와 메시지 순서는 10진 문자열입니다.")
    @GetMapping("/state")
    public ApiResponse<State> state(Principal actor, @PathVariable("groupId") UUID groupId) {
        return ApiResponse.success(SuccessCode.OK, service.state(actor, groupId));
    }
    @Operation(summary = "수신한 위치까지 확인", description = "동일 그룹의 유효한 메시지 순서 또는 0. 기존 위치보다 뒤로 이동하지 않으며 변경 시 본인의 모든 탭에 알립니다.")
    @PutMapping(value = "/read-state", consumes = "application/json")
    public ApiResponse<State> confirm(Principal actor, @PathVariable("groupId") UUID groupId,
                                     @Valid @RequestBody UpdateGroupChatReadStateRequest request) {
        return ApiResponse.success(SuccessCode.OK, service.confirm(actor, groupId, request.position()));
    }
}
