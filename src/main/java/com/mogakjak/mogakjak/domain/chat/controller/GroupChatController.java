package com.mogakjak.mogakjak.domain.chat.controller;

import com.mogakjak.mogakjak.domain.chat.controller.dto.*;
import com.mogakjak.mogakjak.domain.chat.controller.dto.GroupChatResponses.*;
import com.mogakjak.mogakjak.domain.chat.security.*;
import com.mogakjak.mogakjak.domain.chat.service.*;
import com.mogakjak.mogakjak.global.common.ApiResponse;
import com.mogakjak.mogakjak.global.exception.status.SuccessCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;
import java.util.*;

@RestController
@RequiredArgsConstructor
@Tag(name = "Group chat 3.05")
@RequestMapping("/api/groups/{groupId}/chat")
public class GroupChatController {
    private final GroupChatMessageService service;

    @Operation(summary = "그룹 메시지 전송", description = "최초 저장 201, 동일 요청 재시도 200. clientMessageId는 재시도 동안 유지합니다. 일반 텍스트 최대 2,000 코드 포인트입니다.")
    @PostMapping(value = "/messages", consumes = "application/json")
    public ResponseEntity<ApiResponse<Message>> send(Principal actor, @PathVariable("groupId") UUID groupId,
                                                    @Valid @RequestBody SendGroupChatRequest request) {
        var result = service.send(actor, groupId, request.clientMessageId(), request.content());
        var status = result.created() ? SuccessCode.CREATED : SuccessCode.OK;
        return ResponseEntity.status(status.getHttpStatus()).body(ApiResponse.success(status, result.message()));
    }

    @Operation(summary = "최신·이전·누락 메시지 조회", description = "모든 결과는 오름차순. beforeSequence와 afterSequence는 함께 지정할 수 없으며 after 복구의 snapshotSequence는 페이지마다 유지합니다. 기본 50, 최대 100개입니다.")
    @GetMapping("/messages")
    public ApiResponse<Page> history(Principal actor, @PathVariable("groupId") UUID groupId,
            @RequestParam(name = "beforeSequence", required = false) String before,
            @RequestParam(name = "afterSequence", required = false) String after,
            @RequestParam(name = "snapshotSequence", required = false) String snapshot,
            @RequestParam(name = "limit", required = false) String limit) {
        return ApiResponse.success(SuccessCode.OK, service.history(actor, groupId, sequence(before), sequence(after), sequence(snapshot), limit(limit)));
    }

    @Operation(summary = "대화 발신자의 최신 표시 정보", description = "이 그룹 메시지의 발신자 UUID를 쉼표로 구분해 1~100명 조회합니다. 탈퇴 발신자도 포함하며 계정 탈퇴는 익명 처리합니다.")
    @GetMapping("/senders")
    public ApiResponse<Senders> senders(Principal actor, @PathVariable("groupId") UUID groupId,
                                       @RequestParam("userIds") String userIds) {
        List<UUID> ids;
        try { ids = Arrays.stream(userIds.split(",", -1)).map(ChatIdentity::parseUuid).toList(); }
        catch (ChatAccessException e) { throw ChatAccessException.invalidSender(); }
        return ApiResponse.success(SuccessCode.OK, service.senders(actor, groupId, ids));
    }
    private Long sequence(String value) {
        if (value == null) return null;
        try {
            if (!value.matches("0|[1-9][0-9]{0,18}")) throw new NumberFormatException();
            return Long.parseLong(value);
        } catch (NumberFormatException e) { throw new GroupChatStorageException(GroupChatStorageException.Reason.INVALID_CURSOR); }
    }
    private int limit(String value) {
        if (value == null) return 50;
        try {
            if (!value.matches("[0-9]+")) throw new NumberFormatException();
            int parsed = Integer.parseInt(value);
            if (parsed < 1 || parsed > 100) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException e) { throw ChatAccessException.invalidRequest(); }
    }
}
