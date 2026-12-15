# 그룹 채팅 실시간 전달 (#116)

[전체 계약](group-chat-contract.md)의 메시지·발신자 정보 갱신·접근 종료·구독 READY를 구현했다.
#118의 [상태·확인 API와 개인 이벤트](group-chat-read-state.md)도 연결했다. #117의 [재연결·주기적 복구 모듈과 적용 계약](group-chat-recovery.md)을 제공하며 실제 화면 적용은 #119의 범위다.

## 전송과 트랜잭션

`POST /api/groups/{groupId}/chat/messages`의 최초 저장(created=true) 때 메시지와 outbox 행을 **동일 DB 트랜잭션**에 저장한다.
같은 clientMessageId의 재시도는 기존 메시지를 반환하고 이벤트를 추가하지 않는다. 롤백한 메시지나 아직 커밋하지 않은 메시지는 발행하지 않는다.
HTTP 응답은 Redis 성공을 기다리지 않는다. Redis 장애가 발생해도 이미 저장한 메시지와 성공 응답을 되돌리지 않는다.

outbox의 메시지 이벤트에는 groupId/messageId만 저장한다. 본문·닉네임·프로필을 복제하지 않으며 발행 시 DB에서 확정 메시지와 최신 발신자 표시를 조합한다.
따라서 ID·sequence·clientMessageId·content·sentAt은 HTTP 응답과 같고, 발행 전 프로필이 변경되면 sender는 최신 값일 수 있다.
계정 탈퇴자는 ‘탈퇴한 사용자’, null 이미지·역할로 전달한다. 삭제된 그룹의 대기 메시지는 전송 없이 큐에서 제거한다.

전용 단일 스케줄러 `chatOutboxTaskScheduler`가 기본 250ms마다 최대 20건을 처리한다(`chat.outbox.poll-delay-ms`).
다중 서버에서는 MySQL `FOR UPDATE SKIP LOCKED`로 작업을 나눈다. 성공한 행은 삭제하고, 실패한 행은 1/2/4/8/16/32/60초(이후 60초) 간격으로 재시도한다.
오류는 행 ID·채널·시도 횟수·예외 클래스만 기록하며 payload/본문/토큰/예외 상세 문구를 로그에 남기지 않는다.
재시도 상한 횟수로 폐기하지 않는다. 장애 장기화 시 아래 SQL로 대기 건수와 지연을 확인한다.

```sql
SELECT channel, COUNT(*) AS pending, MIN(created_at) AS oldest, MAX(attempts) AS max_attempts
FROM group_chat_outbox GROUP BY channel;
```

발행 성공 직후 DB 커밋 전 프로세스가 종료되면 같은 이벤트가 다시 발행될 수 있다.
발행 순서도 재시도·다중 작업자 때문에 sequence와 다를 수 있다. 프론트는 메시지 id로 중복 제거하고 sequence를 64비트 정수로 비교해 정렬한다.
Redis Pub/Sub는 수신 서버가 끊긴 동안의 이벤트를 보관하지 않으며, 구독자가 0명이어도 발행 성공이다. 누락은 영속 내역의 afterSequence 조회로 복구한다.

## 구독과 이벤트

SockJS `/connect`, CONNECT `Authorization: Bearer <accessToken>`. 채팅 전송은 HTTP로만 한다.
서버의 새 typed Redis subscriber는 기존 타이머·콕·응원·집중체크 등의 subscriber와 같은 container에 별도 채널로 등록된다.

| Redis 채널 | STOMP 목적지 | type |
| --- | --- | --- |
| group-chat-message | /topic/group/{groupId}/chat | CHAT_MESSAGE_CREATED |
| group-chat-sender-invalidated | /topic/group/{groupId}/chat | CHAT_SENDERS_INVALIDATED |
| group-chat-access-revoked | /topic/user/{userId}/chat | CHAT_ACCESS_REVOKED |
| Redis 사용 안 함 | 요청한 세션/구독만 | CHAT_SUBSCRIPTION_READY |

`CHAT_MESSAGE_CREATED`의 message는 HTTP Message와 같은 스키마다. sequence는 JSON 문자열이며 sentAt은 +09:00을 보존한다.
서버 간 전송은 Redis를 거치며 동일 서버의 발신자·다른 탭에도 같은 경로로 한 번 발행한다.
다른 그룹으로 라우팅하지 않고, outbound 전송 직전 현재 그룹 권한을 다시 확인한다.

Simple Broker가 SUBSCRIBE를 처리해 실제 구독을 등록한 뒤 `CHAT_SUBSCRIPTION_READY {subscriptionId}`를 정확한 세션/구독에 직접 전송한다.
단순 SUBSCRIBE 수신·클라이언트 함수 반환·STOMP receipt를 READY로 간주하지 않는다. READY를 억제할 수 있는 클라이언트 selector는 거부한다.
세션 수신·발행 순서를 보존하며 그룹/개인 chat 구독 각각의 READY를 기다린 뒤 최초/복구 조회를 시작한다.

닉네임·프로필·대표 캐릭터 변경, 계정 탈퇴는 과거 메시지를 작성한 그룹에 `CHAT_SENDERS_INVALIDATED {groupId,userIds}`를 보낸다.
그룹 탈퇴/강퇴와 방장 위임은 해당 사용자 및 새 방장 ID를 무효화한다. 클라이언트는 기존 `/senders` API로 해당 ID를 다시 조회하고 열린 화면에 반영한다.
대표 캐릭터 변경도 갱신을 알리지만 profileUrl의 원천은 기존 User.imageUrl 계약을 유지한다.

탈퇴/강퇴·그룹 삭제·계정 탈퇴·명시적 라운지 퇴장은 같은 트랜잭션에 `CHAT_ACCESS_REVOKED {groupId,reason}` 안내를 등록한다.
각 서버는 수신 시 현재 접근을 다시 확인한다. 이미 재가입/재입장한 사용자의 지연된 안내는 폐기하고, 의존성 장애로 판단할 수 없으면 안내에 따른 승인 제거를 생략한다.
실제로 접근이 종료되었으면 해당 사용자의 모든 로컬 탭에서 해당 그룹 chat 승인만 제거하고 본인 개인 chat으로 안내한다.
이 안내에 한해 서버 내부 헤더로 계정 탈퇴/토큰 만료 후에도 본문 없는 제어 프레임을 허용한다. 다른 사용자·그룹 채팅에는 우회가 적용되지 않는다.
자동 연결 종료에 따른 라운지 presence 소멸은 별도 영속 안내를 만들지 않으며 현재 presence 권한 검사로 본문 전달을 차단한다.
안내는 최선의 전달이며 수신을 보장하지 않는다. 수신 여부와 무관하게 DB/Redis 현재 권한 검사로 본문을 차단한다.

## 배포와 검증

MySQL 8.0.16+ / 8.4에서 [#113 저장 SQL](../scripts/sql/113-group-chat-storage.sql) 이후 [#116 SQL](../scripts/sql/116-group-chat-realtime.sql)을 **애플리케이션 배포 전에** 적용한다.
새 outbox 테이블과 sender/group 조회 인덱스만 추가한다. 반복 적용할 수 있고 기존 메시지/대기 이벤트는 보존한다. 운영 DB 적용은 배포 절차에서 수행한다.

테스트는 명시한 loopback 전용 DB/Redis에서만 활성화되며 MySQL은 root/빈 암호를 사용한다.

```sh
ISSUE116_MYSQL_URL='jdbc:mysql://127.0.0.1:33413/issue116_verify?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul' \
ISSUE116_SCHEMA_URL='jdbc:mysql://127.0.0.1:33413/issue116_schema?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul' \
ISSUE116_REDIS_PORT=33616 \
./gradlew test --tests '*ChatOutboxMysqlTest' --tests '*ChatRealtimeTransportTest' --tests '*ChatRealtimeGuardTest' --tests '*ChatSocketGuardTest' --tests '*GroupChatRealtimeMigrationTest'
```

실제 MySQL의 커밋/롤백·멱등 요청·Redis 실패 후 재시도·동시 작업자 SKIP LOCKED·발신자 최신 정보와 계정 탈퇴 표시·SQL 반복 적용/JPA 검증을 실행한다.
실제 Redis와 독립적인 두 Tomcat/WebSocket 서버로 발신자 다중 탭·같은 그룹 상대방·다른 그룹 차단·READY·정보 무효화·지연된 탈퇴 안내 무시·권한 회수·계정 탈퇴 안내·콕/집중체크/응원 공존을 확인한다.
프로필 변경·그룹 탈퇴 서비스의 기존 테스트와 타이머 관련 회귀 테스트도 전체 domain/global 테스트에 포함한다.
