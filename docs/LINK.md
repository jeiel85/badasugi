# 휴대폰 연결 프로토콜 (badasugi link v1)

휴대폰 앱(`mobile/`)과 PC 앱(`src-tauri/src/link.rs`)이 주고받는 방식. 되돌리기 어려운 결정(보안 · 공개 형식)이라 바꿀 때는
이 문서를 먼저 고치고 `v` 를 올린다.

## 결정과 이유

| 결정 | 이유 | 버린 안 |
|---|---|---|
| PC 가 HTTPS 서버를 연다 (켤 때만, 기본 포트 47821, **이 PC 의 Tailscale 주소에서만**) | 휴대폰은 Tailscale 로 PC 에 바로 닿는다. 중계 서버를 두지 않아 운영할 것이 없다 | 클라우드 중계 — 녹음이 제3자를 거치고 서버 운영 · 비용이 생김 |
| QR · 설정 화면에는 **Tailscale 주소만** 알린다 (Tailscale 어댑터의 100.64/10) | 집 안이든 밖이든 한 주소로 붙는다. 같은 Wi-Fi · VMware · WSL 주소까지 넣으면 밖에서 닿지 않는 주소마다 연결 대기(4초)를 기다려, 주소가 여럿인 PC 는 첫 연결이 수십 초까지 늦어질 수 있었다. PC · 휴대폰 모두 Tailscale 이 필요하다. | 같은 Wi-Fi 주소도 함께 — Tailscale 없이 쓸 수 있지만 밖에서 늦다 |
| 포트는 **Tailscale 주소에만** 열고, 보낸 쪽도 100.64/10 인지 본다 (v0.9.7 부터) | 노트북은 카페 · 회사 Wi-Fi 에 붙는다. 0.0.0.0 으로 열면 등록 · 토큰이 막아 주더라도 같은 망의 누구나 TLS · HTTP 해석 코드까지 닿아, 그 코드에 취약점이 나오면 바로 공격할 수 있다. 5초마다 주소를 보고 Tailscale 이 꺼지면 닫고 켜지면 다시 연다 | 모든 IPv4 에서 듣기 (v0.9.6 까지) — 같은 Wi-Fi 에서 포트가 보임 |
| 자체 서명 인증서 + **QR 로 지문(SHA-256) 고정** | 같은 Wi-Fi 의 다른 기기가 가로채지 못하게. 인증 기관 없이 처음 만남을 QR 로 믿는다 | 평문 HTTP — 공용 Wi-Fi 에서 녹음이 그대로 보임 |
| QR 일회용 코드(128bit, 5분, 한 번) → 기기 토큰(256bit), PC 는 토큰의 SHA-256 만 저장 | 홈베이스와 같은 방식. QR 사진이 새도 5분 뒤엔 쓸모없고, PC 설정 파일이 새도 토큰을 되살릴 수 없다 | 고정 비밀번호 |
| 받은 녹음은 녹음 폴더 지켜보기 워커(watch.rs)가 처리 | 녹음과 겹치지 않게 비키기 · 재시도 · 요약까지 이미 검증된 흐름을 그대로 쓴다 | 링크 서버가 직접 받아 적기 — 녹음과 엔진을 두고 다툼 |
| PC → 휴대폰 알림은 **ntfy(UnifiedPush) 중계 + RFC 8291 끝에서 끝 암호화** (v0.8.0) | 휴대폰이 Tailscale 을 꺼 두었거나 앱이 잠들어 있어도 알림이 닿아야 한다. 휴대폰의 ntfy 앱이 연결 하나를 붙들고 있으니 이 앱은 배터리를 따로 쓰지 않는다. usage tray · homebase 와 같은 구현(라이브러리 없이 방송 인텐트 · 플랫폼 암호)이라 검증된 코드를 옮겨 왔다. 암호화해 보내므로 ntfy.sh 는 내용을 볼 수 없다. ntfy.sh 는 구독자당 하루 250건까지라 잦은 알림(진행률 등)은 보내지 않는다 | PC 연결을 휴대폰이 계속 물어보기 — 앱이 잠들면 끊기고 배터리를 씀 · FCM — Google 계정 · 서버 키가 필요하고 F-Droid 판에서 못 씀 |
| 휴대폰 → PC 알림은 **연결 API 로 바로** (`POST /api/v1/events`) + PC 는 Windows 알림(tauri-plugin-notification) | 녹음을 시작할 때 휴대폰은 앱이 앞에 있고 PC 에 바로 닿는다. 닿지 않으면 버린다 — 늦게 닿은 '녹음을 시작했어요'는 틀린 알림이다. Windows 알림은 Tauri 공식 플러그인(설치 파일의 시작 메뉴 바로가기 AUMID 로 뜬다) | PC 도 ntfy 를 구독 — PC 에 상시 연결이 하나 더 생김 · 앱 창 안의 토스트 — 창을 닫아 두면 못 봄 |
| 녹음 중 알림은 Android 16 **Live Update**(`EXTRA_REQUEST_PROMOTED_ONGOING` 으로 요청 — `FLAG_PROMOTED_ONGOING` 은 시스템이 승격한 결과)로 | 삼성 녹음 앱처럼 상태 표시줄 칩 · Now Bar 에 녹음 시간이 보인다. 칩에는 크로노미터 시간이 보이게 짧은 글(`setShortCriticalText`)은 넣지 않는다. Android 15 이하는 보통 상시 알림 | 직접 그린 알림(RemoteViews) — Live Update 조건에서 빠짐 |
| QR 은 `https://jeiel85.github.io/badasugi/pair.html#<데이터>` | 앱이 없는 휴대폰 카메라로 찍어도 설치 안내가 열린다. `#` 뒤는 서버로 가지 않는다 | `badasugi://` 만 — 앱이 없으면 아무 일도 없음 |

## QR

`pair.html#` 뒤에 아래 JSON 을 base64url(패딩 없음)로:

```json
{ "v": 1, "id": "PC 연결 번호", "n": "PC 이름", "h": ["100.101.2.3"], "p": 47821, "fp": "인증서 SHA-256 hex", "c": "일회용 코드 base64url" }
```

`h` 는 PC 의 Tailscale 주소(100.64/10). PC 에 Tailscale 주소가 없으면 QR 을 만들지 않는다. 휴대폰은 `h` 를 등록할 때 저장하고, v0.9.8 부터 PC 정보(`/api/v1/info`)와 알림의 `hosts` 로 새로 고친다(마지막에 됐던 주소는 남긴다. 지문 고정은 그대로) — 그래서 PC 의 Tailscale 주소가 바뀌어 닿지 못해도 다음 알림이 오면 다시 닿는다. 예전 판 PC 와 연결한 휴대폰은 등록할 때의 주소를 그대로 들고 있다 — 휴대폰은 마지막 성공 주소 → 같은 서브넷 → 나머지 순으로 시도한다. 이제 PC 는 Wi-Fi 주소에서 듣지 않으므로 그 주소는 실패하고 Tailscale 주소로 붙는다 (Tailscale 주소 없이 등록한 휴대폰은 QR 로 다시 등록해야 한다).

## API (모두 HTTPS, JSON)

한꺼번에 여는 연결은 32개까지(넘치면 바로 끊음), 머리글은 30초 · 작은 본문은 15초 안에 다 와야 한다. 쉬는 연결도 30초 뒤에 닫는다.

| 요청 | 인증 | 응답 |
|---|---|---|
| `GET /api/v1/hello` | 없음 | `{app:"badasugi", v}` |
| `POST /api/v1/pair` `{code, deviceId, deviceName, platform}` | 일회용 코드 | `{token, deviceId, pcId, pcName, pcHostName, deviceName, version, v}` · 틀림 403 · 5분에 10번 틀리면 429 |
| `GET /api/v1/info` | Bearer | `{pcId, pcName, pcHostName, deviceName, version, v, recording, engineProblem, hosts, ts}` — hosts = 이 PC 의 지금 Tailscale 주소 · ts = 답한 때(유닉스 밀리초, PC 시계. 둘 다 v0.9.8 부터) · pcName = PC 이름(별명, 없으면 컴퓨터 이름) · pcHostName = 컴퓨터 이름 · deviceName = 이 PC 가 이 휴대폰을 부르는 이름(v0.8.0 부터 — 이것이 없으면 이름을 함께 쓰지 않는 PC) |
| `POST /api/v1/names` `{pc?, device?}` | Bearer | 이름 바꾸기 — pc = 이 PC 이름, device = 이 휴대폰 이름(빈 문자열 = 처음 이름으로). `{pcName, pcHostName, deviceName, ts}` 를 돌려준다. v0.8.0 부터 — 그 전 PC 는 404 |
| `POST /api/v1/uploads?name=<이름>&summarize=1\|0&template=<틀 id>` 본문 = 파일 바이트, `x-content-sha256` | Bearer | `{id}` — 2GB 까지, 받아 적을 수 있는 확장자만. PC 디스크에 받을 녹음 + 2GB 의 자리가 없으면 507, 60초 동안 아무것도 오지 않으면 400. `name` 의 ':' 는 파일 이름에 쓸 수 없어 '∶'(U+2236)로 보내고, PC 는 제목 · 화면에 ':' 로 되돌린다. `template` 은 녹음 종류(요약 틀) — 없거나 없어진 틀이면 PC 설정의 기본 틀 |
| `GET /api/v1/templates` | Bearer | `{templates:[{id, name, desc}], default}` — 보낼 때 고를 녹음 종류(기본 틀 + PC 의 내 틀). v0.6.0 부터 — 그 전 PC 는 404, 휴대폰은 종류 고르기를 숨긴다 |
| `GET /api/v1/uploads` | Bearer | `[{id, name, state, pct?, sessionId?, at?}]` state = queued · working · summarizing(받아 적고 요약 중 — 요약이 끝나면 done) · done · empty · stopped · retry · failed |
| `GET /api/v1/uploads?ids=<받은 번호,…>` | Bearer | 기다리는 번호만 같은 모양으로(200개까지) — state 에 deleted(받아 적은 기록을 PC 에서 지움) · gone(받은 녹음이 PC 에 없고 결과도 모름)이 더 있다. 확실하지 않은 번호(폴더를 잠깐 읽지 못함)는 뺀다. v0.9.6 부터 — 그 전 PC 는 `ids` 를 무시하고 목록 전체를 준다 |
| `GET /api/v1/sessions?limit=50` | Bearer | PC 기록 목록 `[{id, title, startedAt, durationMs, count, speakers, preview}]` |
| `GET /api/v1/sessions/{id}` | Bearer | `{id, title, startedAt, durationMs, engine, sourceFile, summary, template?, lines:[{startMs, endMs, speaker, speakerNo, text}]}` · template = 실제로 요약한 틀 `{id, name}`(v0.9.6 부터, 요약하지 않았으면 null) · PC 에서 지운 기록이면 404, 기록 파일을 잠깐 읽지 못하면 500 (휴대폰은 나중에 다시 — 세 번 이어지면 화면에 알린다) |
| `DELETE /api/v1/devices/self` | Bearer | 이 휴대폰 등록 지우기 |
| `POST /api/v1/push` `{endpoint, p256dh, auth}` | Bearer | 이 휴대폰의 알림 구독을 맡긴다 — https · 공개 주소만(이 PC · 사설망 · Tailscale · `.local` 거절), 1000자까지, p256dh 65바이트 · auth 16바이트(base64url). 다시 등록(QR)하면 지워진다. v0.8.0 부터 — 그 전 PC 는 404 |
| `DELETE /api/v1/push` | Bearer | 알림 구독 지우기 |
| `POST /api/v1/push/test` | Bearer | 이 휴대폰에 시험 알림을 보내고 결과를 기다린다 — 구독 없음 409 · 중계 서버가 주소를 모름 410(구독을 지움) · 그 밖의 실패 502 |
| `POST /api/v1/events` `{kind, durationMs?}` | Bearer | 휴대폰에서 일어난 일 → Windows 알림. kind = rec_started · rec_stopped(durationMs = 녹음 길이). 모르는 kind 400 |

### 알림 (PC → 휴대폰)

중계 서버로 보내는 본문은 RFC 8291 `aes128gcm` 레코드 하나(4096바이트 안)다. 헤더 `Content-Encoding: aes128gcm` · `TTL` · `Urgency: high`. 중계 서버가 404 · 410 을 주면 그 휴대폰의 구독을 지우고, 휴대폰은 엔드포인트를 받을 때 · PC 를 연결할 때 · 앱이 앞으로 올 때 · PC 정보를 받을 때 다시 맡긴다. 맡기지 못한 PC 는 1분 · 5분 · 30분 간격으로만 다시 해 보고(PC 에 닿으면 바로), 알림을 모르는 예전 판(404)은 PC 의 판이 바뀔 때까지(길어도 하루) 건너뛴다. 녹음 시작 · 끝 알림은 따로 보내져 늦게 닿을 수 있어, 휴대폰은 PC 마다 보인 알림의 `seq` 보다 작은 것을 버린다(PC 시계가 뒤로 가도 늘 커진다 — `seq` 가 없는 v0.9.7 까지의 PC 는 `ts` 로 견준다).

풀면 `{v:1, id, pcId, pcName, kind, title, body, ts, hosts?, seq?}` (ts = 유닉스 밀리초, hosts = 이 PC 의 지금 주소 · seq = 이 PC 가 보낸 알림의 순번 — 둘 다 v0.9.8 부터). 휴대폰은 10분 안에 보낸 알림이면 PC 이름 · 주소도 이것으로 맞춘다 — 순서가 바뀌어 늦게 닿은 알림(ts 가 마지막으로 맞춘 알림 · PC 정보의 ts 보다 앞섬)의 것은 쓰지 않는다. 휴대폰은 연결하지 않은 pcId 의 알림을 버린다.

| kind | 언제 | 받는 휴대폰 | TTL |
|---|---|---|---|
| `rec_started` | PC 녹음 시작 (녹음 폴더 파일 받아쓰기는 빼고) — 휴대폰은 경과 시간이 도는 상시 알림(Live Update) | 모두 | 10분 |
| `rec_stopped` | 그 녹음이 끝남 — 같은 자리를 '끝났어요'로 바꾼다 | 모두 | 1시간 |
| `meeting` | 회의 앱이 마이크를 쓰는데 녹음하지 않고 있음 (회의 시작 알림을 띄울 때) | 모두 | 5분 |
| `phone_done` · `phone_failed` | 휴대폰이 보낸 녹음을 받아 적음(요약할 녹음은 요약이 끝난 뒤) · 못 함 — 휴대폰은 결과를 바로 가져온다 | 보낸 휴대폰만 | 1일 |
| `test` | 휴대폰의 '시험 알림 보내기' | 그 휴대폰 | 10분 |

401 이면 PC 에서 등록이 지워진 것 — 휴대폰은 다시 QR 로 등록하라고 안내한다.

휴대폰이 결과를 가져가기 전에 PC 에서 그 기록을 지우면(`GET /api/v1/uploads?ids=` 가 deleted, 또는 `GET /api/v1/sessions/{id}` 가 404) 휴대폰은 기다리기를 그만두고 그 녹음을 '안 됐어요' 로 바꾼다 — 상세 화면에서 다시 보내거나 휴대폰에서 받아 적을 수 있다. 받은 녹음이 PC 에 없을 때(gone)도 같다. 응답에 받은 번호가 없는 것만으로는 없어진 것으로 보지 않는다 (PC 가 받은 녹음 폴더를 잠깐 읽지 못해도 빠진다). 번호를 묻지 않는 예전 휴대폰은 deleted · gone 을 모르고 계속 기다리므로 `ids` 없는 목록에는 넣지 않는다.

## 이름 함께 쓰기 (v0.8.0)

PC 와 휴대폰은 기기마다 이름이 하나다 — PC 이름 · 휴대폰 이름 모두 어느 쪽에서 바꿔도 양쪽 화면과 알림에 보인다. 이름은 PC 가 갖고(`link.json`), 휴대폰은 PC 정보를 받을 때(`/api/v1/info` · 연결 직후 · 녹음 결과나 종류를 가져온 김에 10분에 한 번) 맞춘다(`mobile/.../link/NameSync.kt`).

- **PC 이름**: PC 설정 › 휴대폰 연결 › '이 PC 이름', 또는 휴대폰 PC 탭의 '이름 바꾸기'(`POST /api/v1/names {pc}`). 비우면 컴퓨터 이름. 휴대폰에서 바꿀 때 PC 에 닿지 않으면 그때의 PC 이름과 함께 적어 두었다가 다음에 닿을 때 보낸다 — 그사이 PC 이름이 바뀌었으면 보내지 않고 PC 를 따른다.
- **휴대폰 이름**: 휴대폰은 이름 하나(`myName`)를 연결한 모든 PC 에 보낸다(`{device}`). PC 마다 그 PC 가 이 휴대폰을 부르던 이름을 적어 두고, 지금 부르는 이름과 다르면 PC 에서 바꾼 것으로 보고 받아서 다른 PC 들에도 보낸다.
- **예전 판**: v0.8.0 전 PC 는 `deviceName` 이 없고 `/api/v1/names` 가 404 — 휴대폰은 v0.7 처럼 이 휴대폰에서만 쓰는 PC 별명을 둔다. v0.7 휴대폰에서 붙인 별명은 PC 에 이름이 없을 때만 PC 로 올리고, 있으면 PC 의 이름을 따른다.

## PC 저장 위치 (설정 폴더 `%APPDATA%\com.badasugi.desktop\`)

- `link.json` — PC 연결 번호, 등록한 휴대폰(휴대폰이 알려 준 이름 · PC 에서 붙인 별명 · 토큰 SHA-256 · 등록/마지막 연결 시각 · 알림 구독 `push`). 휴대폰 별명은 같은 휴대폰을 다시 등록해도 남는다. PC 이름(`pcAlias`, 비우면 컴퓨터 이름)도 여기 둔다 — 두 이름 모두 PC · 휴대폰 어느 쪽에서 바꿔도 양쪽에 보인다(아래 '이름 함께 쓰기'). 설정 화면에는 구독 내용 대신 알림을 받는지만 보인다
- `link-cert.der` · `link-key.der` — 인증서와 키 (지우면 지문이 바뀌어 모든 휴대폰을 다시 등록해야 한다)
- `phone-inbox/<받은 번호>/<원래 이름>` + `meta.json`(보낸 휴대폰 이름 · 연결 번호 · 요약 여부 · 녹음 종류) — 받은 녹음. 받는 중에는 `.part-<번호>` 폴더
