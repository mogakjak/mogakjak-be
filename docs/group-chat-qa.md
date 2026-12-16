# 그룹 채팅 프론트 연동·장애 통합 QA (#119)

2026-12-16, 로컬 전용 MySQL 8.4(33413)·Redis 7.4(33616), Java 21, Node 18+, Chrome에서 검증한다. 백엔드와 프론트 두 PR이 함께 필요하다. 추가 스키마 변경은 없다.

## 구현과 발견된 결함

- 일반 그룹·입장 중 공식 라운지에 실제 프론트 채팅 FAB, New, 창, 내역·재전송·오류 UI를 연결했다. 기존 타이머/알림 Client는 별도로 유지한다.
- 실제 Chrome에서 복구 엔진의 native `clearTimeout`을 객체 메서드로 호출하면 `Illegal invocation`이 발생했다. globalThis 호출 wrapper로 수정하고 receiver 검증 회귀 테스트를 추가했다.
- 이전 내역은 최초 응답의 명시적 `nextBeforeSequence`를 보관한다. 늦게 수신한 오래된 이벤트가 다음 커서를 바꾸거나 조회 공백을 만들지 않는다. 중복 요청을 합치고 페이지 검증 후 병합한다.
- 내역 prepend 시 보이는 메시지 기준 스크롤 위치를 유지한다. 입력 검증·전송 사이 연결이 바뀌어도 초안을 지우지 않는다. 재전송은 원래 요청 ID와 원문을 유지한다.
- 실패 요청에 서버 UUID `X-Chat-Request-Id`를 부여한다. 실패 로그는 ID·메서드·상태·예외 클래스만 남긴다. 채팅 예외의 message/cause, 토큰, 쿼리, 본문을 기록하지 않는 회귀 검사를 추가했다. outbox는 기존 메타데이터 중심 재시도/실패 기록을 유지한다.
- 프론트에서 발견한 기존 프로덕션 의존성 취약점은 Next 15.5.31 및 호환 패치로 정리했다. 같은 PostCSS 8 메이저의 override를 적용하고 실제 Next 빌드를 검증한다.

## 검증 범위

| 항목 | 검증 |
| --- | --- |
| 동시 전송 순서·중복 | 브라우저 8개 동시 HTTP 전송, 서로 다른 서버에서 순서/ID 비교 + 기존 MySQL 저장 동시성 |
| 저장 후 응답 유실 | 실제 POST 저장 뒤 응답만 유실, 같은 ID/본문 재전송 및 두 서버 화면의 단일 메시지 |
| 초기·이전 내역·재연결 | 205개 이전 대화와 독립 before 커서, scroll anchor; 엔진의 최초 경쟁·늦은 이벤트·다중 페이지 고정 상한·중간 실패 회귀 |
| 실시간 이벤트 누락 | outbox 전달 일시 중단 후 실제 15초 HTTP 복구; 기존 두 서버 Redis/중복·역순/권한 검사 회귀 |
| 권한 회수 | 브라우저 강퇴·그룹 삭제·라운지 퇴장·본인 계정 탈퇴 종료; 기존 lifecycle/실시간 suite의 기존 구독 차단 |
| 읽음 동시성 | 기존 MySQL suite의 역순 확인 max 갱신·새 도착 경쟁; 실제 브라우저 다중 탭 New 해제/후속 New |
| 그룹 이동·새로고침 | 브라우저 그룹 왕복·reload 후 New 유지, 창을 열면 같은 사용자의 다른 탭에 반영 |
| 발신자 표시 | 실제 프로필 변경·방장 이전·그룹 탈퇴·계정 탈퇴 이벤트 후 화면 변경, 기본 이미지/왕관 없음 |
| 입력·시간·가독성 | 실제 2,000개 emoji 전송, 공백/줄바꿈 원문, IME, KST 자정, 데스크톱/390px 모바일; 단위 검사 malformed surrogate/2,001 경계 |
| 기존 기능 | 채팅 차단 후에도 별도 Client의 실제 Redis 콕 수신; 타이머·응원·집중체크 기존 서비스/권한/레거시 STOMP 회귀 suite |
| 안전한 장애 기록 | 요청 ID/로그 검증, 실제 전달 중단과 복구, 기존 outbox 장애/rollback/재시도 검사 |

브라우저 fixture는 실제 컨트롤러·필터·저장소·정책·outbox·Redis·SockJS 서버 두 개와 실제 프론트 컴포넌트/훅/엔진을 사용한다. 공식 라운지 입장 여부만 mock 판정 집합으로 제어하며, 테스트 JWT를 브라우저 메모리에 주입한다. Next 운영 쿠키 갱신, 기존 모든 전체 화면 UI의 종합 E2E를 통과했다는 의미는 아니다. 서비스 회귀와 채팅 브라우저 검증을 구분한다.

## 재현

전용 `issue113_verify`부터 `issue119_verify` 및 schema DB가 필요하다. 데이터베이스 환경변수를 생략하면 해당 통합 검사는 건너뛰므로 실제 실행 결과의 skip 수를 확인한다. root/빈 암호의 로컬 테스트 DB에서만 create-drop을 허용한다.

```sh
# Java 21 + Node 18+, Playwright/Chrome을 설치한 프론트 작업 트리
ISSUE119_MYSQL_URL='jdbc:mysql://127.0.0.1:33413/issue119_verify?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul' \
ISSUE119_FRONTEND_DIR=/absolute/path/to/mogakjak-fe \
ISSUE116_REDIS_PORT=33616 \
./gradlew test --tests '*GroupChatBrowserIntegrationTest' --console=plain

./gradlew verifyGroupChatRecovery bootJar --console=plain
# 전체 Java 회귀: #113~#119 MySQL 및 #113/#116/#118 schema 환경변수와 위 Redis/프론트 경로를 제공
./gradlew test --tests 'com.mogakjak.mogakjak.domain.*' --tests 'com.mogakjak.mogakjak.global.*' --console=plain
```

프론트는 `npm ci --ignore-scripts`, `npx tsc --noEmit`, 변경 파일 ESLint, `npm test -- --runInBand`, `npm run build`, `npm audit --omit=dev`로 확인한다. 테스트 생성물 `.chat-e2e`와 trace는 커밋하지 않는다. 화면 증거는 프론트 `docs/images/group-chat-*`를 참조한다.

## 결과와 출시 조건

최종 실행 수치는 PR 검증란과 아래 최종 실행 결과에 기록한다. Figma 원본 접근이 없어 최종 디자인 일치 여부는 미확인이다. 개발된 화면과 자동 검증의 기능 결과를 디자인 승인으로 간주하지 않는다.

1. 백엔드·프론트 PR을 모두 반영한다. #119는 두 PR 머지 후 종료한다.
2. 기존 #113/#116/#118 SQL을 앱 배포 전에 적용하고 READ_STATE 이벤트를 처리하는 최신 worker 버전을 함께 운영한다. 운영 DB에는 이번 검증에서 접속하거나 SQL을 실행하지 않았다.
3. 배포 환경의 실제 로그인/토큰 갱신, 그룹·공식 라운지 입퇴장과 기존 타이머/알림 전체 화면 smoke test를 진행한다.
4. Figma 디자인 담당자와 창 크기·장문·입력창·빈 상태·오류 상태를 최종 대조한다.

자동 검증 범위에서 출시를 막는 미해결 결함은 발견되지 않았다. 위 배포·디자인 확인이 완료되었다고 보고하지 않는다. 욕설 필터(#120)·운영자 삭제(#121)는 합의된 후순위 범위를 유지한다.

### 최종 실행 결과

- Java domain/global: 363개 통과, 실패/오류 0, 기존 조건부 검사 37개 스킵(XML 기준). #119 브라우저 오케스트레이터는 실제 실행했으며 내부 Playwright 8개가 모두 통과했다.
- 복구/HTTP/STOMP/읽음 엔진: 44개 통과.
- 프론트 Jest: 7개 suite / 51개 통과. TypeScript, 변경 파일 ESLint, Next 프로덕션 빌드 통과. 전체 ESLint는 기존 소스 경고 2개를 유지한다.
- `npm audit --omit=dev`: 0건. `bootJar`, 공식 OpenAPI schema 및 diff 공백 검사 통과.
