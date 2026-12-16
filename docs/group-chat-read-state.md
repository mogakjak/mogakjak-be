# New 상태·다중 탭 확인 동기화 (#118)

사용자·그룹별 확인 위치를 DB에 유지하고, 상대방 메시지 중 마지막 확인 위치보다 뒤의 메시지가 있으면 New를 표시한다.
숫자 배지·상대방 읽음 표시·읽음 인원은 제공하지 않는다. 그룹 세션 이탈/재진입·다른 그룹 이동·브라우저 새로고침은 확인 위치를 초기화하지 않는다.

## HTTP API

두 API 모두 기존 채팅 Bearer 인증·약관·현재 그룹 소속/라운지 presence 검증을 적용한다. 사용자 ID는 인증에서 결정하며 본문으로 받지 않는다.

`GET /api/groups/{groupId}/chat/state`

```json
{"statusCode":200,"message":"OK","data":{"groupId":"11111111-1111-4111-8111-111111111111","lastReadSequence":"40","latestSequence":"42","latestOtherSequence":"41","hasNew":true}}
```

- lastReadSequence: 저장된 마지막 확인 위치.
- latestSequence: 그룹의 확정된 최대 메시지 순서.
- latestOtherSequence: 그 상한 안에서 본인이 보낸 메시지를 제외한 최대 순서. 없으면 "0".
- hasNew: `latestOtherSequence > lastReadSequence`.

모든 순서는 signed 64비트 범위의 10진 문자열이다. 상태 조회도 그룹 잠금과 현재 읽기를 사용해 오래된 트랜잭션/JPA 캐시가 최근 확인 위치를 숨기지 않게 한다.
아직 확인 행이 없는 기존 일반 멤버는 0을 시작 위치로 생성한다. 상태 조회만으로 최신 메시지를 확인 처리하지 않는다.

`PUT /api/groups/{groupId}/chat/read-state`, `Content-Type: application/json`

```json
{"lastReadSequence":"42"}
```

응답은 같은 State 형식이다. 서버는 같은 그룹에 실제 존재하는 양수 메시지 순서, 현재 head 이하인 위치만 받는다. 미래·없는 양수 위치는 400 CHAT_INVALID_READ_POSITION.
0은 메시지가 존재해도 유효한 무변경 요청이다. 숫자 JSON·null·잘못된 10진 표기·64비트 초과·추가 본문 필드는 거부한다.
존재/상한 오류와 잘못된 위치 문자열은 CHAT_INVALID_READ_POSITION, JSON 유형/누락/추가 필드는 CHAT_INVALID_REQUEST(400)로 구분한다.

확인 위치는 그룹 잠금 안에서 `max(기존, 요청)`로만 이동한다. 순서가 뒤바뀐 요청과 중복/0 요청은 위치를 되돌리지 않는다.
기존 HTTP 401/403/404/405/415/500/503 오류 계약도 그대로 적용한다.
서버는 위치의 그룹·존재·상한을 검증하며 실제 화면 반영 여부는 클라이언트의 렌더 완료 콜백에서 결정한다. 서버 head를 그대로 확인 요청에 넣지 않는다.

## 최초 기준과 유지 정책

일반 그룹 신규 가입/재가입은 가입 트랜잭션에서 멤버 행을 넣기 전에 해당 그룹 head로 초기화한다(#114 연결).
가입 전 대화는 계속 조회할 수 있지만 New에는 포함하지 않는다. 단순 그룹 세션 퇴장/재입장과 멤버십 탈퇴/재가입은 구분한다.

공식라운지는 최초 입장 성공 트랜잭션에서 한 번만 head로 초기화한다. 입장 이력이 있지만 확인 행이 없는 사용자는 첫 승인된 채팅 접근에서도 이를 보완한다.
재입장·다중 탭 입장·연결 복구는 기존 확인 위치를 유지한다. presence의 소멸은 영속 확인 위치를 지우지 않는다.

## 다중 서버·다중 탭 이벤트

위치가 실제로 증가하면 같은 DB 트랜잭션에 outbox 항목을 등록한다. 롤백하면 확인 위치와 이벤트가 함께 취소된다.
같은 위치/역순/0 요청은 추가 이벤트를 만들지 않는다. 커밋 후 기존 작업자가 Redis `group-chat-read-state`에 발행하며 실패 시 #116의 재시도를 사용한다.

```json
{"type":"CHAT_READ_STATE_UPDATED","groupId":"11111111-1111-4111-8111-111111111111","lastReadSequence":"42"}
```

전달 대상은 해당 사용자의 `/topic/user/{userId}/chat`을 구독한 모든 탭이다. 다른 사용자나 그룹 채널에는 확인 위치를 공개하지 않는다.
각 서버는 현재 그룹 접근을 다시 확인하고 본인 개인 chat으로 전달한다. 계정 만료/접근 종료 후에는 일반 채팅 outbound 검증을 적용한다.
이벤트에 hasNew=false를 넣지 않는다. 늦은 확인 이벤트가 더 새로운 상대방 메시지의 New를 지우지 않게 확인 위치의 max만 병합한다.
Pub/Sub 중복·순서 역전·유실은 가능하며, 15초 State 재조회와 재연결·창 열기·포커스 복귀 때의 재조회로 최종 상태를 맞춘다.

## 재사용 모듈 적용

[#117 복구 모듈](group-chat-recovery.md)은 기본 HTTP 어댑터의 `state`/`confirm`을 사용해 상태 조회와 확인 요청을 연결했다.
`read-state.mjs`의 GroupChatReadState가 상태 응답·개인 이벤트·수신 메시지를 그룹별로 병합한다. 커스텀 어댑터도 두 메서드를 제공해야 이 동작을 사용할 수 있다.

- snapshot.readState.hasNew는 초기 State를 받기 전 null, 이후 boolean이다. 초기 과거 내역만으로 New를 먼저 표시하지 않는다.
- 상태 응답/이벤트의 확인 위치와 관측한 상대방 최대 순서를 각각 max로 합친다. 오래된 hasNew 값으로 덮어쓰지 않는다.
- 본인 메시지는 latestSequence만 갱신하고 latestOtherSequence를 올리지 않는다.
- 다른 그룹 이벤트는 해당 인스턴스에 적용하지 않는다.
- 새로고침/그룹 복귀는 서버 State를 다시 조회한다. 멤버십 재가입/계정 변경은 새 인스턴스로 이전 세대를 분리한다.

```js
function onChatOpen() { recovery.setOpen(true); }
function onChatCollapse() { recovery.setOpen(false); }

// React effect 등 채팅 화면 상태가 실제 반영된 뒤 호출한다.
// 스크롤 위치와 관계없이 열린 화면에 수신 상태를 반영한 메시지 목록 기준이다.
function afterChatRender(renderedMessages, isChatOpen) {
  if (!isChatOpen) return;
  const position = renderedMessages.at(-1)?.sequence ?? '0';
  void recovery.markRendered(position).catch(showChatError);
}
```

markRendered는 이 인스턴스가 같은 그룹에서 받은 메시지 순서 또는 0만 허용한다. 서버 State의 최신 head만 알고 있고 메시지를 받지 않은 위치는 거부한다.
닫힌 창은 PUT을 보내지 않는다. 열린 동안 여러 렌더 콜백은 하나의 확인 요청 뒤에 최대 위치로 합치며, 도중 창이 닫히면 후속 요청을 중단한다.
이미 전송한 확인 요청은 창을 닫아도 서버에서 완료될 수 있다. 이 요청은 열려 있을 때 이미 반영했던 위치를 대상으로 한다.
일시 실패는 New를 강제로 지우지 않고 다음 동기화에서 같은 렌더 위치를 재시도한다. 400 위치 오류는 새 유효 위치를 반영할 때까지 해당 자동 확인을 멈춘다.
401은 기존 인증 갱신 흐름, 403/404는 채팅 종료로 연결한다. 이전 연결의 늦은 상태/확인 응답은 새 세대에 적용하지 않는다.

실제 프론트 화면·FAB·렌더 effect 적용은 #119에서 구현했다. [QA 결과](group-chat-qa.md)를 참조한다. 이 작업은 서버·재사용 모듈·연동 계약과 자동 검증을 제공한다.

## 배포

#113/#116 SQL 이후 [#118 SQL](../scripts/sql/118-group-chat-read-state.sql)을 앱 배포 전에 적용한다. 기존 확인 위치와 대기 이벤트는 보존한다.
정식 #116 스키마의 channel VARCHAR(32)는 그대로 사용한다. 이전 Hibernate가 만든 native ENUM인 경우에만 VARCHAR(32)로 바꿔 새 READ_STATE 값을 허용한다.
JPA 매핑도 문자열로 고정했다. SQL은 반복 적용 가능하며 새 테이블/읽음 위치 컬럼을 추가하지 않는다.
READ_STATE 값을 모르는 구버전 outbox 작업자를 종료하고 새 값을 처리할 수 있는 버전으로 전체 서버를 교체한 뒤 새 API를 노출한다.
운영/개발 DB에 이 작업에서 SQL을 직접 적용하지 않았다.

## 검증

```sh
# Java 21 + Node 18+, loopback 전용 MySQL/Redis에서만 활성화
ISSUE118_MYSQL_URL='jdbc:mysql://127.0.0.1:33413/issue118_verify?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul' \
ISSUE118_SCHEMA_URL='jdbc:mysql://127.0.0.1:33413/issue118_schema?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul' \
ISSUE116_REDIS_PORT=33616 \
./gradlew test --tests '*GroupChatStateMysqlTest' --tests '*GroupChatReadStateMigrationTest' --tests '*ChatRealtimeTransportTest' verifyGroupChatRecovery
```

전용 root/빈 암호 DB에서만 create-drop 테스트를 실행한다. 실제 MySQL로 본인 발신 제외, 유효 위치·0·역순·동시 요청, 롤백·outbox 재시도, 그룹 왕복·세션 이탈·가입/재가입·라운지 재입장, 오래된 RR/JPA 스냅샷, 2^53 초과 문자열과 권한/오류를 검증한다.
실제 Redis/독립된 두 WebSocket 서버에서 본인의 두 탭 확인 이벤트와 그룹 채널 비노출을 검증한다. native ENUM 변환·반복 SQL·기존 이벤트 보존·JPA 스키마도 검증한다.
모듈 테스트는 늦은 상태/이벤트, 동시 렌더 확인·닫힘·세대 교체·유실 후 State 복구와 기존 #117 동작을 함께 확인한다.
