# 그룹 메시지 REST API (#115)

[전체 계약](group-chat-contract.md)과 [OpenAPI](openapi/group-chat-3.05.json)의 전송·내역·발신자 조회를 구현했다.
공통 base는 `/api/groups/{groupId}/chat`, 인증은 `Authorization: Bearer <accessToken>`이다.
일반 그룹은 현재 멤버, 공식라운지는 현재 입장 사용자만 접근하며 약관/계정 상태도 검증한다.

## 전송

`POST /messages`, `Content-Type: application/json`

```json
{"clientMessageId":"33333333-3333-4333-8333-333333333333","content":"오늘도 파이팅! 😀"}
```

- 최초 저장은 HTTP/본문 statusCode 201, 같은 요청 ID·같은 본문 재시도는 200. 응답 data는 메시지다.
- 같은 사용자·그룹·ID에 다른 본문이면 409 `CHAT_IDEMPOTENCY_CONFLICT`. 재시도에 새 ID를 만들지 않는다.
- 발신자 ID는 인증 사용자에서 결정한다. senderId/senderEmail 등 추가 JSON 필드는 거부한다.
- content는 문자열만 허용한다. 숫자/배열/객체의 자동 문자열 변환, 빈/공백 전용 본문, 2,000 코드 포인트 초과, 잘못된 서로게이트를 거부한다.
- 빈 문자열과 초과는 각각 CHAT_EMPTY_CONTENT / CHAT_CONTENT_TOO_LONG, 나머지 JSON/형식 오류는 CHAT_INVALID_REQUEST(400).
- clientMessageId는 36자 UUID 문자열이며 base64나 축약 UUID 형식은 받지 않는다. 본문의 공백·줄바꿈·마크다운 문자는 원문대로 저장한다.
- 반환 필드: id, groupId, sequence(문자열), clientMessageId, content, sentAt(ISO 8601 +09:00), sender.
- DB DATETIME(6)에 맞춰 저장 전 시각을 마이크로초로 고정한다. 최초 응답과 재시도 사이에 DB 반올림으로 sentAt이 달라지지 않는다.
- 저장과 응답 발신자 조회를 같은 권한 잠금/트랜잭션으로 묶는다. 응답 DTO를 만들기 전에 잠금을 풀어 탈퇴 경합으로 성공한 저장이 실패 응답으로 바뀌는 상황을 피한다.

## 최신·이전·누락 조회

`GET /messages?limit=50&beforeSequence=<순서>` 또는 `?afterSequence=<순서>&snapshotSequence=<상한>`.

- 커서 없음: 최신 N개. before: 해당 순서 미만의 가까운 N개. after: 해당 순서 초과부터 고정 상한까지 N개.
- 모든 items는 sequence 오름차순. before와 after 동시 사용은 400. snapshot은 after 모드에만 허용한다.
- limit은 기본 50, 1~100 정수. 빈 값/소수/범위 초과 거부. 커서는 부호·앞자리 0·64비트 초과를 허용하지 않는 10진 문자열이다(0 자체는 after/snapshot에서 허용).
- 응답 data: items, hasMore, nextBeforeSequence, nextAfterSequence, snapshotSequence. 모든 순서 값은 문자열이고 사용하지 않는 next 필드는 null로 제공한다.
- after 첫 페이지의 snapshotSequence를 후속 페이지에도 전달한다. hasMore=false이면 해당 상한까지 복구 완료다. 이후 새 메시지는 별도 after 조회로 받는다.
- 새 가입/재가입 사용자도 가입 전 전체 내역을 조회한다. 가입 시점은 New 확인 위치에만 영향을 준다.
- 빈 내역은 items=[], hasMore=false, nextBeforeSequence=null, nextAfterSequence=null, snapshotSequence="0".

## 발신자 정보

`GET /senders?userIds=<UUID>,<UUID>`: 1~100개의 중복 없는 발신자 UUID. 이 그룹에 메시지를 보낸 사용자만 조회한다.
응답 data.items의 항목은 userId, nickname, profileUrl, groupRole, isDeleted다. 이메일은 포함하지 않는다.
정상 발신자는 최신 닉네임·이미지 및 현재 HOST/MEMBER 역할, 그룹 탈퇴자는 최신 정보와 groupRole=null, 계정 탈퇴자는 `탈퇴한 사용자`·이미지 null·역할 null로 반환한다.
없는 발신자·잘못된 UUID·중복/빈 목록은 400 CHAT_INVALID_SENDER. 내역 조회도 같은 발신자 정보를 한 번에 묶어 조회하며 메시지마다 별도 쿼리를 만들지 않는다.
profileUrl/groupRole/cursor의 null은 전역 JSON null 생략 설정과 관계없이 포함한다.

## 오류와 후속 연결

채팅 오류는 실제 HTTP 상태와 statusCode가 일치하는 `{statusCode,message,data:null,code}`다.
인증 401, 접근 403, 그룹 없음 404, 잘못된 요청/커서 400, 요청 ID 충돌 409를 구분한다. 지원하지 않는 메서드/콘텐츠 형식은 405/415를 유지한다.
일시 DB 장애는 503, 예상 밖 오류는 500. 성공의 message 문구로 분기하지 않는다.

#116에서 created=true인 최초 저장에 대해 동일 트랜잭션 outbox 등록과 커밋 후 Redis 발행을 연결했다. 자세한 장애·재시도 동작은 [실시간 전달](group-chat-realtime.md) 참고.
#117의 [복구 모듈·오류별 재시도 및 적용 예제](group-chat-recovery.md)는 위 전송/조회 API를 사용한다.
GET /state 및 PUT /read-state는 #118에서 구현했다. [상태·확인 API와 다중 탭 정책](group-chat-read-state.md)을 참고한다.
숫자 배지·읽음 인원·마크다운 렌더링·사용자 삭제/수정은 제공하지 않는다.

## 검증

전용 MySQL DB에서 실제 HTTP 필터·컨트롤러·검증·저장 계층을 함께 검증한다. 실제 SecurityConfig 체인의 순서는 #114 테스트로도 검증한다.
동시 재시도, 최초/중복 응답 일치, 공백·이모지·유형·위조 발신자 필드, 105개 페이지/상한, 2^53 초과 순서 문자열, 신규 가입의 과거 조회, 탈퇴 발신자 정보, 인증/권한, 405/415를 확인한다.

```sh
ISSUE115_MYSQL_URL='jdbc:mysql://127.0.0.1:33413/issue115_verify?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul' \
./gradlew test --tests 'com.mogakjak.mogakjak.domain.chat.controller.GroupChatApiMysqlTest'
```

테스트는 loopback의 issue115_verify DB에서만 활성화된다. 전용 컨테이너 root/빈 암호를 사용하며 운영/개발 DB에는 적용하지 않는다.
