//! whisper 와 Cohere(CrispASR)를 한 프로세스에서 번갈아 돌려 본다 — 둘 다 GPU(Vulkan)를 쓸 때 서로 방해하지 않는지.
//!
//! ```text
//! set BADASUGI_CRISPASR_DIR=<crispasr.dll 폴더>
//! cargo run --release --features vulkan,cohere --example cohere -- <whisper.bin> <cohere.gguf> <16kHz 모노.wav>...
//! ```

use std::path::PathBuf;
use std::time::Instant;

use badasugi_core::asr::{self, AsrRequest, EngineConfig};

fn main() -> anyhow::Result<()> {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info")).init();
    let args: Vec<String> = std::env::args().skip(1).collect();
    anyhow::ensure!(args.len() >= 3, "사용: <whisper.bin> <cohere.gguf> <wav>...");
    let engine = |p: &str| EngineConfig::Local {
        model_path: PathBuf::from(p),
        threads: 0,
        beam_size: 1,
    };
    let clips: Vec<(String, Vec<f32>)> = args[2..]
        .iter()
        .map(|f| {
            let mut r = hound::WavReader::open(f)?;
            let s = r.spec();
            anyhow::ensure!(s.sample_rate == 16_000 && s.channels == 1, "{f}: 16kHz 모노만");
            let v: Vec<f32> = match s.sample_format {
                hound::SampleFormat::Float => r.samples::<f32>().collect::<Result<_, _>>()?,
                hound::SampleFormat::Int => r.samples::<i16>().map(|x| x.map(|x| x as f32 / 32768.0)).collect::<Result<_, _>>()?,
            };
            Ok((f.clone(), v))
        })
        .collect::<anyhow::Result<_>>()?;

    // whisper → Cohere → whisper → Cohere: 모델을 둘 다 연 채로 번갈아 (다시 받아 적기 중 녹음이 끼는 경우와 같다)
    let t = Instant::now();
    let mut w = asr::create(&engine(&args[0]))?;
    eprintln!("whisper 열기 {}ms · {:?}", t.elapsed().as_millis(), asr::local_device());
    let t = Instant::now();
    let mut c = asr::create(&engine(&args[1]))?;
    eprintln!("Cohere 열기 {}ms", t.elapsed().as_millis());
    for round in 0..2 {
        for (name, tr) in [("whisper", &mut w), ("cohere", &mut c)] {
            for (f, samples) in &clips {
                let req = AsrRequest {
                    samples,
                    language: "ko",
                    prompt: "",
                    keywords: &[],
                    context: "",
                    preview: None,
                    abort: None,
                };
                let t = Instant::now();
                let text = tr.transcribe(&req)?;
                println!("[{round}] {name:<7} {:>5}ms {} | {text}", t.elapsed().as_millis(), short(f));
            }
        }
    }
    drop(c);
    // Cohere 를 닫은 뒤에도 whisper 가 그대로 도는지
    let (f, samples) = &clips[0];
    let req = AsrRequest {
        samples,
        language: "ko",
        prompt: "",
        keywords: &[],
        context: "",
        preview: None,
        abort: None,
    };
    println!("[닫은 뒤] whisper {} | {}", short(f), w.transcribe(&req)?);
    Ok(())
}

fn short(f: &str) -> &str {
    f.rsplit(['/', '\\']).next().unwrap_or(f)
}
