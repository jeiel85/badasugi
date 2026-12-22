//! 남은 메모리 재기 — 모델을 GPU 에 올려도 되는지 정할 때 쓴다 ([`crate::asr::gpu`]). Windows 만, 못 재면 없음.

/// PC 에 남은 메모리 (바이트)
#[derive(Debug, Clone, Copy)]
pub struct Available {
    /// 실제 메모리(RAM)
    pub physical: u64,
    /// 커밋 — 실제 메모리 + 페이징 파일
    pub commit: u64,
}

pub fn available() -> Option<Available> {
    #[cfg(windows)]
    unsafe {
        use windows_sys::Win32::System::SystemInformation::{GlobalMemoryStatusEx, MEMORYSTATUSEX};
        let mut m: MEMORYSTATUSEX = std::mem::zeroed();
        m.dwLength = std::mem::size_of::<MEMORYSTATUSEX>() as u32;
        if GlobalMemoryStatusEx(&mut m) != 0 {
            return Some(Available { physical: m.ullAvailPhys, commit: m.ullAvailPageFile });
        }
    }
    None
}

/// 이 이름의 그래픽 카드에서 모든 프로그램이 쓰고 있는 전용 메모리 (작업 관리자의 '전용 GPU 메모리' 와 같은 카운터)
pub fn adapter_used(description: &str) -> Option<u64> {
    #[cfg(windows)]
    {
        let (high, low) = luid_of(description)?;
        dedicated_usage(&format!("\\GPU Adapter Memory(luid_0x{high:08X}_0x{low:08X}_phys_0)\\Dedicated Usage"))
    }
    #[cfg(not(windows))]
    {
        let _ = description;
        None
    }
}

#[cfg(windows)]
fn luid_of(description: &str) -> Option<(u32, u32)> {
    use windows::Win32::Graphics::Dxgi::{CreateDXGIFactory1, IDXGIFactory1};
    unsafe {
        let f: IDXGIFactory1 = CreateDXGIFactory1().ok()?;
        (0..).map_while(|i| f.EnumAdapters1(i).ok()).filter_map(|a| a.GetDesc1().ok()).find_map(|d| {
            let len = d.Description.iter().position(|&c| c == 0).unwrap_or(d.Description.len());
            let name = String::from_utf16_lossy(&d.Description[..len]);
            (name.trim() == description.trim()).then_some((d.AdapterLuid.HighPart as u32, d.AdapterLuid.LowPart))
        })
    }
}

#[cfg(windows)]
fn dedicated_usage(counter: &str) -> Option<u64> {
    use windows_sys::Win32::System::Performance::{
        PdhAddEnglishCounterW, PdhCloseQuery, PdhCollectQueryData, PdhGetFormattedCounterValue, PdhOpenQueryW, PDH_FMT_COUNTERVALUE,
        PDH_FMT_LARGE,
    };
    let path: Vec<u16> = counter.encode_utf16().chain([0]).collect();
    unsafe {
        let mut query = std::mem::zeroed();
        if PdhOpenQueryW(std::ptr::null(), 0, &mut query) != 0 {
            return None;
        }
        let mut c = std::mem::zeroed();
        let mut v: PDH_FMT_COUNTERVALUE = std::mem::zeroed();
        let ok = PdhAddEnglishCounterW(query, path.as_ptr(), 0, &mut c) == 0
            && PdhCollectQueryData(query) == 0
            && PdhGetFormattedCounterValue(c, PDH_FMT_LARGE, std::ptr::null_mut(), &mut v) == 0;
        PdhCloseQuery(query);
        (ok && v.CStatus == 0).then(|| v.Anonymous.largeValue.max(0) as u64)
    }
}

#[cfg(all(test, windows))]
mod tests {
    use super::*;

    #[test]
    fn reads_this_pc() {
        let a = available().unwrap();
        assert!(a.physical > 0 && a.commit > 0);
        assert_eq!(adapter_used("없는 그래픽 카드"), None);
    }
}
