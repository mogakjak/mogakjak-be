# 전송 재시도·재연결 누락 복구 (#117)

서버는 #115의 `GET /messages?afterSequence=...&snapshotSequence=...`와 멱등 POST, #116의 구독 READY 및 확정 이벤트를 사용한다.
#117은 이 서버 동작을 실제 MySQL에서 검증하고, 프론트가 적용할 수 있는 ESM 복구 모듈·HTTP/STOMP 어댑터·타입 선언을 제공한다.
채팅 화면에 이 모듈을 적용한 #119 연동과 [QA 결과](group-chat-qa.md)를 함께 참조한다. 기존 프론트 저장소의 화면/인증 코드는 이 PR에서 변경하지 않는다.
#118에서 [New/확인 상태 API·개인 이벤트와 렌더 후 확인 연동](group-chat-read-state.md)을 연결했다. 모듈은 렌더 콜백 없이 확인 위치를 임의로 전진시키지 않는다.

## 파일과 적용 경계

- [recovery.mjs](../clients/group-chat/recovery.mjs): 그룹별 복구·병합·재전송·미리보기 상태.
- [http-transport.mjs](../clients/group-chat/http-transport.mjs): 실제 fetch 기반 API 호출, Bearer 인증, timeout/취소 및 오류 분류.
- [stomp-bindings.mjs](../clients/group-chat/stomp-bindings.mjs): 기존 STOMP Client에 두 chat 구독과 브라우저 복귀 트리거를 연결.
- [read-state.mjs](../clients/group-chat/read-state.mjs): New/확인 위치의 최대값 병합과 수신 위치 검증.
- [protocol.mjs](../clients/group-chat/protocol.mjs): 공통 순서·메시지 형식 검증.
- 같은 이름의 `.d.mts`: TypeScript 연동 타입. 프론트 적용 시 위 다섯 런타임 모듈과 선언을 함께 가져온다. 테스트/fixture 검증 스크립트는 런타임에 포함하지 않는다.

프레임워크·새 npm 패키지 없이 동작하며 BigInt, fetch, AbortController, structuredClone을 사용한다. 테스트 실행 환경은 Node 18+다.
사용자별·그룹별로 인스턴스를 만들고 그룹 이동/탈퇴/계정 변경 시 정리한다. 메시지·초안·토큰을 localStorage에 쓰거나 로그에 출력하지 않는다.
전송 초안/실패 항목은 메모리에 유지하므로 실제 페이지 새로고침을 넘는 초안 보존은 별도 제품 정책/프론트 작업이다.

## 접속·복구 순서

1. 기존 인증 흐름에서 유효한 access token을 준비하고 STOMP CONNECT에 `Authorization: Bearer ...`를 넣는다. 서버가 계정과 구독 권한을 재검증한다.
2. 인증된 `onConnect`에서 `bindChatSubscriptions(client, recovery)`를 호출한다. 재연결마다 새로운 구독 ID와 세대를 만들고 이전 HTTP 요청을 취소한다.
3. 그룹 `/topic/group/{groupId}/chat`, 본인 `/topic/user/{userId}/chat`의 정확한 READY를 모두 기다린다. 단순 subscribe 반환으로 조회를 시작하지 않는다. 10초 timeout이면 offline/오류를 알리고 앱 연결 관리자가 제한된 재접속을 결정한다.
4. 최초에는 최신 50개를 가져와 최초 표시 범위를 만든다. 그 응답의 snapshot 이후를 **즉시 after 조회**해 초기 조회 사이의 공백을 채운다. 이전 50개보다 오래된 대화는 별도 before 조회 화면의 범위다.
5. 재연결에는 마지막 **복구 완료** 위치부터 after 조회한다. 첫 페이지의 snapshot을 후속 모든 페이지에 고정하고 최대 100개씩 hasMore=false까지 소진한다.
6. 페이지 중간에 실패하면 완료 위치는 이전 값으로 유지한다. 이미 받은 항목은 캐시에서 ID로 합치며 재시도 시 같은 페이지를 받아도 중복되지 않는다.
7. 복구 중 상한보다 높은 실시간 메시지가 오면 다음 회차를 예약한다. 연결 중에도 15초마다 after 조회하고, 포커스/온라인 복귀·탭이 다시 보일 때 즉시 동기화한다. 채팅창을 여는 UI에서도 `recovery.sync()`를 호출한다.

한 인스턴스에는 복구 요청이 하나만 실행된다. 중복 트리거는 한 번의 후속 회차로 합친다. 그룹 화면을 떠날 때 타이머·이벤트 리스너·chat 구독을 정리한다.
각 응답/콜백은 연결 세대를 확인한다. 취소를 무시하고 늦게 돌아온 이전 HTTP 응답, 이전 구독의 정상/잘못된 프레임, 이전 binding의 disconnect는 새 연결을 바꾸지 않는다.
커서가 전진하지 않거나 고정 snapshot이 바뀌는 비정상 응답은 프로토콜 오류로 중단하며 반복 조회하지 않는다.

## 순서와 미리보기

`completedSequence`는 hasMore=false까지 조회한 상한이다. `highestObservedSequence`는 현재까지 관측한 최대 순서다.
예를 들어 완료 위치 43에서 실시간 45를 먼저 받아도 `afterSequence=43`으로 조회해 44를 복구한다. 두 값을 서로 대신 쓰지 않는다.
모든 순서는 64비트 범위의 10진 **문자열**로 전송하고 BigInt로 비교한다. Number/parseInt로 변환하지 않는다.
HTTP 응답·내역·소켓 echo는 id로 합치고 sequence로 정렬한다. 같은 ID에 다른 확정 본문/순서가 오면 프로토콜 오류로 처리한다.

새로 받은 상대방 실시간 메시지가 현재 관측 순서보다 높을 때만 미리보기를 바꾼다. 본인 메시지·중복·과거 이벤트·조회 복구 항목은 미리보기/타이머를 갱신하지 않는다.
미리보기의 expiresAt은 최초 수신 시각+30초이며, 중복·연결 교체·복구 때문에 연장되지 않는다. 연결이 끊겨도 원래 기한에 사라진다.
발신자 캐시는 내역 응답과 분리한다. 정보 무효화/15초 동기화/복귀 시 로드된 ID를 최대 100명씩 재조회하고, 무효화 도중 받은 오래된 응답을 버리고 재조회한다.
오래된 내역이나 중복 이벤트가 최신 닉네임·프로필·방장 캐시를 덮어쓰지 않는다.

## 전송·실패·재전송

`createRequest(content)`는 UUID를 한 번 만들고 원문을 유지한다. `transmit(id)`의 자동 재시도와 수동 재전송에 같은 ID/본문을 사용한다.
같은 ID로 내용을 바꾸면 로컬에서도 409를 알린다. 서버 충돌을 새 UUID 자동 생성으로 숨기지 않는다. 입력을 수정한 별도 새 메시지는 사용자의 새 전송 동작으로 만든다.
HTTP 성공 응답을 잃었거나 소켓 echo가 먼저 와도 동일 요청 ID로 기존 확정 메시지를 확인한다. 서버 최초 응답은 201, 재시도는 200이다.

| 상황 | 동작 |
| --- | --- |
| 네트워크/timeout, HTTP 500/502/503/504 | 같은 ID/본문으로 최대 총 3회. 재시도 사이 기본 500/1000ms에 0.5~1.5배 jitter. 이후 실패 초안 유지·수동 재전송 가능 |
| 400 입력 오류, 409 요청 충돌 | 해당 전송 자동 반복 중단. 수신·주기적 복구는 유지. 입력/충돌을 해결한 후 별도 명시적 동작 |
| 401 | auth-required, 진행 요청·주기 동기화 중단. 앱의 기존 인증 갱신 성공 → 새 CONNECT/구독 READY → 복구 → 원래 ID 수동 재전송 |
| 403/404 또는 접근 종료 이벤트 | 해당 그룹 채팅 종료, 로드된 대화 캐시 제거, 그룹 chat 구독 해제. 실패 초안은 메모리에 유지 |
| 복구 요청의 400/프로토콜 오류 | blocked 상태로 중단하고 요청/세대를 확인. 잘못된 커서를 0으로 바꿔 자동 성공 처리하지 않음 |
| STOMP ERROR/연결 실패 | 앱 연결 관리자가 chat binding을 정리하고 인증/현재 권한을 확인. 토큰 갱신 없이 무한 재접속하지 않음 |

HTTP 어댑터는 각 시도마다 최신 token 공급 함수를 호출한다. 기본 10초 제한은 token 공급 대기·fetch·응답 본문 읽기에 적용된다.
그룹/연결 취소는 AbortError로 구분해 새 요청을 만들지 않는다. 서버 오류의 자유 형식 message, 토큰, 전송 본문을 오류 로그에 담지 않는다.
재가입 시에는 이전 그룹 데이터/확인 상태 세대를 이어 쓰지 않고 새 인스턴스를 만든다. 명시적으로 재전송할 기존 실패 요청이 있으면 보존한 ID/본문을 그대로 전달한다.

## 프론트 적용 예제

기존 STOMP Client의 CONNECT 헤더·인증 갱신·전체 연결 수명은 앱에서 관리한다. 아래 binding은 두 chat 구독만 관리하므로 다른 타이머·응원 등의 연결과 함께 사용할 수 있다.

```js
import { GroupChatRecovery } from './recovery.mjs';
import { createChatHttpTransport } from './http-transport.mjs';
import { bindChatSubscriptions, bindChatRecoveryTriggers } from './stomp-bindings.mjs';

let binding;
const recovery = new GroupChatRecovery({
  groupId,
  userId,
  transport: createChatHttpTransport({ groupId, getAccessToken }),
  onChange: renderChatState,
  onError: showChatError,
  onAuthRequired: () => {
    binding?.unsubscribe();
    requestExistingAuthRefresh(); // 성공 후 앱이 CONNECT를 다시 수행
  },
  onAccessEnded: () => binding?.unsubscribe(),
  onControl: handleOtherChatControl, // 확인 상태는 모듈 내부에서 병합
});
const stopTriggers = bindChatRecoveryTriggers(recovery, { window, document });

// 기존 Client의 매번 인증된 onConnect에서 호출
function onAuthenticatedConnect(client) {
  binding?.disconnect();
  binding = bindChatSubscriptions(client, recovery);
}
function onSocketClose() { binding?.disconnect(); }
function onStompError() {
  binding?.disconnect();
  requestAuthAndMembershipCheckBeforeReconnect();
}
async function sendText(text) {
  const requestId = recovery.createRequest(text); // 실패 UI에 이 ID를 유지
  await recovery.transmit(requestId);
}
async function retryFailedMessage(requestId) { await recovery.transmit(requestId); }
function onChatWindowOpen() { void recovery.sync().catch(showChatError); }
function unmountGroup() {
  stopTriggers();
  binding?.unsubscribe();
  recovery.close();
}
```

예제의 render/auth/error 함수는 앱의 기존 UI/인증 흐름에 연결한다. `onChange` 등 소비자 콜백은 예외를 던지지 않도록 한다.
READY timeout/연결 종료 시 실제 구독 정리와 제한된 재연결을 앱에서 처리한다. 모듈은 토큰을 갱신하거나 전역 Client를 deactivate하지 않는다.
복구 상태 인스턴스와 binding을 컴포넌트 재렌더마다 재생성하지 않는다. Strict Mode 정리/재마운트에서는 정리한 객체 대신 새 인스턴스를 사용한다.

## 검증

```sh
# Node 18+: 실제 loopback HTTP 응답 유실을 포함한 복구/어댑터 검사
./gradlew verifyGroupChatRecovery

# Java 21 + Node 18+, loopback 전용 MySQL DB에서만 활성화
ISSUE117_MYSQL_URL='jdbc:mysql://127.0.0.1:33413/issue117_verify?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul' \
./gradlew test --tests '*GroupChatRecoveryMysqlTest'
```

MySQL 테스트는 root/빈 암호를 사용하는 전용 issue117_verify DB에만 create-drop을 허용한다.
실제 HTTP 필터·컨트롤러·저장 계층에서 응답 유실 재전송 한 건 저장/이벤트, 236개 고정 상한 다중 페이지와 237번째 동시 메시지, 페이지별 소속·계정 재검증을 확인한다.
또한 실제 컨트롤러 JSON 응답들을 Node 복구 모듈에 넣어 237개 메시지가 정확히 한 번씩 정렬·복구되는지 교차 검증한다. fixture는 임시 파일로 전달하고 삭제한다.
모듈 테스트는 초기 경쟁·순서 역전·중복·중간 페이지 실패·취소/세대·HTTP 유실·재시도·인증/권한 오류·발신자 캐시·30초 만료·15초 복구를 검증한다.
#116의 실제 Redis/독립된 두 WebSocket 서버 검증도 전체 회귀에 포함한다. 실제 채팅 화면의 렌더링/사용자 동작 검증은 #119에서 수행한다.
추가 DB 마이그레이션은 없다. 배포 시 #116의 outbox SQL 적용 조건은 그대로 필요하다.
