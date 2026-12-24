//! Cohere Transcribe 2 (GGUF) — CrispASR(`crispasr.dll`, MIT)로 돌린다. 녹음 뒤 다시 받아 적기용.
//!
//! whisper.cpp 와 달리 용어집(프롬프트)을 받지 않지만, 한국어 FLEURS 382문장에서 같은 크기의 whisper 보다
//! 글자 오류가 적었다 (Nano 4.7% vs turbo 6.1%, 2B 4.0% vs large-v3 6.6% — 2026-12-08 비교).
//!
//! 라이브러리는 실행 중에 불러온다(`libloading`): 앱은 whisper 를 ggml 과 함께 정적으로 넣었고, CrispASR 는 자기 ggml
//! DLL(`ggml*.dll`)을 쓴다 — DLL 마다 기호가 따로라 둘이 섞이지 않는다. DLL 이 없거나(개발 빌드) Vulkan 드라이버가 없어
//! 못 불러와도 앱은 그대로 뜨고, 이 엔진만 오류를 낸다. 한 번 불러온 DLL 은 내리지 않는다(ggml 장치 정리가 안전하지 않다).
//!
//! GPU 는 ggml 이 고른다: 장치를 따로 정하지 않으면 외장 GPU 를 내장 GPU 보다 먼저 쓴다.
//! 무음만 있는 소리를 주면 엉뚱한 말을 지어내므로(Nano), 말소리로 잘라 낸 구간(VAD)에만 쓴다.

use std::ffi::{c_char, c_float, c_int, CStr, CString};
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

use anyhow::{anyhow, bail, Result};
use libloading::Library;

use super::{AsrRequest, Transcriber};

/// Cohere 모델 파일인지 — 로컬 엔진은 확장자로 whisper(ggml `.bin`)와 가른다
pub fn is_model(path: &Path) -> bool {
    path.extension().and_then(|e| e.to_str()).is_some_and(|e| e.eq_ignore_ascii_case("gguf"))
}

/// Cohere Transcribe 2 가 받아 적는 언어 (모델 카드). 그 밖의 언어는 자동 감지에 맡기지 않고 오류로 알린다
const LANGUAGES: &[&str] = &["en", "fr", "de", "it", "es", "pt", "el", "nl", "pl", "ar", "vi", "zh", "ja", "ko"];

static LIB_DIR: OnceLock<PathBuf> = OnceLock::new();

/// `crispasr.dll` 이 있는 폴더 — 앱이 시작할 때 한 번 (정하지 않으면 환경 변수 `BADASUGI_CRISPASR_DIR`, 그다음 실행 파일 폴더)
pub fn set_lib_dir(dir: PathBuf) {
    let _ = LIB_DIR.set(dir);
}

fn lib_dir() -> PathBuf {
    if let Some(d) = LIB_DIR.get() {
        return d.clone();
    }
    if let Some(d) = std::env::var_os("BADASUGI_CRISPASR_DIR") {
        return d.into();
    }
    std::env::current_exe().ok().and_then(|p| p.parent().map(Path::to_path_buf)).unwrap_or_default()
}

const LIB_NAME: &str = if cfg!(windows) { "crispasr.dll" } else if cfg!(target_os = "macos") { "libcrispasr.dylib" } else { "libcrispasr.so" };

#[repr(C)]
struct Session {
    _p: [u8; 0],
}
#[repr(C)]
struct SessionResult {
    _p: [u8; 0],
}

/// `crispasr_open_params_v1` (abi_version 1 — 뒤쪽 v2 칸은 보지 않는다)
#[repr(C)]
struct OpenParams {
    abi_version: c_int,
    n_threads: c_int,
    use_gpu: c_int,
    verbosity: c_int,
    reserved: [c_int; 8],
}

struct Api {
    open: unsafe extern "C" fn(*const c_char, *const c_char, *const OpenParams) -> *mut Session,
    close: unsafe extern "C" fn(*mut Session),
    transcribe: unsafe extern "C" fn(*mut Session, *const c_float, c_int, *const c_char) -> *mut SessionResult,
    n_segments: unsafe extern "C" fn(*mut SessionResult) -> c_int,
    segment_text: unsafe extern "C" fn(*mut SessionResult, c_int) -> *const c_char,
    result_free: unsafe extern "C" fn(*mut SessionResult),
    /// 시험용 가짜 함수면 없다
    _lib: Option<Library>,
}

static API: OnceLock<std::result::Result<Api, String>> = OnceLock::new();

fn api() -> Result<&'static Api> {
    API.get_or_init(load).as_ref().map_err(|e| anyhow!("{e}"))
}

fn load() -> std::result::Result<Api, String> {
    let path = lib_dir().join(LIB_NAME);
    if !path.is_file() {
        return Err(format!("Cohere 엔진 파일({LIB_NAME})이 없습니다. 앱을 다시 설치해 주세요."));
    }
    // 같은 폴더의 ggml DLL 을 먼저 찾게 한다 (PATH 에 있는 다른 ggml 을 집지 않게)
    #[cfg(windows)]
    let lib = unsafe {
        use libloading::os::windows::{Library as WinLib, LOAD_LIBRARY_SEARCH_DEFAULT_DIRS, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR};
        WinLib::load_with_flags(&path, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS).map(Library::from)
    };
    #[cfg(not(windows))]
    let lib = unsafe { Library::new(&path) };
    let lib = lib.map_err(|e| {
        log::warn!("crispasr 불러오기 실패: {e}");
        // ggml-vulkan.dll 은 그래픽 드라이버의 vulkan-1.dll 이 있어야 불러와진다
        "Cohere 엔진을 불러오지 못했습니다. 그래픽 드라이버(Vulkan)가 설치돼 있는지 확인해 주세요.".to_string()
    })?;
    unsafe {
        macro_rules! sym {
            ($name:literal) => {
                *lib.get(concat!($name, "\0").as_bytes()).map_err(|e| format!("Cohere 엔진 파일이 맞지 않습니다 ({}: {e})", $name))?
            };
        }
        Ok(Api {
            open: sym!("crispasr_session_open_with_params"),
            close: sym!("crispasr_session_close"),
            transcribe: sym!("crispasr_session_transcribe_lang"),
            n_segments: sym!("crispasr_session_result_n_segments"),
            segment_text: sym!("crispasr_session_result_segment_text"),
            result_free: sym!("crispasr_session_result_free"),
            _lib: Some(lib),
        })
    }
}

/// GPU 로 열지 — 남은 그래픽 메모리가 모자라면 CPU 로 (모자란 채 열면 ggml 이 프로세스를 끝낼 수 있다)
pub fn use_gpu(model_path: &Path) -> bool {
    use super::gpu::{self, Choice};
    if !gpu::should_try() {
        return false;
    }
    let size = std::fs::metadata(model_path).map_or(0, |m| m.len());
    match gpu::pick_for_cohere(size) {
        Choice::Gpu(_) => true,
        Choice::Short(d) => {
            log::warn!("그래픽 메모리가 모자라 Cohere 를 CPU 로 엽니다: {} · 남은 메모리 {} · 모델 {}", d.name, gpu::gb(d.free), gpu::gb(size));
            false
        }
        Choice::NoDevice => false,
    }
}

pub struct CohereTranscriber {
    api: &'static Api,
    /// CPU 로 다시 여는 데 실패했으면 null
    session: *mut Session,
    path: PathBuf,
    threads: usize,
    on_gpu: bool,
}

// 세션은 한 번에 한 스레드만 쓴다 (&mut self) — 만든 스레드와 다른 스레드에서 써도 된다
unsafe impl Send for CohereTranscriber {}

/// GPU 로 열어 보고 안 되면 CPU 로 — (연 것, GPU 로 열었는지).
/// 그래픽 메모리는 잠깐 모자랄 수도 있어 whisper 와 달리 이번 실행 동안 GPU 를 접지는 않는다 (다음에 열 때 다시 재 본다)
fn gpu_or_cpu<T>(gpu: bool, mut open: impl FnMut(bool) -> Result<T>) -> Result<(T, bool)> {
    if gpu {
        match open(true) {
            Ok(s) => return Ok((s, true)),
            Err(e) => log::warn!("GPU 로 Cohere 를 열지 못해 CPU 로 다시 엽니다: {e}"),
        }
    }
    open(false).map(|s| (s, false))
}

impl CohereTranscriber {
    pub fn new(model_path: &Path, threads: usize, use_gpu: bool) -> Result<Self> {
        let api = api()?;
        if !model_path.is_file() {
            bail!("모델 파일이 없습니다: {}", model_path.display());
        }
        let (session, on_gpu) = gpu_or_cpu(use_gpu, |gpu| Self::open(api, model_path, threads, gpu))?;
        Ok(Self { api, session, path: model_path.to_path_buf(), threads, on_gpu })
    }

    fn open(api: &Api, model_path: &Path, threads: usize, use_gpu: bool) -> Result<*mut Session> {
        // ggml 은 Windows 에서 경로를 UTF-8 로 받아 넓은 문자로 바꿔 연다 (한글 사용자 폴더도 됨)
        let path = CString::new(model_path.to_string_lossy().as_bytes()).map_err(|_| anyhow!("모델 경로가 올바르지 않습니다"))?;
        let threads = if threads == 0 { std::thread::available_parallelism().map_or(4, |n| n.get().min(8)) } else { threads };
        let params = OpenParams {
            abi_version: 1,
            n_threads: threads as c_int,
            use_gpu: use_gpu as c_int,
            verbosity: 0,
            reserved: [0; 8],
        };
        let t = std::time::Instant::now();
        // 이름을 정해 열면 파일 형식 추측(fopen — 한글 경로를 못 연다)을 건너뛴다
        let session = unsafe { (api.open)(path.as_ptr(), c"cohere_v2".as_ptr(), &params) };
        if session.is_null() {
            bail!("Cohere 모델을 열지 못했습니다. 파일이 손상됐을 수 있으니 다시 내려받아 주세요.");
        }
        log::info!("Cohere 모델 열기 {}ms ({}, GPU {use_gpu})", t.elapsed().as_millis(), model_path.display());
        Ok(session)
    }

    /// 한 번 받아 적는다 — 실패하면 null
    fn run(&mut self, samples: &[f32], n: c_int, lang: &Option<CString>) -> *mut SessionResult {
        if self.session.is_null() {
            return std::ptr::null_mut();
        }
        unsafe { (self.api.transcribe)(self.session, samples.as_ptr(), n, lang.as_ref().map_or(std::ptr::null(), |l| l.as_ptr())) }
    }

    /// GPU 에서 받아 적지 못했다 (그래픽 메모리가 모자람 등) → 그래픽 메모리를 비우고 CPU 로 다시 연다
    fn fall_back_to_cpu(&mut self) -> Result<()> {
        log::warn!("GPU 에서 Cohere 가 받아 적지 못해 CPU 로 다시 엽니다");
        self.on_gpu = false;
        self.close();
        self.session = Self::open(self.api, &self.path, self.threads, false)?;
        Ok(())
    }

    fn close(&mut self) {
        let s = std::mem::replace(&mut self.session, std::ptr::null_mut());
        if !s.is_null() {
            unsafe { (self.api.close)(s) }
        }
    }
}

impl Drop for CohereTranscriber {
    fn drop(&mut self) {
        self.close();
    }
}

/// 요청 언어 → 모델에 줄 언어 코드. "auto" · 빈 값은 자동 감지(NULL)
fn language(lang: &str) -> Result<Option<CString>> {
    let l = lang.trim().to_ascii_lowercase();
    if l.is_empty() || l == "auto" {
        return Ok(None);
    }
    let base = l.split(['-', '_']).next().unwrap_or("");
    if !LANGUAGES.contains(&base) {
        bail!("Cohere 모델은 이 언어({lang})를 받아 적지 못합니다");
    }
    Ok(Some(CString::new(base).expect("ASCII")))
}

impl Transcriber for CohereTranscriber {
    fn transcribe(&mut self, req: &AsrRequest) -> Result<String> {
        if req.abort.is_some_and(|a| a()) {
            bail!("다시 받아 적기를 멈췄습니다");
        }
        if req.samples.is_empty() {
            return Ok(String::new());
        }
        let lang = language(req.language)?;
        let n = c_int::try_from(req.samples.len()).map_err(|_| anyhow!("소리가 너무 깁니다"))?;
        let mut r = self.run(req.samples, n, &lang);
        if r.is_null() && self.on_gpu {
            // 그 사이 멈추라고 했으면 CPU 로 다시 하지 않는다
            if req.abort.is_some_and(|a| a()) {
                bail!("다시 받아 적기를 멈췄습니다");
            }
            self.fall_back_to_cpu()?;
            r = self.run(req.samples, n, &lang);
        }
        if r.is_null() {
            bail!("Cohere 모델이 받아 적지 못했습니다");
        }
        let mut out = String::new();
        unsafe {
            for i in 0..(self.api.n_segments)(r) {
                let p = (self.api.segment_text)(r, i);
                if !p.is_null() {
                    let t = CStr::from_ptr(p).to_string_lossy();
                    let t = t.trim();
                    if !t.is_empty() {
                        if !out.is_empty() {
                            out.push(' ');
                        }
                        out.push_str(t);
                    }
                }
            }
            (self.api.result_free)(r);
        }
        // 받아 적는 도중에는 끊을 수 없다(CrispASR 에 중단 API 가 없음) — 그 사이 멈추라고 했으면 결과를 버리고
        // whisper 와 같이 오류로 돌려준다 (다시 받아 적기는 그 문장을 끝난 것으로 치지 않고 나중에 이어서 한다)
        if req.abort.is_some_and(|a| a()) {
            bail!("다시 받아 적기를 멈췄습니다");
        }
        Ok(out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gguf_files_go_to_cohere() {
        assert!(is_model(Path::new("C:/m/cohere-transcribe-2-nano-q8_0.GGUF")));
        assert!(!is_model(Path::new("C:/m/ggml-large-v3-turbo-q5_0.bin")));
        assert!(!is_model(Path::new("C:/m/gguf")));
    }

    #[test]
    fn a_gpu_that_cannot_open_the_model_falls_back_to_the_cpu() {
        let tried = std::cell::RefCell::new(Vec::new());
        let open = |ok_gpu: bool, ok_cpu: bool| {
            let tried = &tried;
            tried.borrow_mut().clear();
            move |gpu: bool| {
                tried.borrow_mut().push(gpu);
                if if gpu { ok_gpu } else { ok_cpu } { Ok(gpu) } else { bail!("열지 못함 (GPU {gpu})") }
            }
        };
        assert_eq!(gpu_or_cpu(true, open(true, true)).unwrap(), (true, true));
        assert_eq!(*tried.borrow(), [true]);
        assert_eq!(gpu_or_cpu(true, open(false, true)).unwrap(), (false, false));
        assert_eq!(*tried.borrow(), [true, false]);
        // GPU 를 쓰지 않기로 했으면 해 보지도 않는다
        assert_eq!(gpu_or_cpu(false, open(true, true)).unwrap(), (false, false));
        assert_eq!(*tried.borrow(), [false]);
        // 파일이 손상돼 어디서도 못 열면 CPU 쪽 오류를 알린다
        assert_eq!(gpu_or_cpu(true, open(false, false)).unwrap_err().to_string(), "열지 못함 (GPU false)");
    }

    /// 가짜 엔진: GPU 세션은 1, CPU 세션은 2. GPU 로는 열리지만 받아 적지 못한다 (그래픽 메모리가 모자랄 때처럼)
    mod fake {
        use super::*;
        pub static CALLS: parking_lot::Mutex<Vec<String>> = parking_lot::Mutex::new(Vec::new());
        fn log(s: String) {
            CALLS.lock().push(s);
        }
        unsafe extern "C" fn open(_: *const c_char, _: *const c_char, p: *const OpenParams) -> *mut Session {
            let gpu = unsafe { (*p).use_gpu } != 0;
            log(format!("open gpu={gpu}"));
            (if gpu { 1usize } else { 2 }) as *mut Session
        }
        unsafe extern "C" fn close(s: *mut Session) {
            log(format!("close {}", s as usize));
        }
        unsafe extern "C" fn transcribe(s: *mut Session, _: *const c_float, _: c_int, _: *const c_char) -> *mut SessionResult {
            log(format!("transcribe {}", s as usize));
            (if s as usize == 2 { 3usize } else { 0 }) as *mut SessionResult
        }
        unsafe extern "C" fn n_segments(_: *mut SessionResult) -> c_int {
            1
        }
        unsafe extern "C" fn segment_text(_: *mut SessionResult, _: c_int) -> *const c_char {
            c" 안녕하세요 ".as_ptr()
        }
        unsafe extern "C" fn result_free(_: *mut SessionResult) {}
        pub static API: Api = Api { open, close, transcribe, n_segments, segment_text, result_free, _lib: None };
    }

    #[test]
    fn a_gpu_that_cannot_transcribe_is_closed_and_the_sentence_done_on_the_cpu() {
        let path = Path::new("m.gguf");
        let session = CohereTranscriber::open(&fake::API, path, 1, true).unwrap();
        let mut t = CohereTranscriber { api: &fake::API, session, path: path.into(), threads: 1, on_gpu: true };
        let stopped = std::sync::atomic::AtomicBool::new(false);
        let abort = || stopped.swap(true, std::sync::atomic::Ordering::SeqCst);
        let req = AsrRequest { samples: &[0.1; 16], language: "ko", prompt: "", keywords: &[], context: "", preview: None, abort: None };
        // 받아 적는 사이 멈추라고 했으면 CPU 로 다시 열지 않는다
        assert!(t.transcribe(&AsrRequest { abort: Some(&abort), ..req }).is_err());
        assert_eq!(std::mem::take(&mut *fake::CALLS.lock()), ["open gpu=true", "transcribe 1"]);
        // GPU 를 먼저 닫아 메모리를 비우고, 같은 문장을 CPU 로 — 그 뒤로는 CPU 로만
        assert_eq!(t.transcribe(&req).unwrap(), "안녕하세요");
        assert_eq!(t.transcribe(&req).unwrap(), "안녕하세요");
        drop(t);
        assert_eq!(
            *fake::CALLS.lock(),
            ["transcribe 1", "close 1", "open gpu=false", "transcribe 2", "transcribe 2", "close 2"]
        );
    }

    #[test]
    fn language_codes() {
        assert_eq!(language("ko").unwrap().unwrap().to_str().unwrap(), "ko");
        assert_eq!(language("ko-KR").unwrap().unwrap().to_str().unwrap(), "ko");
        assert!(language("auto").unwrap().is_none());
        assert!(language("").unwrap().is_none());
        assert!(language("th").is_err());
    }
}
