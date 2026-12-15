# 그룹 채팅 3.05 정책 및 연동 계약 (#112)

상태: #115 HTTP 전송·내역·발신자 조회, #116 실시간 이벤트·구독 READY·발신자 갱신을 구현했다. #117은 [복구 모듈·서버 교차 검증·연동 계약](group-chat-recovery.md)을 제공했다. #118은 [확인 상태 API·이벤트·모듈 연동](group-chat-read-state.md)을 구현했다. 실제 화면 적용은 #119에서 진행한다. 상세 운영 동작은 [실시간 전달](group-chat-realtime.md) 참고.
기준 코드: `develop@dc63ac1` (2026-12-13 확인). 실제 구현은 #113~#119에서 진행한다.
HTTP 스키마·요청/응답 예제: [OpenAPI 3.0.3](openapi/group-chat-3.05.json).

## 1. 확정 정책과 출시 범위

2026-12-13 작업 요청자의 답변으로 다음을 확정했다. 원본 정책서는 이 작업에서 수정하지 않았다.

| 항목 | 확정 내용 |
| --- | --- |
| 가입·재가입 | 가입 이전 전체 대화는 조회 가능. 가입·재가입 이전 대화는 New에서 제외하고 이후 상대방 메시지만 대상 |
| 입력·표시 | 일반 텍스트·기본 이모지. 마크다운 문법도 텍스트 그대로 표시하고 HTML로 해석하지 않음 |
| 욕설 필터 | #120에서 가능성 검토. 3.05 핵심 출시의 필수 조건에서 제외 |
| 그룹 탈퇴 발신자 | 기존 메시지 유지. 최신 닉네임·프로필 표시. 현재 그룹 소속이 아니면 방장 표시 없음 |
| 계정 탈퇴 발신자 | 기존 메시지 유지. 닉네임은 `탈퇴한 사용자`, `profileUrl=null`로 기본 이미지 사용, `groupRole=null` |

숫자 배지·상대방 읽음 표시·읽음 인원·1:1 채팅·별도 방 생성·수정/사용자 삭제·첨부·반응·검색·신고 UI는 제외한다.
운영자 삭제(#121) 및 별도 보관·파기 관리 고도화는 후순위다. NPC는 표시 전용이며 채팅 발신자로 만들지 않는다.
FAB·미리보기 30초·입력값 유지·스크롤·IME는 프론트 책임이며 메시지 수신만으로 창을 열지 않는다.

## 2. 기준 코드와의 차이

| 현재 코드 | 3.05 적용 방향 |
| --- | --- |
| `global/websocket/controller/ChatController`: `/chat/room/**`, 별도 `roomId`, 1:1 지원 | 새 API는 `/api/groups/{groupId}/chat/**`. 기존 `Group.id`를 사용 |
| `ChatService.saveMessage`: 요청의 `senderEmail`로 발신자 조회 | 인증 사용자로만 결정. 채팅 DTO에 이메일 미포함 |
| `ChatMessage.content`: 길이 500 | 2,000 코드 포인트와 MySQL utf8mb4 저장 용량을 지원하도록 #113에서 변경 설계 |
| `ReadStatus`: 메시지×참여자별 행, 전체 미읽음 읽기 처리 | 사용자×그룹의 단일 확인 위치. 본인 발신 제외 |
| `getChatHistory`: 전체 목록, 시각 정렬 | 커서 페이지, 서버가 확정한 그룹 내 순서 |
| `StompHandler`: 일부 그룹/개인 경로 무조건 허용, CONNECT에서 Principal 미설정 | #114에서 인증 Principal과 정확한 경로별 권한 검증·발신 시점 접근 차단 |
| `RedisPubSubService`: Redis → 로컬 Simple Broker | 그룹 메시지·확인 상태·정보 무효화·접근 종료 이벤트 확장 |
| `JwtAuthenticationFilter.handleException`: 오류도 HTTP 200 가능 | #114에서 새 채팅 경로의 실제 HTTP 상태와 오류 본문 계약 보장. 다른 API의 변경은 별도 판단 |

기존 채팅 테이블/경로를 그대로 새 기능에 연결하지 않는다. #113에서 운영 데이터 유무를 확인하고 신규 그룹 모델 또는 명시적 변환을 선택한다.
`/chat/**`, `/publish/{roomId}`, `/topic/{roomId}`를 통한 새 그룹 메시지 우회 접근도 #114에서 차단한다.
위 비교는 기준 코드 대비 설계다. #114에서 레거시 HTTP/구독/전송 우회를 차단했으며 기존 데이터는 이관하거나 삭제하지 않았다.

## 3. 인증과 접근 권한

- HTTP: `Authorization: Bearer <accessToken>`. UUID는 문자열. 쿠키/본문의 사용자 ID로 발신자를 선택하지 않는다.
- STOMP: 기존 SockJS `/connect`, CONNECT 헤더에 동일한 Bearer 토큰. 서명·만료·탈퇴 여부 검증 후 사용자 UUID를 세션 Principal에 연결한다.
- 일반 그룹: `UserGroupRepository.findByUserAndGroup`의 유효한 소속이 기준. `RESTING`/`PARTICIPATING` 또는 타이머 실행 여부는 채팅 권한 조건이 아니다.
- 공식라운지: `Group.isOfficialLounge=true`이면 `OfficialLoungeService.isEntered(userId)` → `OfficialLoungePresenceService.contains(userId)`가 기준이다. 사용자 `isActive`나 일반 그룹 소속으로 대체하지 않는다.
- 모든 조회·전송·확인 갱신·구독에서 접근 조건을 검증한다. 구독 시 사용자 경로 ID가 Principal과 같은지도 검사한다.
- 그룹 탈퇴·강퇴·삭제, 계정 탈퇴, 라운지 퇴장/입장 상태 제거 시 새 요청과 기존 구독의 추가 수신을 차단한다. 이미 단말로 전달된 내용은 회수할 수 없다.
- 차단은 해당 그룹 구독 단위이며 타이머 등 다른 구독을 일괄 종료하지 않는다. 다중 서버에서도 권한 변경 이후 채팅 payload가 전달되지 않게 outbound 단계의 권한 검증 또는 동등한 동기화 보장을 구현한다. 클라이언트의 unsubscribe만 신뢰하지 않는다.
- 라운지 입장 상태는 사용자 단위다. 한 탭에서 명시적 퇴장하면 같은 사용자의 다른 탭도 접근을 잃는다. 연결 종료에 따른 상태 정리는 기존 세션 수 관리와 동일하게 적용한다.
- Redis 등 접근 판단 의존성이 실패하면 권한을 허용하지 않고 재시도 가능한 503으로 처리한다.

## 4. 본문·순서·표시 규칙

### 본문

- `content`는 필수 문자열이며 Unicode 코드 포인트 1~2,000개. JS `Array.from(content).length`, Java `content.codePointCount(0, content.length())` 기준을 공유한다.
- `가`·`😀`는 각각 1개, `e`+결합 악센트는 2개, ZWJ 이모지는 구성 코드 포인트 수로 센다. 화면상 글자 묶음(grapheme) 수와 다를 수 있다.
- 공백·줄바꿈·마크다운 문법도 포함. 서버는 trim·Unicode 정규화·줄바꿈 변환 없이 원문을 저장한다. CRLF가 실제 요청에 있으면 2개로 센다.
- 빈 내용 또는 Unicode White_Space 문자와 U+200B/U+FEFF만으로 이뤄진 내용은 거부한다. 이 판정은 본문을 잘라내는 처리가 아니다.
- 잘못된 UTF-16 서로게이트는 거부한다. 프론트 붙여넣기 제한은 코드 포인트 경계에서 자르며, 서버의 초과 요청은 잘라 저장하지 않고 400으로 거부한다.
- 렌더러는 HTML/스크립트를 실행하지 않는다. 이번 계약에는 링크 자동 변환이나 HTML 지원을 포함하지 않는다.

### 서버 순서와 시각

- 메시지 `id`는 UUID. `sequence`는 그룹별 양의 64비트 정수이며 JSON에서는 정밀도 손실을 피하도록 10진 문자열로 전달한다. JS에서는 문자열 사전순이나 Number 대신 BigInt 등 정확한 비교를 사용한다.
- 빈 그룹/확인 위치의 시작값은 문자열 `"0"`. 모든 순서 필드는 같은 형식이다.
- 시각만으로 정렬하지 않는다. UUID는 중복 제거에, `sequence`는 정렬·복구·확인 위치에 사용한다.
- #113에서 그룹별 잠금/직렬화 등으로 낮은 sequence가 높은 sequence보다 늦게 커밋되는 상황을 방지한다. `snapshotSequence` 이하에 나중에 메시지가 끼어드는 구조는 허용하지 않는다. 롤백으로 번호에 빈 구간이 있어도 된다.
- `sentAt`은 서버 기준 ISO 8601 offset 포함(`2026-12-13T18:00:00.123+09:00`). DB의 LocalDateTime은 Asia/Seoul 의미를 명시적으로 부여해 직렬화한다. 날짜 구분은 프론트에서 Asia/Seoul로 계산한다.
- `sender`는 현재 정보다. 이메일을 반환하지 않는다. 방장 아이콘은 상대방 메시지의 현재 `groupRole=HOST`일 때만 표시한다.

## 5. HTTP API

공통 base: `/api/groups/{groupId}/chat`. `groupId`는 일반 그룹/공식라운지 모두 기존 그룹 UUID.
성공 본문은 기존 `ApiResponse<T>` 모양인 `{statusCode, message, data}`를 사용한다. 예제의 `message`는 UI 분기 키가 아니다.

| 메서드·경로 | 용도 | 성공 |
| --- | --- | --- |
| `POST /messages` | 전송·멱등 재시도 | 최초 201, 중복 재시도 200 |
| `GET /messages` | 최신/이전/누락 조회 | 200 |
| `GET /state` | 내 확인 위치와 New 상태 | 200 |
| `PUT /read-state` | 실제 수신한 위치까지 확인 | 200 |
| `GET /senders?userIds=<uuid>,<uuid>` | 대화 발신자 최신 표시 정보 일괄 조회 | 200 |

### 5.1 전송

```json
{"clientMessageId":"33333333-3333-4333-8333-333333333333","content":"오늘도 파이팅! 😀"}
```

- 응답 `data`는 OpenAPI의 `ChatMessage`. 메시지 ID·순서·서버 시각·요청 ID를 포함한다.
- 클라이언트는 새 전송 의도마다 UUID를 만들고, 결과 불명/실패 재시도에는 같은 ID와 본문을 사용한다. 의도적으로 같은 문장을 다시 보내는 경우는 새 ID다.
- `(groupId, 인증 userId, clientMessageId)`를 유일하게 저장한다. 동일 키·동일 본문은 기존 메시지를 반환하고 추가 이벤트를 발행하지 않는다. 다른 본문이면 409 `CHAT_IDEMPOTENCY_CONFLICT`.
- 중복 반환 시에도 현재 접근 권한을 먼저 검증한다. 재전송이 과거 권한을 되살리지 않는다.
- 성공은 DB 저장 확정이라는 뜻이다. 다른 참여자의 수신 완료라는 뜻이 아니다. 본문/요청 ID를 확인한 뒤 입력란을 초기화한다.
- 저장 성공 후 Redis 발행 실패 때문에 저장을 취소하거나 새 메시지를 만들지 않는다. 서버는 실패를 기록하고 발행 재시도를 수행한다. #116/#117에서 복구를 검증한다.

### 5.2 최신·이전·누락 조회

`limit`: 기본 50, 1~100. 빈 값/소수/범위 초과는 400. `beforeSequence`와 `afterSequence`는 동시에 사용할 수 없다.

| 요청 | 선택 방식 | 반환 순서 |
| --- | --- | --- |
| 커서 없음 | 조회 당시 커밋된 최신 N개 | 오름차순 |
| `beforeSequence=S` | S 미만의 메시지 중 가까운 N개 | 오름차순 |
| `afterSequence=S` | S 초과~snapshot 이하의 첫 N개 | 오름차순 |

```json
{"statusCode":200,"message":"OK","data":{"items":[],"hasMore":false,"nextBeforeSequence":null,"nextAfterSequence":null,"snapshotSequence":"0"}}
```

- `snapshotSequence`는 조회 시 확정된 최대 커밋 순서다. after 조회의 첫 페이지는 서버가 상한을 캡처하고 다음 페이지는 같은 값을 쿼리로 전달한다.
- `snapshotSequence` 쿼리는 after 모드에만 허용한다. `0 <= afterSequence <= snapshotSequence <= 현재 head`. `beforeSequence`는 양수이며 현재 head+1 이하. 범위 내 번호가 비어 있어도 커서는 유효하다.
- 최신/이전 모드에서 더 오래된 항목이 있으면 `hasMore=true`, `nextBeforeSequence=items[0].sequence`. `nextAfterSequence=null`.
- after 모드에서 상한까지 더 있으면 `hasMore=true`, `nextAfterSequence=마지막 item.sequence`. `nextBeforeSequence=null`. 종료 시 두 next 값은 null이다.
- after 모드의 `hasMore=false`는 해당 상한까지 복구 완료를 뜻한다. 항목이 없어도 복구 위치를 `snapshotSequence`까지 이동할 수 있다. 중간 실시간 메시지의 최대값으로 복구 위치를 건너뛰지 않는다.
- 다른 그룹 메시지 ID 대신 그룹에 종속된 숫자 커서를 사용한다. 읽기 전 접근 검증이 항상 선행된다.

### 5.3 New 상태와 확인 위치

```json
{"statusCode":200,"message":"OK","data":{"groupId":"11111111-1111-4111-8111-111111111111","lastReadSequence":"40","latestSequence":"42","latestOtherSequence":"41","hasNew":true}}
```

- `latestOtherSequence`는 현재 조회 상한 내 본인이 보내지 않은 가장 최근 메시지 순서(없으면 0).
- `hasNew = latestOtherSequence > lastReadSequence`. 본인 발신만으로 New를 만들지 않는다.
- `PUT /read-state` 요청: `{"lastReadSequence":"42"}`. 응답은 같은 State 모양이다.
- 같은 그룹에서 실제 수신한 메시지 순서 또는 시작 위치 0을 허용한다. 0은 메시지 유무와 관계없이 확인 위치를 되돌리지 않는 무변경 요청으로 처리해, 빈 내역 조회 직후 새 메시지가 도착하는 경합도 허용한다. 존재하지 않는 양수/미래/잘못된 순서는 400 `CHAT_INVALID_READ_POSITION`.
- 서버는 `max(기존 확인 위치, 요청 위치)`로 원자 갱신한다. 클라이언트는 서버 head가 아니라 자신이 받은 위치를 보낸다.
- 창을 열면 최신 내역 동기화 후 확인 요청. 창이 열린 동안 받은 메시지도 확인 처리한다. 과거 내역을 보고 있어도 정책상 확인이며, CHAT15의 스크롤 안내는 프론트 별도 상태다.
- 닫을 때/방을 이동할 때/새로고침만으로 확인 위치를 초기화하지 않는다. 다른 그룹의 상태를 덮어쓰지 않는다.
- 일반 그룹은 가입/재가입 시점의 커밋 head로 확인 위치를 초기화한다. 화면 진입이나 그룹 세션 퇴장/재진입은 재가입이 아니다.
- 공식라운지는 최초 이용 시점의 head로 초기화한다. 이후 퇴장·재입장·연결 끊김으로 확인 위치를 초기화하지 않는다. Redis presence 수명과 DB 확인 상태 수명은 분리한다.

### 5.4 발신자 정보 갱신

`GET /senders?userIds=...`: 1~100개의 중복 없는 UUID. 이 그룹 대화에 등장하는 발신자만 조회하며, 없는 발신자는 400 `CHAT_INVALID_SENDER`.
응답 `data.items`는 `Sender` 배열이다. `groupRole`은 `HOST`, `MEMBER`, null. 계정 탈퇴자의 `isDeleted=true`, `nickname="탈퇴한 사용자"`, `profileUrl=null`, `groupRole=null`.
이 API는 그룹을 떠난 발신자도 지원한다. 일반 멤버 목록 조회로 대체하면 탈퇴 발신자의 변경을 놓치므로 별도 제공한다.

## 6. STOMP 이벤트와 동기화

- 그룹 메시지/발신자 무효화: `/topic/group/{groupId}/chat`.
- 본인 확인 상태/접근 종료: `/topic/user/{userId}/chat` (본인만 구독).
- 그룹 메시지 전송용 STOMP SEND 경로는 제공하지 않는다. 기존 `/publish/{roomId}`는 새 그룹 채팅에 사용하지 않는다.
- Redis 채널은 `group-chat-message`, `group-chat-read-state`, `group-chat-sender-invalidated`, `group-chat-access-revoked`로 분리한다. 클라이언트가 Redis를 직접 구독하지 않는다.

| type | 전달 대상 | payload |
| --- | --- | --- |
| `CHAT_MESSAGE_CREATED` | 접근 가능한 그룹 구독자, 본인 포함 | `{type, message: ChatMessage}` |
| `CHAT_READ_STATE_UPDATED` | 해당 사용자의 모든 탭 | `{type, groupId, lastReadSequence}` |
| `CHAT_SENDERS_INVALIDATED` | 접근 가능한 그룹 구독자 | `{type, groupId, userIds}` |
| `CHAT_ACCESS_REVOKED` | 해당 사용자의 모든 탭 | `{type, groupId, reason}` |
| `CHAT_SUBSCRIPTION_READY` | 해당 세션의 해당 subscription만 | `{type, subscriptionId}` |

`reason`: `MEMBERSHIP_ENDED`, `LOUNGE_LEFT`, `GROUP_DELETED`, `ACCOUNT_DELETED`.
`CHAT_ACCESS_REVOKED`는 본문 없이 전달 가능하며, 수신 여부와 무관하게 서버에서 접근을 차단한다.

### 구독 완료와 최초 접속/복구

STOMP 클라이언트의 `onConnect` 또는 `subscribe()` 반환만으로 브로커 구독 활성화를 가정하지 않는다.
#116은 chat 전용 각 구독의 권한 검증 및 로컬 브로커 등록 완료 후 `CHAT_SUBSCRIPTION_READY`를 해당 세션에 직접 전송한다. Redis로 broadcast하지 않는다.
이 이벤트의 `subscriptionId`는 클라이언트가 SUBSCRIBE의 `id`에 넣은 값이다. 두 chat 구독의 READY 이후 조회를 시작한다. 실패/timeout은 구독 재시도로 처리한다.
Simple Broker의 STOMP receipt 지원 여부에 의존하지 않으며, 등록 완료 전 READY를 내보내는 구현은 허용하지 않는다. 이 보장은 #116의 통합 검증 대상이다.

1. 채팅창 접힘 상태에서도 현재 그룹의 두 chat 구독을 준비하고 이벤트를 버퍼링한다.
2. 최초 접속이면 최신 목록과 State를 조회하고, 목록의 snapshot을 복구 기준으로 삼는다. 재연결이면 마지막으로 복구 완료한 순서를 사용한다.
3. after 조회를 고정된 snapshot까지 모두 소진한다. 버퍼/조회/전송 응답은 메시지 ID로 중복 제거하고 sequence로 정렬한다.
4. 실시간 수신의 최대 sequence와 복구 완료 위치를 분리한다. 높은 번호가 먼저 도착했다고 중간 조회를 건너뛰지 않는다. after 페이지를 끝낸 경우에만 복구 완료 위치를 상한까지 이동한다.
5. 열린 창은 화면에 반영한 위치까지 확인 요청한다. 접힌 창은 확인하지 않고 State와 신규 이벤트로 New를 계산한다.
6. 연결이 유지돼도 Redis 발행/수신 실패를 복구하도록 현재 그룹에서 15초마다 after 조회를 수행한다. 창 열기·브라우저 포커스 복귀·온라인 복귀·재연결에도 즉시 동기화한다. 한 그룹의 복구 요청은 한 번에 하나만 실행하고 그룹 화면 이탈 시 주기 실행을 중단한다.

Redis Pub/Sub나 소켓에 영속 전달/정확히 한 번 전달을 기대하지 않는다. 영속 메시지 조회와 클라이언트 중복 제거로 최종 상태를 맞춘다.
과거 복구 메시지나 중복 메시지는 미리보기 내용/30초 타이머를 갱신하지 않는다. 새 상대방 메시지만 현재 미리보기보다 순서가 클 때 갱신한다. 순서가 오래된 이벤트가 나중에 와도 미리보기를 되돌리지 않는다.

### 여러 탭과 최신 표시 정보

- 확인 이벤트에는 `hasNew=false`를 넣지 않는다. 각 탭은 확인 위치의 max를 적용하고, 보유한 최신 상대방 순서와 비교해 New를 재계산한다. 늦은 이벤트가 이후 메시지를 지우지 않게 한다.
- State 조회 응답도 확인 위치/최신 상대방 순서의 max를 합성하며, 가입/재가입으로 상태 세대가 바뀌면 이전 요청을 취소하고 캐시를 다시 만든다.
- 닉네임·이미지 변경/계정 탈퇴 시, 사용자가 메시지를 보낸 그룹들에 `CHAT_SENDERS_INVALIDATED`를 발행한다. 그룹 탈퇴·강퇴·방장 위임 시에는 역할이 바뀐 발신자들을 무효화한다.
- 프론트는 현재 로드한 메시지들의 sender 캐시를 일괄 재조회한다. 무효화가 조회 중 도착하면 완료 후 다시 조회하며, 오래된 history 응답으로 최신 캐시를 덮어쓰지 않는다.
- 포커스 복귀·재연결·창 열기에도 로드된 발신자와 State를 갱신한다. Pub/Sub 유실 복구를 위해 15초 동기화에서도 로드된 발신자와 State를 재검증하되, 발신자 ID를 100개씩 나누고 겹치는 요청을 병합한다.
- 방장 왕관은 최신 역할 캐시 기준이며 본인 메시지에는 표시하지 않는다. 타이머·응원 등의 기존 이벤트 계약은 변경하지 않는다.

## 7. 오류와 재시도

채팅 오류 본문은 기존 공통 필드를 유지하고 기계 판독용 `code`를 추가한 채팅 전용 DTO를 #114/#115에서 구현한다.
예: `{"statusCode":400,"message":"메시지는 최대 2,000자까지 전송할 수 있습니다.","data":null,"code":"CHAT_CONTENT_TOO_LONG"}`.
일반 API의 ApiResponse를 일괄 변경하지 않는다. 인증/약관 필터 오류에는 code가 없을 수 있으므로 HTTP 상태와 statusCode도 처리한다. 새 chat 경로에서 실제 HTTP 상태가 오류와 일치하게 보장한다.

| HTTP | code 또는 상황 | 클라이언트 처리 |
| --- | --- | --- |
| 400 | `CHAT_INVALID_REQUEST`, `CHAT_EMPTY_CONTENT`, `CHAT_CONTENT_TOO_LONG`, `CHAT_INVALID_CURSOR`, `CHAT_INVALID_READ_POSITION`, `CHAT_INVALID_SENDER` | 입력/요청 수정, 자동 반복 금지 |
| 401 | 인증 누락·만료·탈퇴 | 기존 인증 갱신 절차. 성공 시 재연결·재검증 후 동일 요청 ID 재시도 |
| 403 | `CHAT_ACCESS_DENIED` 또는 기존 약관 미동의 | 채팅 접근 종료/기존 약관 흐름, 자동 재전송 중단 |
| 404 | `CHAT_GROUP_NOT_FOUND` | 그룹 화면/채팅 종료 |
| 409 | `CHAT_IDEMPOTENCY_CONFLICT` | 같은 ID의 내용 변경 오류. 자동으로 새 ID를 만들어 재전송하지 않음 |
| 500 | `CHAT_INTERNAL_ERROR` | 결과 불명으로 보고 동일 요청 ID로 제한된 재시도 |
| 503 | `CHAT_TEMPORARILY_UNAVAILABLE` | 지수 backoff+jitter로 제한된 재시도 |
| 네트워크 timeout/응답 유실 | 저장 여부 불명 | 입력/실패 메시지 유지, 동일 요청 ID로 재시도 |

STOMP CONNECT/SUBSCRIBE 실패는 ERROR 프레임으로 전달해 해당 구독을 실패 처리한다. 인증 오류 뒤에는 토큰 갱신 없이 무한 재연결하지 않는다.
서버는 채팅 본문·이메일·Bearer 토큰을 로그에 기록하지 않는다. 실패 로그는 메시지/그룹/요청 ID와 단계 중심으로 남긴다.

## 8. 구현 이슈와 완료 검증

| 이슈 | 이 계약에서 구현할 부분 |
| --- | --- |
| #113 | 그룹 메시지·코드 포인트 저장 용량·커밋 순서·요청 ID·확인 위치·재가입 초기화 |
| #114 | REST/STOMP 인증·개인 채널 본인 확인·새 chat 경로 HTTP 오류·접근 종료·레거시 우회 차단 |
| #115 | 전송·커서 조회·발신자 일괄 조회·입력 검증·채팅 오류 DTO |
| #116 | 커밋 후 이벤트·Redis 분산 전달·구독 READY·발신자 정보 무효화 |
| #117 | 동일 ID 재시도·고정 상한 복구·15초 재검증·유실/중복 프론트 연동 |
| #118 | State/확인 API·New·다중 탭·라운지 확인 상태 영속화 |
| #119 | 코드 포인트 경계·가입/탈퇴·역순 이벤트·구독/조회 경쟁·발행 유실·기존 기능 회귀 |
| #120 | 욕설 필터 검토, 핵심 출시 비필수 |
| #121 | 선택 삭제 적용 시 tombstone/무효화·New 재계산·원문 미노출 추가 계약 |

프론트·백엔드는 최소한 다음 예시를 같은 결과로 처리한다.

- `😀` 2,000개는 허용, 2,001개는 거부. 앞뒤 공백/줄바꿈은 원문 유지. 공백만 있는 본문은 거부.
- 가입 시 head=40 → read=40. 과거 조회 가능, New=false. 이후 상대방 41 → New=true, 본인 42만으로는 New가 추가되지 않음.
- 한 탭에서 41까지 확인한 뒤 상대방 42가 도착. 늦게 온 read=41 이벤트로 42의 New가 사라지지 않음.
- 같은 ID를 동시 재전송해도 한 건만 저장. 같은 ID의 다른 본문은 409. 저장 직후 응답 유실 시 기존 메시지로 복구.
- 실시간 45가 44보다 먼저 도착해도 after=43 조회로 44를 복구. 조회 상한 이하에 늦은 DB 커밋이 끼어들지 않음.
- snapshot=100, after=0, limit=50이면 첫 페이지 후 after=50&snapshotSequence=100, 두 번째 완료 후 복구 위치=100. 그동안 101 수신은 별도 병합.
- 공식라운지 퇴장 후 재입장 시 기존 확인 위치 유지. 일반 그룹 탈퇴/재가입 시 재가입 시점 head로 초기화.
- 탈퇴/강퇴 이후 기존 다른 서버 연결도 새 본문 수신 불가. 탈퇴한 발신자의 프로필 변경은 과거 대화에 반영. 계정 탈퇴는 익명 표시.

## References

- [원본 상세 정책서](https://docs.google.com/spreadsheets/d/1MuL886GcfMbgXKu-kcvjYYGwW5F8RjKKDeiLuEDxxGM/edit#gid=2105263312)
- [화면별 정책 및 디자인 링크](https://www.figma.com/design/EzcQA6mW3sQFrdlojNIZJ8/?node-id=1000-56398) — 이 문서는 UI 시안 검토를 대체하지 않는다.
- [작업 이슈 및 전체 구현 순서](https://github.com/mogakjak/mogakjak-be/issues/112)
- [OpenAPI 3.0.3 형식](https://spec.openapis.org/oas/v3.0.3)
