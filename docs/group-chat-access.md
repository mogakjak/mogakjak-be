# 그룹 채팅 접근 제어 (#114)

## HTTP와 내부 저장 경계

`/api/groups/{groupId}/chat/**`는 전용 인증 필터가 서명·issuer·access typ·만료·사용자 UUID와 현재 권한을 검사한다.
기존 JWT 필터의 오류 HTTP 200 및 약관 필터의 오류 상태 불일치를 새 채팅 경로에 적용하지 않는다. 다른 API의 응답 정책은 유지한다.
정상 요청의 Spring Authentication은 DB 사용자로 만든 CustomUserDetails다. 본문이나 X-User-ID로 사용자를 선택하지 않는다.
오류는 실제 HTTP 400/401/403/404/503과 `{statusCode,message,data:null,code}`를 반환한다. DB/Redis 오류로 권한을 확인하지 못하면 허용하지 않는다.

#115의 컨트롤러는 `AuthorizedGroupChatService`를 호출한다. 이 서비스는 Principal에서 사용자 ID를 추출하고 그룹 잠금 아래에서 현재 계정·약관·멤버십/라운지 입장 상태를 검증한 뒤 저장 계층을 호출한다.
발신자 ID나 확인 상태의 사용자 ID를 클라이언트가 전달하는 인터페이스는 제공하지 않는다. 실제 HTTP 메시지/내역 DTO와 컨트롤러는 #115에서 추가한다.

일반 그룹은 UserGroup 소속이 기준이며 타이머/참여 상태와 무관하다. 공식라운지는 일반 그룹 소속 행이 있더라도 Redis presence가 없으면 거부한다.
가입/재가입 초기화는 일반 그룹 생성·초대 수락·링크 가입에서 멤버십 INSERT 전에 같은 트랜잭션으로 실행한다. 라운지의 영속 확인 위치 연동은 #118에서 진행한다.
탈퇴·강퇴·그룹 삭제·라운지 입퇴장은 같은 그룹 행 잠금을 사용해 승인된 저장 요청과 직렬화한다. 계정 확인의 locking read는 계정 삭제와도 직렬화한다.

## 소켓 인증과 채널 격리

- 기존 SockJS `/connect` 유지. CONNECT Authorization 헤더 우선, 없을 때 기존 핸드셰이크 쿠키 토큰 fallback을 지원한다. 헤더가 잘못됐다고 쿠키로 재인증하지 않는다.
- refresh token, 잘못된 issuer, 만료/만료 시각 누락, 비정상 UUID, 위조 서명은 거부한다.
- 서버가 만든 ChatSocketPrincipal(UUID, 만료 시각)을 원본 STOMP accessor에 설정한다. 인증 후 토큰 원문은 CONNECT 헤더/세션 속성에서 제거한다.
- 세션별 승인된 subscription ID와 정확한 destination을 기록한다. 중복 ID·와일드카드·알 수 없는 경로·다른 사용자의 개인 채널은 거부한다.
- `/topic/group/{groupId}/{chat,member-status,timer,notification}`는 현재 그룹 접근 권한을 검증한다.
- `/topic/user/{userId}/{chat,focus-notification,timer-completion,poke,cheer,invitation,invitation-response}`는 본인만 구독한다. chat은 약관까지 확인한다.
- 기존 `/topic/lounge/presence`, `/topic/mates/active-status`는 인증된 계정의 공용 상태 구독으로 유지한다.
- 클라이언트의 STOMP SEND는 허용하지 않는다. 새 채팅 전송은 #115의 REST만 사용한다. `/topic/**` 직접 발행과 `/publish/{roomId}` 레거시 전송을 함께 차단한다.
- 클라이언트가 서버 전용 MESSAGE/CONNECTED/ERROR 프레임이나 지원하지 않는 명령을 보내는 경우도 거부한다. CONNECT/STOMP, SUBSCRIBE, UNSUBSCRIBE, DISCONNECT와 heartbeat만 허용한다.
- 레거시 `/chat/**` HTTP와 `/topic/{roomId}` 구독도 차단한다. 3.05에서 제외한 별도 방·1:1 채팅 경로를 새 그룹 채팅의 우회 경로로 사용하지 않는다. 현재 프론트에서 해당 경로 사용은 발견하지 못했다.

## 기존 구독의 접근 종료

`ChatOutboundGuard`는 enqueue 시와 실제 전송 핸들러 실행 직전에 다시 검사한다. 큐에 들어간 뒤 탈퇴/강퇴/라운지 퇴장/그룹 삭제/계정 삭제/토큰 만료가 발생한 메시지도 두 번째 검사에서 차단한다.
활성 스트림의 토큰 만료 검사는 새 chat 채널에 적용한다. 기존 타이머·알림 채널의 연결 수명 동작은 유지하면서 본인·현재 계정·그룹 권한은 계속 검사한다. 모든 새 CONNECT는 만료되지 않은 access 토큰이 필요하다.
권한 조회는 별도의 READ COMMITTED 트랜잭션을 사용해 호출자나 워커의 이전 RR 스냅샷을 재사용하지 않는다. 특정 서버의 로컬 무효화 이벤트 수신 여부에 의존하지 않으므로 다른 서버의 기존 연결에도 적용된다.
인가 실패 시 해당 구독의 승인 정보를 제거해 추가 payload를 내보내지 않는다. DB/Redis 일시 장애에서는 payload만 차단하고 승인 정보를 유지해 이후 복구를 허용한다.
연결 전체를 닫지 않으므로 여전히 권한이 있는 다른 개인/그룹 구독을 유지한다. 실제 전송을 이미 시작한 프레임은 회수하지 않으며 클라이언트의 unsubscribe에 접근 차단을 맡기지 않는다.
UNSUBSCRIBE와 DISCONNECT 및 전송 종료 이벤트에서 세션 정보를 정리한다. 중복 DISCONNECT가 presence 세션 수를 여러 번 줄이지 않도록 기존 연결 리스너도 보완했다.

새 연결·재구독은 항상 새 인증과 현재 권한 검사를 거친다. 만료/잘못된 구독의 STOMP ERROR는 연결 종료로 이어질 수 있으므로 프론트는 토큰 갱신 후 재연결한다.
구독 READY, Redis 채팅 이벤트 발행 및 접근 종료 안내는 [#116](group-chat-realtime.md)에서 연결했다. 접근 종료 안내에 한해 본인 개인 chat으로 서버 제어 프레임을 허용하며, 그룹 본문은 기존 현재 권한 검사를 유지한다.

## 검증

- JWT access/refresh·서명·issuer·만료 경계·UUID, 개인 채널 위조·와일드카드·SEND 직접 발행·중복 구독·큐 대기 중 권한 변경·장애 복구를 검증한다.
- 실제 로컬 WebSocket 전송으로 정상 수신, 그룹 권한 종료 후 수신 차단, 개인 알림 유지, 타인 개인 구독 거부를 검증한다.
- 운영 SecurityConfig와 동일한 필터 체인에서 정상 인증 사용자와 실제 401/403/404/503 상태, 기존 공용 HTTP 경로 유지를 검증한다.
- 실제 MySQL 전용 DB에서 멤버십·soft-delete·라운지 presence 판단, 이전 RR 호출자의 권한 갱신, 저장과 탈퇴의 잠금 경합을 검증한다.

```sh
ISSUE114_MYSQL_URL='jdbc:mysql://127.0.0.1:33413/issue114_verify?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul' \
./gradlew test --tests 'com.mogakjak.mogakjak.domain.chat.security.*'
```

MySQL 테스트는 loopback의 issue114_verify 전용 DB에서만 활성화된다. 테스트 계정은 전용 컨테이너 root/빈 암호다. 운영/개발 DB에는 적용하지 않는다.
