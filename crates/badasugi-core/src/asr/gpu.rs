//! GPU 가속 (Vulkan 빌드) — 시작할 때 장치를 확인하고, 없거나 열지 못하면 CPU 로.
//!
//! 배포본은 whisper.cpp 를 Vulkan 과 함께 빌드한다(`--features vulkan`). GPU 가 있으면 저절로 쓰고, 설정에서 끌 수 있다.
//!
//! Vulkan 로더(`vulkan-1.dll`)는 그래픽 드라이버가 깔아 주므로 드라이버가 없는 PC(가상 머신 · 서버 · 기본 디스플레이
//! 드라이버)에는 없다. 실행 파일이 이것을 처음부터 불러오면 그런 PC 에서는 앱이 아예 뜨지 않으므로(API 엔진도 못 씀),
//! 처음 쓸 때 불러오게(`/DELAYLOAD`) 빌드하고, 그래도 못 찾으면 아래 실패 훅이 "Vulkan 을 열 수 없음" 만 돌려주는
//! 가짜 `vkGetInstanceProcAddr` 를 건넨다 → ggml 이 Vulkan 을 빼고(예외를 잡아 장치 없음으로) CPU 로만 연다.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::OnceLock;
use std::time::{Duration, Instant};

use parking_lot::Mutex;

static ENABLED: AtomicBool = AtomicBool::new(true);
/// GPU 로 열거나 돌리다 실패했다 — 이번 실행 동안은 CPU 로
static BROKEN: AtomicBool = AtomicBool::new(false);
/// GPU 장치를 찾지 못했다 (GPU · 드라이버 · Vulkan 없음) — 이번 실행 동안 다시 찾지 않는다
static NO_DEVICE: AtomicBool = AtomicBool::new(false);

pub fn mark_broken() {
    BROKEN.store(true, Ordering::SeqCst);
}

pub fn is_broken() -> bool {
    BROKEN.load(Ordering::SeqCst)
}

pub fn mark_no_device() {
    NO_DEVICE.store(true, Ordering::SeqCst);
}

/// 이번에 모델을 열 때 GPU 를 해 볼지 — 원하고, 실패한 적 없고, 장치가 없다고 확인되지 않았을 때.
/// 그래픽 메모리가 모자란 것은 여기 넣지 않는다 — 잠깐일 수 있어 모델을 열 때마다 [`pick`] 으로 다시 잰다.
pub fn should_try() -> bool {
    wanted() && !is_broken() && !NO_DEVICE.load(Ordering::SeqCst)
}

/// 설정 › 녹음 › GPU 가속 — 다음에 모델을 불러올 때부터
pub fn set_enabled(on: bool) {
    ENABLED.store(on, Ordering::SeqCst);
}

/// GPU 를 쓸지 (설정 · 환경 변수 `BADASUGI_GPU=0` 이면 끔). GPU 없이 빌드했으면 늘 false
pub fn wanted() -> bool {
    cfg!(feature = "vulkan") && ENABLED.load(Ordering::SeqCst) && std::env::var("BADASUGI_GPU").map_or(true, |v| v != "0")
}

/// 이 빌드가 GPU 를 쓸 수 있게 만들어졌는지
pub const BUILT_WITH_GPU: bool = cfg!(feature = "vulkan");

/// Vulkan 로더가 없어 가짜 함수로 막았는지 (진단 로그용)
pub fn loader_missing() -> bool {
    #[cfg(all(windows, feature = "vulkan"))]
    {
        delayload::MISSING.load(Ordering::SeqCst)
    }
    #[cfg(not(all(windows, feature = "vulkan")))]
    {
        false
    }
}

/// GPU 하나 (ggml 장치 목록에서 GPU · 내장 GPU 만 센 것)
#[derive(Debug, Clone, PartialEq)]
pub struct Device {
    /// GPU 만 센 순번 — whisper.cpp 의 `gpu_device`
    pub index: i32,
    /// "NVIDIA GeForce RTX 5060 Laptop GPU (Vulkan1)"
    pub name: String,
    /// 내장 GPU (메모리를 PC 와 나눠 쓴다)
    pub integrated: bool,
    /// 지금 더 쓸 수 있는 메모리 (바이트)
    pub free: u64,
}

/// 모델을 어디에 열지
#[derive(Debug, Clone, PartialEq)]
pub enum Choice {
    Gpu(Device),
    /// GPU 는 있지만 남은 메모리가 모자라다 (가장 나은 GPU)
    Short(Device),
    /// GPU 가 없다
    NoDevice,
}

const MB: u64 = 1024 * 1024;

/// 외장 GPU 를 내장보다 먼저, 같은 종류면 목록 순서대로
fn by_preference(devs: &[Device]) -> Vec<&Device> {
    let mut v: Vec<&Device> = devs.iter().collect();
    v.sort_by_key(|d| d.integrated);
    v
}

/// 메모리가 `need` 만큼 남은 GPU 중 가장 나은 것
fn choose(devs: &[Device], need: u64) -> Choice {
    let v = by_preference(devs);
    match (v.iter().find(|d| d.free >= need), v.first()) {
        (Some(d), _) => Choice::Gpu((*d).clone()),
        (None, Some(d)) => Choice::Short((*d).clone()),
        (None, None) => Choice::NoDevice,
    }
}

/// CrispASR(Cohere)는 장치를 스스로 고른다(외장 먼저, 남은 메모리는 보지 않음) — 그 장치에 들어갈 때만 GPU 로
#[cfg(any(feature = "cohere", test))]
fn choose_best_only(devs: &[Device], need: u64) -> Choice {
    match by_preference(devs).first() {
        Some(d) => choose(std::slice::from_ref(*d), need),
        None => Choice::NoDevice,
    }
}

/// 모델 파일 크기 → GPU 에 있어야 할 여유. 모델 + 계산용 메모리(모델이 클수록 큼) + 화면 · 다른 앱이 그사이 더 쓸 몫.
/// 모자라면 Vulkan 이 던지는 C++ 예외가 whisper.cpp 밖으로 나와 앱이 죽는 일이 있어(이슈 64) 넉넉히 잡는다.
/// 실측(2026-12-22, Intel 내장 GPU · 회의 음성 39초): turbo-q5_0 547MB → 최대 1,041MB, large-v3-q5_0 1,031MB → 1,820MB.
fn memory_needed(model_bytes: u64) -> u64 {
    model_bytes + model_bytes / 4 + 1024 * MB
}

/// whisper 모델을 열 GPU
pub fn pick(model_bytes: u64) -> Choice {
    pick_with(memory_needed(model_bytes), choose)
}

/// Cohere 모델을 GPU 로 열어도 되는지
#[cfg(feature = "cohere")]
pub fn pick_for_cohere(model_bytes: u64) -> Choice {
    pick_with(memory_needed(model_bytes), choose_best_only)
}

fn pick_with(need: u64, choose: fn(&[Device], u64) -> Choice) -> Choice {
    let c = choose(&devices(), need);
    if c == Choice::NoDevice {
        return c;
    }
    // 로컬 요약 AI 가 모델을 올리는 중이면 남은 메모리가 아직 넉넉해 보인다 — 다 올릴 때까지 잠깐 기다렸다 다시 잰다
    // (녹음은 그동안에도 쌓이고, 모델이 열리면 이어서 받아 적는다)
    let c = if wait_for_loading() { choose(&devices(), need) } else { c };
    if !matches!(c, Choice::Short(_)) || !MAKE_ROOM.get().is_some_and(|f| f()) {
        return c;
    }
    // 요약이 끝나 쉬고 있던 AI 를 내렸다 — 메모리가 돌아오기를 잠깐 기다린다
    let until = Instant::now() + Duration::from_secs(3);
    loop {
        std::thread::sleep(Duration::from_millis(250));
        let c = choose(&devices(), need);
        if !matches!(c, Choice::Short(_)) || Instant::now() >= until {
            return c;
        }
    }
}

/// 그래픽 메모리가 모자랄 때 앱이 비울 수 있는 것을 비우는 함수 — 비웠으면 true
static MAKE_ROOM: OnceLock<fn() -> bool> = OnceLock::new();

pub fn set_make_room(f: fn() -> bool) {
    let _ = MAKE_ROOM.set(f);
}

/// 다른 AI 가 모델을 올리는 중인 것 (몇 개, 마지막으로 시작한 때)
static LOADING: Mutex<(usize, Option<Instant>)> = Mutex::new((0, None));
/// 올리기를 이만큼까지만 기다린다 (첫 글자가 늦은 것은 긴 글을 읽는 중일 수도 있다)
const LOADING_WAIT: Duration = Duration::from_secs(15);

/// 이 PC 의 다른 AI(Ollama)가 모델을 올리는 동안 들고 있는다
pub struct LoadingGuard(());

pub fn other_ai_loading() -> LoadingGuard {
    let mut l = LOADING.lock();
    *l = (l.0 + 1, Some(Instant::now()));
    LoadingGuard(())
}

impl Drop for LoadingGuard {
    fn drop(&mut self) {
        LOADING.lock().0 -= 1;
    }
}

/// 올리는 중인 것이 있으면 끝나거나 [`LOADING_WAIT`] 가 지날 때까지 기다린다 — 기다렸으면 true
fn wait_for_loading() -> bool {
    let mut waited = false;
    loop {
        match *LOADING.lock() {
            (n, Some(at)) if n > 0 && at.elapsed() < LOADING_WAIT => {}
            _ => return waited,
        }
        if !waited {
            log::info!("요약 AI 가 모델을 올리는 중 — 그래픽 메모리를 재기 전에 기다림");
            waited = true;
        }
        std::thread::sleep(Duration::from_millis(200));
    }
}

/// 쓸 수 있는 GPU 들과 남은 메모리. 처음 부르면 ggml 이 장치를 찾는다(Vulkan 인스턴스를 만든다) — 수십~수백 ms.
pub fn devices() -> Vec<Device> {
    #[allow(unused_mut)]
    let mut out: Vec<Device> = Vec::new();
    #[cfg(feature = "vulkan")]
    unsafe {
        use whisper_rs::whisper_rs_sys as sys;
        let s = |p: *const std::os::raw::c_char| {
            if p.is_null() {
                String::new()
            } else {
                std::ffi::CStr::from_ptr(p).to_string_lossy().trim().to_string()
            }
        };
        // 시험용: 남은 메모리를 이 값(MB)으로 본다
        let fake = std::env::var("BADASUGI_GPU_FREE_MB").ok().and_then(|v| v.parse::<u64>().ok());
        for i in 0..sys::ggml_backend_dev_count() {
            let d = sys::ggml_backend_dev_get(i);
            let t = sys::ggml_backend_dev_type(d);
            let integrated = t == sys::ggml_backend_dev_type_GGML_BACKEND_DEVICE_TYPE_IGPU;
            if !integrated && t != sys::ggml_backend_dev_type_GGML_BACKEND_DEVICE_TYPE_GPU {
                continue;
            }
            let (name, desc) = (s(sys::ggml_backend_dev_name(d)), s(sys::ggml_backend_dev_description(d)));
            let (mut free, mut total) = (0usize, 0usize);
            sys::ggml_backend_dev_memory(d, &mut free, &mut total);
            let free = match fake {
                Some(mb) => mb * MB,
                None => free_now(free as u64, total as u64, integrated, crate::sysmem::adapter_used(&desc), crate::sysmem::available()),
            };
            out.push(Device {
                index: out.len() as i32,
                name: if desc.is_empty() { name } else { format!("{desc} ({name})") },
                integrated,
                free,
            });
        }
    }
    out
}

/// 정말 더 쓸 수 있는 메모리 — 드라이버가 말하는 값 · 다른 프로그램까지 합친 사용량 · PC 메모리 중 가장 빠듯한 것.
/// - 드라이버 값(예산)은 이 앱의 몫이라, 다른 프로그램(CUDA 로 도는 Ollama 등)이 쓰는 것을 다 빼지 않을 수 있다.
/// - Windows 는 그래픽 메모리도 커밋(실제 메모리 + 페이징 파일)으로 뒷받침한다. 내장 GPU 는 PC 메모리를 그대로 쓴다.
#[cfg(any(feature = "vulkan", test))]
fn free_now(free: u64, total: u64, integrated: bool, used: Option<u64>, sys: Option<crate::sysmem::Available>) -> u64 {
    // 예산보다 많이 쓰고 있으면 ggml 의 뺄셈이 넘쳐 전체보다 큰 수가 된다
    let mut f = if free > total { 0 } else { free };
    if let (false, Some(u)) = (integrated, used) {
        f = f.min(total.saturating_sub(u));
    }
    if let Some(s) = sys {
        f = f.min(s.commit);
        if integrated {
            f = f.min(s.physical);
        }
    }
    f
}

/// 바이트 → "1.2GB" (로그)
pub fn gb(bytes: u64) -> String {
    format!("{:.1}GB", bytes as f64 / (1024 * MB) as f64)
}

/// `vulkan-1.dll` 을 못 찾았을 때 (MSVC 지연 로드 실패 훅)
#[cfg(all(windows, feature = "vulkan"))]
pub(crate) mod delayload {
    use std::ffi::{c_char, c_void, CStr};
    use std::sync::atomic::{AtomicBool, Ordering};

    pub(crate) static MISSING: AtomicBool = AtomicBool::new(false);

    /// delayimp.h `DelayLoadProc`
    #[repr(C)]
    struct DelayLoadProc {
        import_by_name: i32,
        name_or_ordinal: *const c_char,
    }

    /// delayimp.h `DelayLoadInfo`
    #[repr(C)]
    pub struct DelayLoadInfo {
        cb: u32,
        pidd: *const c_void,
        ppfn: *mut *mut c_void,
        sz_dll: *const c_char,
        dlp: DelayLoadProc,
        hmod_cur: *mut c_void,
        pfn_cur: *mut c_void,
        last_error: u32,
    }

    const DLI_FAIL_LOAD_LIB: u32 = 3;
    const DLI_FAIL_GET_PROC: u32 = 4;
    /// VK_ERROR_INITIALIZATION_FAILED
    const VK_INIT_FAILED: i32 = -3;

    type Hook = unsafe extern "system" fn(u32, *const DelayLoadInfo) -> *mut c_void;

    /// 지연 로드 도우미(delayimp.lib)가 실패할 때 부르는 훅 — 우리가 정의하면 기본값(없음) 대신 이것을 쓴다
    #[no_mangle]
    #[used]
    pub static __pfnDliFailureHook2: Option<Hook> = Some(on_failure);

    #[link(name = "kernel32")]
    extern "system" {
        fn GetModuleHandleW(name: *const u16) -> *mut c_void;
    }

    unsafe fn is_vulkan(dll: *const c_char) -> bool {
        !dll.is_null() && unsafe { CStr::from_ptr(dll) }.to_bytes().eq_ignore_ascii_case(b"vulkan-1.dll")
    }

    unsafe extern "system" fn on_failure(notify: u32, info: *const DelayLoadInfo) -> *mut c_void {
        let Some(info) = (unsafe { info.as_ref() }) else {
            return std::ptr::null_mut();
        };
        if !unsafe { is_vulkan(info.sz_dll) } {
            return std::ptr::null_mut();
        }
        match notify {
            // 로더가 없다 → 아무 모듈(이 실행 파일)이나 돌려주면 도우미가 거기서 함수를 찾다 실패해 아래로 온다
            DLI_FAIL_LOAD_LIB => {
                MISSING.store(true, Ordering::SeqCst);
                unsafe { GetModuleHandleW(std::ptr::null()) }
            }
            DLI_FAIL_GET_PROC => {
                MISSING.store(true, Ordering::SeqCst);
                let by_name = info.dlp.import_by_name != 0 && !info.dlp.name_or_ordinal.is_null();
                if by_name && unsafe { CStr::from_ptr(info.dlp.name_or_ordinal) }.to_bytes() == b"vkGetInstanceProcAddr" {
                    get_instance_proc_addr as *mut c_void
                } else {
                    fail as *mut c_void
                }
            }
            _ => std::ptr::null_mut(),
        }
    }

    /// 가짜 `vkGetInstanceProcAddr` — 버전 묻기만 "초기화 실패" 로 답하고 나머지는 없음
    pub(crate) unsafe extern "system" fn get_instance_proc_addr(_instance: *mut c_void, name: *const c_char) -> *mut c_void {
        if !name.is_null() && unsafe { CStr::from_ptr(name) }.to_bytes() == b"vkEnumerateInstanceVersion" {
            enumerate_instance_version as *mut c_void
        } else {
            std::ptr::null_mut()
        }
    }

    /// 가짜 `vkEnumerateInstanceVersion` — ggml 은 이것이 실패하면 예외를 잡아 Vulkan 장치 없이 간다
    pub(crate) unsafe extern "system" fn enumerate_instance_version(_version: *mut u32) -> i32 {
        VK_INIT_FAILED
    }

    /// 그 밖의 Vulkan 함수 (부를 일이 없지만 혹시 불리면 실패만)
    unsafe extern "system" fn fail() -> i32 {
        VK_INIT_FAILED
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn missing_loader_gets_a_stub_that_refuses_vulkan() {
            let dll = c"vulkan-1.dll";
            let proc_name = c"vkGetInstanceProcAddr";
            let info = DelayLoadInfo {
                cb: std::mem::size_of::<DelayLoadInfo>() as u32,
                pidd: std::ptr::null(),
                ppfn: std::ptr::null_mut(),
                sz_dll: dll.as_ptr(),
                dlp: DelayLoadProc { import_by_name: 1, name_or_ordinal: proc_name.as_ptr() },
                hmod_cur: std::ptr::null_mut(),
                pfn_cur: std::ptr::null_mut(),
                last_error: 0,
            };
            unsafe {
                assert!(!on_failure(DLI_FAIL_LOAD_LIB, &info).is_null(), "모듈 대신 이 실행 파일");
                let gipa = on_failure(DLI_FAIL_GET_PROC, &info);
                assert_eq!(gipa, get_instance_proc_addr as *mut c_void);
                let ver = get_instance_proc_addr(std::ptr::null_mut(), c"vkEnumerateInstanceVersion".as_ptr());
                assert_eq!(ver, enumerate_instance_version as *mut c_void);
                assert!(get_instance_proc_addr(std::ptr::null_mut(), c"vkCreateInstance".as_ptr()).is_null());
                let mut v = 0u32;
                assert_eq!(enumerate_instance_version(&mut v), VK_INIT_FAILED);
                // 다른 DLL 의 실패는 건드리지 않는다
                let other = DelayLoadInfo { sz_dll: c"other.dll".as_ptr(), ..info };
                assert!(on_failure(DLI_FAIL_LOAD_LIB, &other).is_null());
            }
            assert!(MISSING.load(Ordering::SeqCst));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn dev(index: i32, integrated: bool, free_mb: u64) -> Device {
        Device { index, name: format!("gpu{index}"), integrated, free: free_mb * MB }
    }

    #[test]
    fn discrete_gpu_comes_before_the_integrated_one() {
        let devs = [dev(0, true, 12_000), dev(1, false, 7_000)];
        assert_eq!(choose(&devs, 1_500 * MB), Choice::Gpu(devs[1].clone()));
    }

    #[test]
    fn a_full_gpu_is_not_used() {
        // 외장이 차 있으면 내장, 둘 다 모자라면 CPU
        let devs = [dev(0, true, 12_000), dev(1, false, 700)];
        assert_eq!(choose(&devs, 1_500 * MB), Choice::Gpu(devs[0].clone()));
        assert_eq!(choose(&devs, 13_000 * MB), Choice::Short(devs[1].clone()));
        assert_eq!(choose(&[], 1), Choice::NoDevice);
        // Cohere 는 스스로 외장을 고르므로 내장에 자리가 있어도 소용없다
        assert_eq!(choose_best_only(&devs, 1_500 * MB), Choice::Short(devs[1].clone()));
        assert_eq!(choose_best_only(&devs, 500 * MB), Choice::Gpu(devs[1].clone()));
    }

    #[test]
    fn room_is_asked_for_beyond_what_the_models_used() {
        // 실측 최대 사용량보다 300MB 넘게 여유
        assert!(memory_needed(547 * MB) > (1_041 + 300) * MB);
        assert!(memory_needed(1_031 * MB) > (1_820 + 300) * MB);
        // 8GB 그래픽 카드가 비어 있으면 가장 큰 모델도 GPU 로
        assert!(memory_needed(3_100 * MB) < 7_000 * MB);
    }

    #[test]
    fn free_memory_is_the_tightest_of_all_views() {
        let sys = |physical: u64, commit: u64| Some(crate::sysmem::Available { physical, commit });
        // 드라이버는 7GB 남았다고 하지만 다른 프로그램이 6GB 를 쓰고 있다
        assert_eq!(free_now(7_000, 8_000, false, Some(6_000), sys(3_000, 20_000)), 2_000);
        // 외장은 실제 메모리가 적어도 되지만 커밋은 있어야 한다
        assert_eq!(free_now(7_000, 8_000, false, None, sys(3_000, 900)), 900);
        // 내장은 PC 메모리를 그대로 쓴다 (전용 사용량은 보지 않는다)
        assert_eq!(free_now(7_000, 8_000, true, Some(8_000), sys(3_000, 20_000)), 3_000);
        // 예산을 넘겨 써서 뺄셈이 넘친 값
        assert_eq!(free_now(u64::MAX - 5, 8_000, false, None, None), 0);
    }

    #[test]
    fn waits_only_while_another_ai_is_loading() {
        assert!(!wait_for_loading());
        let g = other_ai_loading();
        let t = std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(300));
            drop(g);
        });
        assert!(wait_for_loading());
        t.join().unwrap();
        assert!(!wait_for_loading());
    }

    #[test]
    fn no_device_stops_trying_the_gpu_for_this_run() {
        set_enabled(true);
        assert_eq!(should_try(), BUILT_WITH_GPU && std::env::var("BADASUGI_GPU").map_or(true, |v| v != "0"));
        mark_no_device();
        assert!(!should_try(), "장치가 없다고 확인되면 다시 찾지 않는다 (CPU 모델을 그대로 다시 씀)");
        assert!(!is_broken(), "장치가 없는 것은 실패가 아니다 (스모크 점검)");
    }
}
