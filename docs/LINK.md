# 휴대폰 연결 프로토콜 (badasugi link v1)

휴대폰 앱(`mobile/`)과 PC 앱(`src-tauri/src/link.rs`)이 주고받는 방식. 되돌리기 어려운 결정(보안 · 공개 형식)이라 바꿀 때는
이 문서를 먼저 고치고 `v` 를 올린다.

## 결정과 이유

| 결정 | 이유 | 버린 안 |
|---|---|---|
| PC 가 HTTPS 서버를 연다 (켤 때만, 기본 포트 47821, 모든 IPv4 주소) | 휴대폰은 Tailscale 로 PC 에 바로 닿는다. 중계 서버를 두지 않아 운영할 것이 없다 | 클라우드 중계 — 녹음이 제3자를 거치고 서버 운영 · 비용이 생김 |
| QR · 설정 화면에는 **Tailscale 주소만** 알린다 (Tailscale 어댑터의 100.64/10) | 집 안이든 밖이든 한 주소로 붙는다. 같은 Wi-Fi · VMware · WSL 주소까지 넣으면 밖에서 닿지 않는 주소마다 연결 대기(4초)를 기다려, 주소가 여럿인 PC 는 첫 연결이 수십 초까지 늦어질 수 있었다. PC · 휴대폰 모두 Tailscale 이 필요하다. 듣기는 여전히 모든 IPv4 라 같은 Wi-Fi 에서도 포트에는 닿지만, 등록 · 토큰 없이는 쓸 수 없다 | 같은 Wi-Fi 주소도 함께 — Tailscale 없이 쓸 수 있지만 밖에서 늦다 |
| 자체 서명 인증서 + **QR 로 지문(SHA-256) 고정** | 같은 Wi-Fi 의 다른 기기가 가로채지 못하게. 인증 기관 없이 처음 만남을 QR 로 믿는다 | 평문 HTTP — 공용 Wi-Fi 에서 녹음이 그대로 보임 |
| QR 일회용 코드(128bit, 5분, 한 번) → 기기 토큰(256bit), PC 는 토큰의 SHA-256 만 저장 | 홈베이스와 같은 방식. QR 사진이 새도 5분 뒤엔 쓸모없고, PC 설정 파일이 새도 토큰을 되살릴 수 없다 | 고정 비밀번호 |
| 받은 녹음은 녹음 폴더 지켜보기 워커(watch.rs)가 처리 | 녹음과 겹치지 않게 비키기 · 재시도 · 요약까지 이미 검증된 흐름을 그대로 쓴다 | 링크 서버가 직접 받아 적기 — 녹음과 엔진을 두고 다툼 |
| QR 은 `https://jeiel85.github.io/badasugi/pair.html#<데이터>` | 앱이 없는 휴대폰 카메라로 찍어도 설치 안내가 열린다. `#` 뒤는 서버로 가지 않는다 | `badasugi://` 만 — 앱이 없으면 아무 일도 없음 |

## QR

`pair.html#` 뒤에 아래 JSON 을 base64url(패딩 없음)로:

```json
{ "v": 1, "id": "PC 연결 번호", "n": "PC 이름", "h": ["100.101.2.3"], "p": 47821, "fp": "인증서 SHA-256 hex", "c": "일회용 코드 base64url" }
```

`h` 는 PC 의 Tailscale 주소(100.64/10). PC 에 Tailscale 주소가 없으면 QR 을 만들지 않는다. 휴대폰은 `h` 를 등록할 때 저장하고 다시 받아 오지 않으므로, Tailscale 만 알리기 전에 등록한 휴대폰은 같은 Wi-Fi 주소도 그대로 들고 있다 — 휴대폰은 마지막 성공 주소 → 같은 서브넷 → 나머지 순으로 시도한다.

## API (모두 HTTPS, JSON)

| 요청 | 인증 | 응답 |
|---|---|---|
| `GET /api/v1/hello` | 없음 | `{app:"badasugi", v}` |
| `POST /api/v1/pair` `{code, deviceId, deviceName, platform}` | 일회용 코드 | `{token, deviceId, pcId, pcName, version, v}` · 틀림 403 · 5분에 10번 틀리면 429 |
| `GET /api/v1/info` | Bearer | `{pcId, pcName, version, v, recording, engineProblem}` |
| `POST /api/v1/uploads?name=<이름>&summarize=1\|0&template=<틀 id>` 본문 = 파일 바이트, `x-content-sha256` | Bearer | `{id}` — 2GB 까지, 받아 적을 수 있는 확장자만. `template` 은 녹음 종류(요약 틀) — 없거나 없어진 틀이면 PC 설정의 기본 틀 |
| `GET /api/v1/templates` | Bearer | `{templates:[{id, name, desc}], default}` — 보낼 때 고를 녹음 종류(기본 틀 + PC 의 내 틀). v0.6.0 부터 — 그 전 PC 는 404, 휴대폰은 종류 고르기를 숨긴다 |
| `GET /api/v1/uploads` | Bearer | `[{id, name, state, pct?, sessionId?, at?}]` state = queued · working · summarizing(받아 적고 요약 중 — 요약이 끝나면 done) · done · empty · stopped · retry · failed |
| `GET /api/v1/sessions?limit=50` | Bearer | PC 기록 목록 `[{id, title, startedAt, durationMs, count, speakers, preview}]` |
| `GET /api/v1/sessions/{id}` | Bearer | `{id, title, startedAt, durationMs, engine, sourceFile, summary, lines:[{startMs, endMs, speaker, speakerNo, text}]}` · PC 에서 지운 기록이면 404, 기록 파일을 잠깐 읽지 못하면 500 (휴대폰은 나중에 다시) |
| `DELETE /api/v1/devices/self` | Bearer | 이 휴대폰 등록 지우기 |

401 이면 PC 에서 등록이 지워진 것 — 휴대폰은 다시 QR 로 등록하라고 안내한다.

휴대폰이 결과를 가져가기 전에 PC 에서 그 기록을 지우면(`GET /api/v1/sessions/{id}` 가 404) 휴대폰은 기다리기를 그만두고 그 녹음을 '안 됐어요' 로 바꾼다 — 상세 화면에서 다시 보내거나 휴대폰에서 받아 적을 수 있다. `GET /api/v1/uploads` 에 받은 번호가 없는 것만으로는 지운 것으로 보지 않는다 (PC 가 받은 녹음 폴더를 잠깐 읽지 못해도 목록이 빈다).

## PC 저장 위치 (설정 폴더 `%APPDATA%\com.badasugi.desktop\`)

- `link.json` — PC 연결 번호, 등록한 휴대폰(휴대폰이 알려 준 이름 · PC 에서 붙인 별명 · 토큰 SHA-256 · 등록/마지막 연결 시각). 별명은 PC 에만 두고 같은 휴대폰을 다시 등록해도 남는다
- `link-cert.der` · `link-key.der` — 인증서와 키 (지우면 지문이 바뀌어 모든 휴대폰을 다시 등록해야 한다)
- `phone-inbox/<받은 번호>/<원래 이름>` + `meta.json`(보낸 휴대폰 · 요약 여부 · 녹음 종류) — 받은 녹음. 받는 중에는 `.part-<번호>` 폴더
