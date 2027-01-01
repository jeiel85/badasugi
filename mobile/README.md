# 받아쓰기 — 휴대폰 앱 (Android)

회의를 휴대폰으로 녹음하고, 두 가지 방법 중 하나로 받아 적는다.

1. **휴대폰에서 받아 적기** — 휴대폰 안의 whisper.cpp(인터넷 없이) 또는 Groq · OpenAI API.
2. **PC 로 보내기** — Tailscale 로 PC 받아쓰기에 녹음을 보내고, PC 가 받아 적은 글 · 요약 · 요약이 붙인 제목을 휴대폰에서 본다.
   - PC 를 여러 대 연결할 수 있다(`link/PcStore` — 목록 · 기본 PC · 종류별로 보낼 PC). 녹음마다 보낸 PC 를 적어 두고(`Recording.pcId`) 그 PC 에 결과를 묻는다.
   - 보낼 때 고르는 **녹음 종류**는 그 PC 의 요약 틀이다(`GET /api/v1/templates`, 예전 PC 는 고르기를 숨긴다). 마지막에 고른 종류를 다음에 먼저 고른다.
   - **종류별로 보낼 PC** (설정 → PC 연결, PC 가 두 대 이상일 때): 종류 id → PC 번호(`PcStore.routes`, 계산은 `link/KindRoutes`). 정하지 않은 종류는 기본 PC 로. 종류 목록은 연결한 PC 들의 요약 틀을 합친 것이고, PC 에 닿지 않아도 보이도록 PC 마다 받아 온 목록을 적어 둔다. 내 틀은 그 틀이 있는 PC 로만 고를 수 있다.
   - "녹음이 끝나면 PC 로 보내요"이면 녹음 화면에서 종류를 고르고, 끝나면 그 종류에 정해 둔 PC 로 보낸다. 보내기 창에서도 종류를 고르면 그 PC 로 바뀐다(PC 를 직접 고르면 그대로).
   - PC 의 회의 기록은 처음 화면의 거르기 칩 **PC 기록**에서 본다 — 연결한 PC 들의 기록을 모아 새것부터(닿지 않는 PC 는 건너뛰고 알린다).
   - **이름 함께 쓰기**(v0.8 PC): PC 이름 · 이 휴대폰 이름은 PC 와 함께 쓴다 — 어느 쪽에서 바꿔도 양쪽에 보인다(`link/NameSync.kt`, [LINK.md](../docs/LINK.md) '이름 함께 쓰기'). 이 휴대폰 이름은 prefs `pc` 의 `myName`("" = 기종 이름), PC 마다 그 PC 가 부르던 이름은 `PcLink.selfName`. PC 이름을 바꿀 때 PC 에 닿지 않으면 `PcLink.alias` 에 적어 두었다가 다음에 보낸다. v0.8 전 PC 에는 예전처럼 이 휴대폰에서만 쓰는 별명(`PcLink.alias`)을 둔다.

녹음 중에는 잠시 멈추고 이어서 녹음할 수 있고(`RecorderService` 의 PAUSE · RESUME, 녹음 길이에서 멈춘 시간은 뺀다), 중요한 곳을 표시하면 녹음에 시각이 남는다(`Recording.marks` — 상세 화면 재생 막대의 눈금).

디자인은 저장소 루트의 [`DESIGN.md`](../DESIGN.md)(색종이)를 따른다. 밝은 · 어두운 테마는 설정 › 화면에서 고른다(`Settings.theme`, 기본은 휴대폰 설정 따라).

## 빌드

JDK 17, Android SDK(compileSdk 36), NDK `28.2.13676358`, CMake `3.22.1` 이 필요하다.

```powershell
.\gradlew.bat :app:testGithubDebugUnitTest :app:assembleGithubDebug :app:assemblePlayDebug
.\gradlew.bat :app:assembleGithubRelease :app:bundlePlayRelease '-Pbadasugi.version=x.y.z'
```

- 버전: `'-Pbadasugi.version=x.y.z'` — PowerShell 에서는 따옴표로 감싼다(안 그러면 점에서 잘려 "Task '.version=…' not found"). 빼면 `app/build.gradle.kts` 의 기본값. 릴리스 때는 `scripts/release.ps1` 이 PC 와 같은 버전으로 빌드해 APK 를 함께 올린다. `versionCode = major*10000 + minor*100 + patch` (minor · patch 는 0~99).
- whisper.cpp 소스는 빌드할 때 `downloadWhisper` 작업이 고정 태그(v1.7.6)를 받아 **SHA-256 을 확인**한 뒤 `mobile/.cache/whisper/` 에 풀어 둔다 (한 번만 받는다).
- 디버그 빌드도 whisper 네이티브 코드는 `-O3` 로 만든다 (`-O0` 이면 받아 적기가 수십 배 느리다).
- ABI: `arm64-v8a`(휴대폰) · `x86_64`(에뮬레이터).
- 시험판을 깔린 정식판 옆에 나란히: `.\gradlew.bat :app:installGithubDebug '-Pbadasugi.debugSuffix=.redesign'` — debug 에만 `applicationIdSuffix` 가 붙는다(주지 않으면 그대로). 다 보면 `adb uninstall com.jeiel85.badasugi.redesign`.

### 채널 (product flavor `channel`)

| 채널 | 업데이트 | 서명 키 | 서명 정보 |
|---|---|---|---|
| `github` | 앱 안에서 GitHub 릴리스의 APK 를 받아 설치 (`REQUEST_INSTALL_PACKAGES` 는 이 채널 매니페스트에만) | 릴리스 키 | 환경 변수 `BADASUGI_RELEASE_STORE_FILE` · `_STORE_PASSWORD` · `_KEY_ALIAS` · `_KEY_PASSWORD`, 없으면 `mobile/release-signing.properties` |
| `play` | Play 스토어 (앱 안 업데이트 코드 · 권한 없음) | Play 업로드 키 | `BADASUGI_PLAY_UPLOAD_*`, 없으면 `mobile/play-upload-signing.properties` |

- 서명 정보가 다 있지 않으면 그 채널의 release 는 **서명 없이** 만들어진다 (빌드는 실패하지 않는다).
- properties 파일의 `*_STORE_FILE` 이 상대 경로면 `mobile/` 기준 (예: `.keystore/badasugi-release.jks`).
- 키스토어 · properties 는 `.gitignore` 로 막혀 있다. **절대 커밋하지 않는다.**
- Claude Code 로 새 작업 폴더를 만들면 메인 폴더의 키스토어 · properties 가 함께 복사된다(루트의 `.worktreeinclude`). 메인 폴더에 없으면 복사되지 않으니, PC 마다 메인 폴더에 한 번 넣어 둔다.
- 서명이 달라 두 채널은 서로 덮어 설치할 수 없다 — 채널을 바꾸려면 지우고 다시 설치한다.

### GitHub 릴리스에 올릴 것 (github 채널 업데이트가 찾는 이름)

- `badasugi-android-<x.y.z>.apk` (github 채널 release APK)
- SHA-256 확인: GitHub 가 asset 에 붙이는 `digest` 를 쓰고, 없으면 같은 이름 + `.sha256` 파일(`<hex>  <파일명>`)을 찾는다. 둘 다 없으면 앱은 그 APK 를 받지 않는다.
- draft · prerelease 는 보지 않는다.

## 구조 — MVVM

화면(Compose) ↔ ViewModel ↔ 저장소/작업으로 나눈다. 작은 앱이라 DI 라이브러리와 내비게이션 라이브러리 없이, `AppContainer` 하나가 공용 객체를 만들고 화면 이동은 상태 몇 개로 한다.
**왜 MVVM 인가**: 녹음 · 받아 적기 · 보내기는 화면이 닫혀도 이어져야 하므로 상태를 화면 밖(저장소 · WorkManager)에 두고, 화면은 그 상태를 구독만 한다. Compose 의 상태 구독 방식과 그대로 맞는다.

```
com.jeiel85.badasugi
├─ AppContainer.kt      공용 객체(저장소 · HTTP · 작업) 생성, 녹음 뒤 처리(설정대로 받아 적기/보내기/물어보기)
├─ MainActivity.kt      Compose 진입, 연결 링크(badasugi://pair · https …/pair.html) 받기
├─ AppVersion.kt        버전 이름 → versionCode (build.gradle.kts 와 같은 식)
├─ data/                녹음 보관함(RecordingStore) · 설정(SettingsStore) · API 키(SecretStore) · Keystore 암호화
├─ record/              RecorderService(마이크 전경 서비스, MediaRecorder AAC m4a) · RecorderController(상태)
├─ engine/              오디오 → 16 kHz PCM(AudioDecoder · Resampler) · 조각 나누기(PcmChunks)
│                       whisper.cpp JNI(WhisperNative) · 엔진(LocalWhisperEngine · ApiSpeechEngine) · 모델 목록
├─ link/                PC 연결: QR 내용(PairPayload) · 지문 고정 TLS(PinnedTls) · API(PcClient) · 진행 가져오기(PcSync)
├─ push/                PC 알림: UnifiedPush 연결(UnifiedPush · PushReceiver) · RFC 8291 풀기(WebPush) · 키 · 등록 상태(PushState) · PC 마다 구독 맡기기(PushRegistrar) · 알림 보이기(PcAlerts) · 휴대폰 → PC 알리기(PcEvents)
├─ work/                WorkManager 작업(받아 적기 · 보내기 · PC 진행 · 모델 받기)과 알림
├─ ui/                  theme(DESIGN.md 토큰) · 공용 컴포넌트 · home · detail · pc · settings 화면과 ViewModel
└─ update/ (채널별)      github: GithubUpdater(릴리스 확인 · 받기 · SHA-256 · 설치) / play: 스토어 안내만
src/main/cpp/           whisper_jni.cpp(JNI 다리) · CMakeLists.txt(whisper.cpp 를 정적 라이브러리로)
```

책임 나눔:
- **화면**은 ViewModel 의 `StateFlow` 를 그리기만 하고, 파일 · 네트워크를 직접 만지지 않는다.
- **저장소**(RecordingStore · PcStore · SettingsStore)는 영속화만 하고, 언제 무엇을 할지는 모른다.
- **작업**(work/)이 흐름을 진행하고 상태를 저장소에 적는다. 화면이 꺼져도 이어진다.
- 순수 로직(QR 해석 · 지문 비교 · 업로드 상태 · 조각 나누기 · 리샘플 · WAV · 버전)은 Android 에 기대지 않아 JVM 단위 테스트로 확인한다 (`app/src/test`).

## PC 연결 (프로토콜 v1 — `src-tauri/src/link.rs`)

- QR: `https://jeiel85.github.io/badasugi/pair.html#<base64url(JSON{v,id,n,h[],p,fp,c})>` — `h` 주소들, `p` 포트(기본 47821), `fp` PC 인증서 SHA-256, `c` 일회용 코드. QR 읽기는 Google 코드 스캐너(카메라 권한 없음)를 쓰고, 안 되면 주소를 붙여 넣는다.
- TLS: PC 는 자체 서명 인증서. 휴대폰은 **QR 의 지문과 같은 인증서만** 믿고, 주소는 QR 에 있던 주소만 받는다.
- 주소 순서: 마지막에 됐던 주소 → 휴대폰과 같은 /24 대역 → 나머지.
- `POST /api/v1/pair` 로 토큰을 받아 Keystore 로 감싸 둔다. 이후 `Authorization: Bearer`.
- 보내기: `POST /api/v1/uploads?name=…&summarize=1|0` (본문 = 파일, `x-content-sha256`). 진행은 `GET /api/v1/uploads`, 끝나면 `GET /api/v1/sessions/{id}` 로 글 · 요약을 가져와 휴대폰에 저장한다.
- 연결 끊기: `DELETE /api/v1/devices/self` (PC 에 닿지 않아도 휴대폰 쪽은 끊는다).

## PC 알림 (v0.8.0 — docs/LINK.md › 알림)

- **PC → 휴대폰**: 설정 › PC 알림 › **PC 알림 받기**를 켜면 ntfy 앱(UnifiedPush 배포자)에서 엔드포인트를 받아, 연결한 PC 마다 `POST /api/v1/push` 로 엔드포인트 · 공개키(p256dh) · 인증 비밀(auth)을 맡긴다. PC 가 RFC 8291 로 암호화해 보내므로 ntfy 는 내용을 못 본다. 키 쌍은 소프트웨어로 만들어 개인키 · 인증 비밀을 Keystore 키로 감싸 둔다(prefs `push`). 엔드포인트를 받을 때 · PC 를 연결할 때 · 앱이 앞으로 올 때 · PC 탭에서 PC 에 닿을 때 다시 맡긴다(이미 받아 준 PC 는 건너뛴다). PC 의 녹음 시작 · 끝 알림은 따로 보내져 순서가 바뀔 수 있어, PC 가 알림을 만든 때(`ts`)가 이미 보인 것보다 오래되면 버린다.
  - **막 설치한 ntfy**: 한 번도 열지 않은 앱은 '중지됨' 상태라 등록 방송에 `FLAG_INCLUDE_STOPPED_PACKAGES` 를 단다(없으면 방송이 닿지 않는다). 그래도 Android 가 뒤에서 ntfy 의 듣기 서비스를 띄우지 못하게 해(`Background started FGS: Disallowed`) 사용자가 ntfy 를 한 번 열기 전에는 알림이 오지 않는다 — 이때 ntfy.sh 는 507 을 준다. 그래서 켤 때 배포자가 한 번도 열리지 않았으면 'ntfy 열기' 를 보여 주고, PC 도 시험 알림의 507 을 같은 안내로 돌려준다.
- **PC 녹음 중**: `rec_started` 를 받으면 경과 시간이 도는 상시 알림, `rec_stopped` 로 같은 자리를 바꾼다. 끝 알림이 오지 않아도 8시간 뒤 사라진다.
- **휴대폰 → PC**: 녹음을 시작 · 마치면 연결한 PC 마다 `POST /api/v1/events` (설정 › PC 알림 › **휴대폰 녹음을 PC 에 알리기**, 기본 켬). 닿지 않는 PC 는 건너뛴다.
- **녹음 중 알림(Live Update)**: Android 16 이면 휴대폰 녹음 · PC 녹음 알림에 승격 요청(`EXTRA_REQUEST_PROMOTED_ONGOING`)을 달아 상태 표시줄 칩 · Now Bar(갤럭시)에 녹음 시간이 보인다(`POST_PROMOTED_NOTIFICATIONS`). 갤럭시는 개발자 옵션 '모든 앱의 실시간 알림'(`enable_notification_nowbar_test`)이 켜져 있어야 일반 앱 알림을 Now Bar 에 올린다. 꺼져 있으면 One UI 가 따로 보는 `android.ongoingActivityNoti.automation` extra 를 같이 달아 Now Bar 로 옮기는데, 이 자리는 Gemini 앱 자동화용이라 이름 · 아이콘이 'Gemini Intelligence' 로 보인다(설정에 개발자 옵션 안내가 보인다). 옵션이 켜져 있으면 extra 를 빼서 받아쓰기 이름으로 뜬다. One UI 8.0 은 승격 자체를 하지 않아 8.5 부터 보인다. 녹음 알림은 상태(녹음 중 · 일시정지됨) · 녹음 이름 · 중요 표시 수와 중요 표시 · 일시정지(이어서) · 끝내기 단추만 둔다. 사용자가 실시간 알림을 꺼 두었으면 설정에 켜는 단추가 보인다. 녹음 중에 개발자 옵션을 바꾸고 앱으로 돌아오면 녹음 알림을 다시 만든다. 정말 승격됐는지는 녹음(휴대폰 · PC) 알림을 띄우고 1.5초 뒤 로그에 남는다(`adb logcat -s Notifications`).

## 휴대폰에서 받아 적기

- 녹음(m4a) → MediaCodec 으로 풀어 16 kHz mono PCM 파일(캐시) → 조각으로 받아 적기 → `transcript.json`.
- 휴대폰 안(whisper.cpp): 30초 조각, 끝 2초 안의 가장 조용한 곳에서 끊는다. 모델은 설정에서 받는다 — Hugging Face `ggerganov/whisper.cpp` 의 `ggml-base-q5_1.bin`(60 MB) · `ggml-small-q5_1.bin`(190 MB). 크기 · SHA-256 을 코드에 고정해 다르면 쓰지 않는다. 이어 받기 · 취소가 된다.
- Groq(`whisper-large-v3-turbo`) · OpenAI(`gpt-4o-mini-transcribe` · `whisper-1`): 10분 WAV 조각(약 19 MB, 25 MB 제한 아래). 키는 Android Keystore(AES-GCM)로 감싸 저장한다.
- 받아 적기 · 보내기 · 모델 받기는 WorkManager 전경 작업(dataSync)으로 돌아 화면을 꺼도 이어진다.

## 아이콘

`app/src/main/res/drawable/ic_launcher_foreground.xml` · `ic_launcher_monochrome.xml` · `mipmap-anydpi-v26/ic_launcher.xml` — 칠판 초록 바탕에 소리(선 막대)가 글(누운 줄)이 되는 기호다. 원본은 `assets/brand/android-foreground.svg` · `android-monochrome.svg`, 바꿀 때는 같은 파일 이름으로 덮어쓴다.
