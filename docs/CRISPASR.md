# CrispASR 버전 올리기

받아쓰기는 Cohere Transcribe 2 를 [CrispASR](https://github.com/CrispStrobe/CrispASR) 로 돌립니다.
DLL 은 `scripts/crispasr.ps1` 이 고정한 커밋으로 빌드하고, 앱(`crates/badasugi-core/src/asr/cohere.rs`)이
실행 중에 함수를 이름으로 찾아 부릅니다. 이름이나 구조체가 바뀌어도 컴파일 오류가 나지 않으므로,
버전을 올릴 때는 아래를 차례로 확인합니다.

## 1. 올리기 전에 읽어 볼 것

- `src/crispasr_c_api.cpp` · `include/crispasr_session.h` 에서 `cohere.rs` 의 `Api` 가 쓰는 함수들의 **인자와 돌려주는 값**.
- `crispasr_open_params_v1` 의 칸 순서와 크기 (`cohere.rs` 의 `OpenParams` 와 같아야 함). 앱은 `abi_version` 1 만 채웁니다.
- 백엔드 이름 `cohere_v2` 가 그대로인지, 실패하면 여전히 null 을 돌려주는지 (GPU → CPU 로 다시 여는 기준).
- `src/core/gpu_backend_pref.h` 의 `crispasr_init_gpu_backend()` 가 여전히 외장 GPU 를 먼저 고르는지.
  남은 그래픽 메모리를 재는 `asr/gpu.rs` 의 `pick_for_cohere` 가 같은 장치를 본다고 가정합니다.
- 받아 적기를 **도중에 끊는 함수**가 생겼는지. v0.8.57 의 세션 API 에는 없어, 앱은 한 문장이 끝나야 멈출 수 있습니다.

## 2. 올리기

1. `scripts/crispasr.ps1` 의 `$CrispAsrTag` 와 `$CrispAsrCommit` 을 함께 바꿉니다.
2. 소스 폴더(기본은 빌드 드라이브의 `\crisp\src`)를 그 태그로 받거나, 새 폴더를 `CRISPASR_DIR` 로 정합니다.
   커밋이 다르면 스크립트가 멈춥니다.
3. 빌드하면 스크립트가 `cohere.rs` 의 함수 이름이 DLL 에 모두 있는지 확인하고, 없으면 멈춥니다.
   **이름만 보므로** 인자나 구조체가 바뀐 것은 1번에서 직접 봐야 합니다.
4. DLL 목록(`$CrispAsrFiles`)이 달라졌는지 봅니다. 빠진 DLL 은 개발 PC 에서는 우연히 찾아질 수 있습니다.

## 3. 결과 비교

- 같은 녹음을 옛 DLL 과 새 DLL 로 받아 적어 글과 시간을 비교합니다. whisper 와 번갈아 돌려 서로 방해하지 않는지도 함께 봅니다.

  ```powershell
  $env:BADASUGI_CRISPASR_DIR = "<crispasr.dll 폴더>"
  cargo run --release --features vulkan,cohere --example cohere -- <whisper.bin> <cohere.gguf> <16kHz 모노.wav>
  ```

- GPU 를 끄고(`BADASUGI_GPU=0`) 한 번 더 돌려 CPU 에서도 되는지 봅니다.
- Cohere 모델을 받아 둔 PC 에서 `scripts/smoke.ps1` 을 돌립니다. 모델이 없으면 스모크는 이 엔진을 시험하지 않습니다.
- 설치 파일 크기가 얼마나 달라졌는지 적어 둡니다.
