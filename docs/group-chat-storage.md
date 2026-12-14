# 그룹 채팅 저장 모델 (#113)

[연동 계약](group-chat-contract.md)의 저장 계층이다. 새 HTTP/STOMP 경로는 아직 연결하지 않았다.
그룹 채팅은 `domain/chat`의 새 모델을 사용한다. 기존 `global/websocket`의 방·참여자·메시지·읽음 모델과 테이블은 변경하지 않는다.
운영 DB를 조회하거나 기존 데이터가 없다고 가정하지 않았다. 기존 데이터 존재 여부와 관계없이 별도 테이블을 추가하는 방식을 선택했다.

## 데이터와 인덱스

| 테이블 | 데이터 | 제약/인덱스 |
| --- | --- | --- |
| `group_chat_sequence` | 그룹 UUID, 마지막 확정 순서 | 그룹 PK |
| `group_chat_message` | 메시지 UUID, 그룹/발신자/클라이언트 요청 UUID, 순서, 원문, 전송/감사 시각 | `(group_id, sequence_number)` UNIQUE, `(group_id, sender_id, client_message_id)` UNIQUE, `(group_id, sender_id, sequence_number)` INDEX |
| `group_chat_read_state` | UUID, 그룹/사용자 UUID, 마지막 확인 순서, 감사 시각 | `(group_id, user_id)` UNIQUE |

메시지 본문은 `VARCHAR(2000) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin`. 2,000개 보충 평면 이모지(최대 8,000바이트)도 저장한다.
Java의 UTF-16 길이로 제한하지 않고 코드 포인트 수·공백만 있는 내용·잘못된 서로게이트를 검사한다. 유효 원문은 trim/정규화하지 않는다.

그룹/발신자 ID는 관계 엔티티 대신 `BINARY(16)` 스칼라 값이다. 멤버십 제거로 메시지를 cascade 삭제하지 않고, 현재의 물리 그룹 삭제를 FK가 차단하지 않는다.
그룹 삭제 후 데이터도 남으며 접근은 #114에서 차단한다. 별도 보관·파기 정책을 구현한 것은 아니다. 이후 데이터 정리는 메시지/순서/확인 상태의 수명을 함께 고려해야 한다.
일반 회원 탈퇴는 기존 soft-delete 모델을 따른다. 사용자 행이 없는 경우에도 발신자 조회는 익명 tombstone으로 반환한다.

## 원자적 저장과 순서

`GroupChatStorageService.append`는 현재 그룹 행을 `PESSIMISTIC_WRITE`로 잠근 뒤 중복 요청 확인 → 카운터 증가 → 메시지 저장을 한 트랜잭션에서 수행한다.
그룹 행은 첫 메시지 전에도 존재하므로 카운터의 최초 생성 경합도 직렬화한다. 잠금은 외부 트랜잭션이 있으면 그 커밋/롤백까지 유지된다.

- 같은 요청 키와 본문이면 기존 메시지와 `created=false`를 반환한다. 다른 본문이면 `IDEMPOTENCY_CONFLICT` 예외다.
- 중복 확인과 쓰기 시 카운터/확인 위치는 current read를 사용한다. 앞선 일반 조회로 영속성 컨텍스트에 값이 남아 있으면 잠금 후 refresh한다.
- 뒤의 전송은 앞의 전송 커밋/롤백 후 진행한다. 높은 순서를 먼저 커밋해 조회 상한 아래에 늦게 끼어드는 메시지를 만들지 않는다.
- 실패 시 메시지·카운터 변경이 함께 롤백된다. 시간/UUID만으로 메시지를 정렬하지 않는다.
- `sentAt`은 주입된 Clock의 Instant를 Asia/Seoul로 변환한다. API에서 offset을 붙이는 작업은 #115에서 진행한다.
- 저장 서비스의 순서/확인 위치는 내부 long 값이다. #115의 외부 DTO는 연동 계약대로 10진 문자열로 변환하며 내부 레코드를 HTTP에 직접 노출하지 않는다.

읽기 전용 `page`는 한 트랜잭션의 조회 스냅샷에서 head와 메시지를 읽고, 모든 모드에서 오름차순을 반환한다.
최신/이전은 limit+1개를 내림차순으로 조회한 뒤 선택 항목만 뒤집는다. 이후 복구는 `after < sequence <= snapshot`으로 고정 상한을 유지한다.
조회는 최대 100개이며 count/offset으로 전체 내역을 세지 않는다. 그룹별 순서의 유일 인덱스를 커서 탐색에 사용한다.

## 확인 위치와 생명주기 연결

- `resetReadStateOnJoin`: 일반 그룹 신규 가입/재가입 시 현재 head로 초기화한다.
- `initializeReadStateIfAbsent`: 공식라운지 최초 이용 시에만 head로 초기화한다. 라운지 퇴장·재입장으로 기존 값을 지우지 않는다.
- `advanceReadPosition`: 실제 그룹 메시지 순서 또는 0을 허용하고 max로 갱신한다. 0은 새 메시지 도착 후에도 유효한 무변경 요청이다.
- `readSnapshot`: 현재 확인 위치와 최신 상대방 순서를 비교한다. 본인 전송은 New를 만들지 않는다.

이 메서드는 내부 저장 경계이며 권한 검증을 대신하지 않는다. 새 엔드포인트를 노출하기 전에 #114/#118에서 아래 연결을 완료해야 한다.

1. 일반 그룹 생성/초대 수락/링크 가입에서 **멤버십 INSERT 전에** `resetReadStateOnJoin`을 호출하고 동일 트랜잭션으로 커밋한다. 멤버십을 먼저 INSERT한 뒤 그룹 잠금을 얻는 순서는 FK 잠금 승격 경합을 유발할 수 있다.
2. 기존 가입자가 이미 있는 그룹에서 첫 채팅 도입 시 확인 행이 없으면 0에서 시작한다. 기존 메시지 전체를 임의로 확인 처리하지 않는다. 새 가입은 반드시 위 초기화 경로를 사용한다.
3. 공식라운지의 성공한 최초 입장에만 `initializeReadStateIfAbsent`를 연결하고, 입장 실패 시 DB 변경도 롤백한다. Redis presence와 DB 트랜잭션 실패의 보상은 입장 연동 단계에서 처리한다.
4. 권한 검증과 변경을 같은 그룹 잠금 아래에서 수행해 전송과 탈퇴/강퇴를 직렬화한다. 인증/그룹 권한/소켓 연결은 #114의 범위다.
5. `StoredMessage.created=true`일 때만 #116에서 커밋 후 이벤트를 발행한다. 저장 계층은 Redis에 직접 발행하지 않는다.
6. 저장 예외 Reason을 #115의 채팅 오류 코드/HTTP 상태로 변환한다. 현재 일반 ExceptionHandler를 새 API에서 그대로 노출하지 않는다.

일반 그룹 생성·초대 수락·링크 가입 초기화와 탈퇴/삭제 잠금은 #114에서 연결했다. 라운지의 영속 확인 상태 초기화는 #118에서 Redis 입장 실패 보상과 함께 연결한다. 미완성 채팅 전송 경로는 노출하지 않는다.

## 최신 발신자 정보

`findSenders`는 요청 그룹의 메시지 발신자에 한해 현재 User와 현재 UserGroup을 일괄 left join한다.
그룹을 떠난 발신자는 최신 닉네임·이미지와 role=null, 계정 탈퇴/사용자 행 부재는 `탈퇴한 사용자`·이미지 null·role null로 반환한다.
메시지마다 사용자 조회를 반복하지 않는다. 요청당 최대 100명이며 이메일을 반환하지 않는다.

## DB 적용과 되돌리기

배포 전 대상 DB에서 [추가 마이그레이션](../scripts/sql/113-group-chat-storage.sql)을 실행한다. MySQL 8.0.16+/8.4, InnoDB 기준이다.
기존 DB 변경은 수동 SQL과 개발 환경 Hibernate ddl-auto 정책을 사용하며, 이 작업에서 새 마이그레이션 프레임워크를 도입하지 않았다.

- SQL은 테이블이 없을 때만 만들고 기존 `chat_*` 테이블/행은 변경하지 않는다. 같은 SQL의 재실행도 기존 새 채팅 행을 보존한다.
- `IF NOT EXISTS`는 잘못된 기존 스키마를 고치지 않는다. 적용 후 세 테이블의 컬럼·문자셋·유일성·인덱스를 확인한다.
- 개발의 ddl-auto=update만으로 운영 마이그레이션을 대신하지 않는다. 테스트에서는 SQL 생성 스키마에 Hibernate validate도 수행한다.
- 애플리케이션 롤백 시 새 테이블은 유지한다. 데이터가 있는 테이블을 자동 DROP하는 롤백 스크립트는 제공하지 않는다.
- 이 작업에서 운영/개발 서버 DB에 SQL을 적용하지 않았다.

## 검증

로컬 전용 MySQL을 사용한다. URL 환경변수가 loopback과 전용 DB명에 맞지 않으면 DB 테스트는 실행되지 않는다.

```sh
ISSUE113_MYSQL_URL='jdbc:mysql://127.0.0.1:33413/issue113_verify?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul' \
ISSUE113_SCHEMA_URL='jdbc:mysql://127.0.0.1:33413/issue113_schema?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul' \
./gradlew test --tests 'com.mogakjak.mogakjak.domain.chat.*'
```

테스트 계정은 전용 컨테이너의 root/빈 암호다. 기존 애플리케이션 DB에는 이 설정을 사용하지 않는다.
테스트는 동시 중복 전송, 순서와 커밋/롤백, 오래된 RR 스냅샷 및 JPA 캐시, 고정 상한 페이지, 역순 확인/0 요청, 재가입/라운지 재입장, utf8mb4 2,000 이모지, 원문 보존, 탈퇴 발신자 정보, 실제 SQL 반복 적용과 JPA 매핑을 검증한다.
