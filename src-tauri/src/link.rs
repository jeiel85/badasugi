//! 휴대폰 연결 — 받아쓰기 휴대폰 앱이 QR 로 이 PC 를 등록하고, 녹음을 보내 PC 가 받아 적게 한다 (docs/LINK.md)
//!
//! - **켤 때만 듣는다**: 설정 › 일반 › 휴대폰 연결을 켜면 `link_port`(기본 47821)에서 HTTPS 로 듣는다. 끄면 닫는다.
//! - **TLS + 지문 고정**: 처음 켤 때 이 PC 만의 자체 서명 인증서를 만들어 설정 폴더에 둔다. QR 에 인증서 SHA-256 을
//!   넣어 휴대폰은 그 인증서만 믿는다 (같은 망의 다른 기기가 가로채지 못하게).
//! - **Tailscale 에서만 듣는다**: 이 PC 의 Tailscale 주소에만 포트를 연다. 카페 · 회사 Wi-Fi 의 다른 기기에는 포트가
//!   아예 보이지 않는다. Tailscale 이 꺼져 있으면 닫혀 있다가 켜지면 연다. QR · 설정 화면에도 그 주소만 넣는다.
//! - **붙잡고 늘어지기 막기**: 한꺼번에 받는 연결 수 · 요청을 기다리는 시간 · 남길 디스크 공간에 한도를 둔다.
//! - **QR 일회용 코드 → 기기 토큰**: QR 코드는 5분 · 한 번만 쓰고, 새 QR 을 만들면 이전 것은 무효. 5분에 10번 틀리면
//!   새 QR 을 만들 때까지 잠근다. 등록하면 256bit 토큰을 주고 PC 는 그 SHA-256 만 `link.json` 에 둔다.
//! - **받은 녹음**: `phone-inbox/<받은 번호>/<원래 이름>` 에 다 받은 뒤에야 옮겨 놓고, 녹음 폴더 지켜보기 워커(watch.rs)가
//!   녹음 · 다른 받아쓰기가 없을 때 차례로 받아 적고 요약까지 한다. 진행은 `GET /api/v1/uploads` 로 휴대폰이 본다.

use std::collections::VecDeque;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};

use base64::Engine as _;
use bytes::Bytes;
use http_body_util::{BodyExt, Full};
use hyper::body::Incoming;
use hyper::{Method, Request, Response, StatusCode};
use parking_lot::Mutex;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tauri::{AppHandle, Emitter, Manager};

use crate::AppState;

pub const DEFAULT_PORT: u16 = 47821;
/// 프로토콜 판 — 휴대폰 앱이 이보다 높은 판을 요구하면 PC 를 업데이트하라고 안내한다
pub const PROTOCOL: u32 = 1;
/// QR 에 넣는 주소 — 앱이 없는 휴대폰 카메라로 찍으면 설치 안내 페이지가 열린다 (앱은 `#` 뒤만 읽는다)
const PAIR_URL: &str = "https://jeiel85.github.io/badasugi/pair.html";
const CODE_TTL: Duration = Duration::from_secs(5 * 60);
const MAX_FAILS: usize = 10;
/// 녹음 한 개의 최대 크기 (휴대폰 녹음 몇 시간 분량)
const MAX_UPLOAD: u64 = 2 * 1024 * 1024 * 1024;
/// 녹음을 받고도 디스크에 이만큼은 남긴다 (받은 녹음이 디스크를 다 채워 PC 가 멈추지 않게)
const KEEP_FREE: u64 = 2 * 1024 * 1024 * 1024;
/// 한꺼번에 열어 두는 연결 수 — 넘치면 바로 끊는다 (휴대폰 한 대는 두세 개면 된다)
const MAX_CONNS: usize = 32;
/// 요청 머리글을 기다리는 시간 (쉬는 연결도 이만큼 지나면 닫는다 — 휴대폰은 다음 요청 때 새로 잇는다)
const HEADER_TIMEOUT: Duration = Duration::from_secs(30);
/// 작은 요청(등록 · 이름 · 알림)의 본문을 다 받을 때까지
const BODY_TIMEOUT: Duration = Duration::from_secs(15);
/// 녹음을 받다가 이만큼 아무것도 오지 않으면 그만 받는다
const UPLOAD_STALL: Duration = Duration::from_secs(60);
/// Tailscale 이 켜지고 꺼졌는지 · 주소가 바뀌었는지 보는 간격
const ADDR_CHECK: Duration = Duration::from_secs(5);
/// 마지막 접속 시각은 이만큼 지나야 다시 저장한다 (휴대폰이 몇 초마다 물어도 디스크를 덜 쓰게)
const SEEN_SAVE_EVERY: Duration = Duration::from_secs(5 * 60);

// ───────────────────────── 기억 (link.json) ─────────────────────────

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Device {
    pub id: String,
    /// 휴대폰이 알려 준 이름 (기종 — 예: samsung SM-S921N)
    pub name: String,
    /// PC 에서 붙인 별명 — 비어 있으면 `name` 을 쓴다. 같은 휴대폰을 다시 등록해도 남는다
    pub alias: String,
    pub platform: String,
    /// 기기 토큰의 SHA-256 (hex) — 토큰 자체는 두지 않는다
    pub token_sha256: String,
    pub paired_at: String,
    pub last_seen: String,
    /// 휴대폰이 등록한 푸시 구독 (ntfy 엔드포인트 · 공개키) — 없으면 알림을 보내지 않는다
    #[serde(skip_serializing_if = "Option::is_none")]
    pub push: Option<crate::push::PushSub>,
}

impl Device {
    /// 화면 · 기록에 보일 이름 — 별명이 있으면 별명
    pub fn label(&self) -> &str {
        if self.alias.is_empty() { &self.name } else { &self.alias }
    }
}

/// 별명 다듬기 — 앞뒤 공백 · 제어 문자를 빼고 60자까지 (비면 별명을 지운다)
fn clean_alias(raw: &str) -> String {
    raw.trim().chars().filter(|c| !c.is_control()).take(60).collect::<String>().trim().to_string()
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct Book {
    /// 이 PC 의 연결 번호 (휴대폰이 같은 PC 인지 알아보는 데)
    pc_id: String,
    /// 이 PC 의 별명 — 비어 있으면 컴퓨터 이름. PC 설정에서도, 연결한 휴대폰에서도 바꾼다 (모든 휴대폰 · 알림이 같은 이름)
    pc_alias: String,
    devices: Vec<Device>,
    /// 마지막으로 보낸 알림의 순번 — [`Book::next_seq`]
    notice_seq: i64,
}

/// 이름을 바꾸는 요청 (휴대폰 → PC, `POST /api/v1/names`) — 없는 칸은 그대로, 빈 값은 별명을 지운다
#[derive(Debug, Default, Deserialize)]
#[serde(default)]
struct NamesReq {
    /// 이 PC 의 이름
    pc: Option<String>,
    /// 요청한 휴대폰의 이름
    device: Option<String>,
}

impl Book {
    /// 휴대폰 · 알림에 보일 이 PC 의 이름
    fn pc_label(&self) -> String {
        if self.pc_alias.is_empty() { host_name() } else { self.pc_alias.clone() }
    }

    /// 다음 알림의 순번 — PC 시계가 뒤로 가도 늘 커진다. 시각에서 시작해, 저장하지 못한 채 다시 켜도 대개 이어서 커진다
    fn next_seq(&mut self, now_ms: i64) -> i64 {
        self.notice_seq = now_ms.max(self.notice_seq + 1);
        self.notice_seq
    }

    /// 이 PC 의 별명을 바꾼다 — 컴퓨터 이름과 같으면 별명을 두지 않는다. 바뀌었으면 true
    fn rename_pc(&mut self, raw: &str) -> bool {
        let alias = clean_alias(raw);
        let alias = if alias == host_name() { String::new() } else { alias };
        let changed = self.pc_alias != alias;
        self.pc_alias = alias;
        changed
    }

    /// 휴대폰의 별명을 바꾼다 — 휴대폰이 알려 준 이름과 같으면 별명을 두지 않는다. 바뀌었으면 Some(true), 없는 휴대폰이면 None
    fn rename_device(&mut self, id: &str, raw: &str) -> Option<bool> {
        let d = self.devices.iter_mut().find(|d| d.id == id)?;
        let alias = clean_alias(raw);
        let alias = if alias == d.name { String::new() } else { alias };
        let changed = d.alias != alias;
        d.alias = alias;
        Some(changed)
    }

    /// 휴대폰이 보낸 이름 바꾸기 — 무엇이든 바뀌었으면 true
    fn apply_names(&mut self, device_id: &str, req: &NamesReq) -> bool {
        let mut changed = false;
        if let Some(pc) = &req.pc {
            changed |= self.rename_pc(pc);
        }
        if let Some(dev) = &req.device {
            changed |= self.rename_device(device_id, dev).unwrap_or(false);
        }
        changed
    }

    fn save(&self, path: &Path) {
        let r = (|| -> anyhow::Result<()> {
            if let Some(dir) = path.parent() {
                std::fs::create_dir_all(dir)?;
            }
            let tmp = path.with_extension("json.tmp");
            std::fs::write(&tmp, serde_json::to_vec_pretty(self)?)?;
            std::fs::rename(tmp, path)?;
            Ok(())
        })();
        if let Err(e) = r {
            log::warn!("휴대폰 연결 기억(link.json)을 저장하지 못함: {e}");
        }
    }
}

struct Pairing {
    code_sha256: [u8; 32],
    expires: Instant,
}

struct Running {
    port: u16,
    stop: tokio::sync::watch::Sender<bool>,
}

#[derive(Default)]
struct Inner {
    book: Book,
    pairing: Option<Pairing>,
    fails: VecDeque<Instant>,
    running: Option<Running>,
    problem: Option<String>,
    /// 기기 id → 마지막으로 저장한 접속 시각
    seen_saved: std::collections::HashMap<String, Instant>,
}

pub struct Link {
    book_path: PathBuf,
    cert_dir: PathBuf,
    inbox: PathBuf,
    inner: Mutex<Inner>,
}

impl Link {
    pub fn load(config_dir: &Path) -> Self {
        let book_path = config_dir.join("link.json");
        let mut book: Book = crate::settings::load_json_or_default(&book_path);
        if book.pc_id.is_empty() {
            book.pc_id = hex::encode(random::<8>());
            book.save(&book_path);
        }
        Self {
            book_path,
            cert_dir: config_dir.to_path_buf(),
            inbox: config_dir.join("phone-inbox"),
            inner: Mutex::new(Inner { book, ..Default::default() }),
        }
    }

    pub fn inbox(&self) -> &Path {
        &self.inbox
    }
}

/// 휴대폰 연결을 켰으면 받은 편지함 (녹음 폴더 지켜보기 워커가 함께 받아 적는다)
pub fn inbox_if_on(app: &AppHandle) -> Option<PathBuf> {
    let on = app.state::<AppState>().settings.lock().link_enabled;
    on.then(|| app.try_state::<Link>().map(|l| l.inbox.clone())).flatten()
}

/// 받다 만 녹음(앱이 받는 사이 꺼짐)을 지운다
fn clean_partial(inbox: &Path) {
    let Ok(rd) = std::fs::read_dir(inbox) else {
        return;
    };
    for e in rd.flatten() {
        if e.file_name().to_string_lossy().starts_with(".part-") {
            let _ = std::fs::remove_dir_all(e.path());
        }
    }
}

fn random<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    getrandom::getrandom(&mut b).expect("OS 난수를 읽지 못함");
    b
}

fn sha256(b: &[u8]) -> [u8; 32] {
    Sha256::digest(b).into()
}

/// 고정 시간 비교 (맞는 앞자리 수로 코드를 맞혀 가지 못하게)
fn same(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

fn now_str() -> String {
    chrono::Local::now().format("%Y-%m-%d %H:%M").to_string()
}

fn b64url(b: &[u8]) -> String {
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(b)
}

// ───────────────────────── 인증서 ─────────────────────────

struct Cert {
    der: Vec<u8>,
    key_der: Vec<u8>,
}

impl Cert {
    fn fingerprint(&self) -> String {
        hex::encode(sha256(&self.der))
    }
}

/// 이 PC 의 자체 서명 인증서 — 없으면 만든다 (지문이 바뀌면 휴대폰을 다시 등록해야 하므로 지우지 않는다)
fn load_or_make_cert(dir: &Path) -> anyhow::Result<Cert> {
    let cp = dir.join("link-cert.der");
    let kp = dir.join("link-key.der");
    if let (Ok(der), Ok(key_der)) = (std::fs::read(&cp), std::fs::read(&kp)) {
        if !der.is_empty() && !key_der.is_empty() {
            return Ok(Cert { der, key_der });
        }
    }
    let ck = rcgen::generate_simple_self_signed(vec!["badasugi.local".to_string()])?;
    let der = ck.cert.der().to_vec();
    let key_der = ck.key_pair.serialize_der();
    std::fs::create_dir_all(dir)?;
    std::fs::write(&kp, &key_der)?;
    std::fs::write(&cp, &der)?;
    log::info!("휴대폰 연결 인증서를 새로 만듦");
    Ok(Cert { der, key_der })
}

// ───────────────────────── 켜고 끄기 ─────────────────────────

/// 설정대로 서버를 켜거나 끈다 (시작할 때 · 설정을 저장할 때)
pub fn apply(app: &AppHandle) {
    let (enabled, port) = {
        let st = app.state::<AppState>();
        let s = st.settings.lock();
        (s.link_enabled, s.link_port)
    };
    let link = app.state::<Link>();
    let mut i = link.inner.lock();
    let running_port = i.running.as_ref().map(|r| r.port);
    if enabled && running_port == Some(port) {
        return;
    }
    if let Some(r) = i.running.take() {
        let _ = r.stop.send(true);
        log::info!("휴대폰 연결 닫음 (포트 {})", r.port);
    }
    i.problem = None;
    if !enabled {
        i.pairing = None;
        return;
    }
    clean_partial(&link.inbox);
    match start(app, &link.cert_dir, port) {
        Ok(stop) => {
            i.running = Some(Running { port, stop });
            log::info!("휴대폰 연결 켬 (포트 {port})");
        }
        Err(e) => {
            log::warn!("휴대폰 연결을 켜지 못함: {e}");
            i.problem = Some(e);
        }
    }
}

fn start(app: &AppHandle, cert_dir: &Path, port: u16) -> Result<tokio::sync::watch::Sender<bool>, String> {
    let cert = load_or_make_cert(cert_dir).map_err(|e| format!("인증서를 만들지 못했어요 ({e})"))?;
    let config = rustls::ServerConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_safe_default_protocol_versions()
        .map_err(|e| e.to_string())?
        .with_no_client_auth()
        .with_single_cert(
            vec![rustls::pki_types::CertificateDer::from(cert.der.clone())],
            rustls::pki_types::PrivateKeyDer::Pkcs8(cert.key_der.clone().into()),
        )
        .map_err(|e| format!("인증서를 쓰지 못했어요 ({e})"))?;
    let acceptor = tokio_rustls::TlsAcceptor::from(Arc::new(config));
    // 포트를 먼저 잡아 본다 — 다른 프로그램이 쓰고 있으면 설정 화면에 바로 알린다
    let first = match listen_addr() {
        Some(ip) => match bind(ip, port) {
            Ok(l) => Some((ip, l)),
            // 부팅 직후처럼 Tailscale 주소가 아직 준비되지 않았으면 준비될 때까지 다시 해 본다 (listen)
            Err(e) if e.kind() == std::io::ErrorKind::AddrNotAvailable => None,
            Err(e) => return Err(bind_problem(port, &e)),
        },
        None => {
            log::warn!("휴대폰 연결: {}", no_tailscale());
            None
        }
    };
    let (stop_tx, stop_rx) = tokio::sync::watch::channel(false);
    let app = app.clone();
    let problems = app.clone();
    let on_problem = move |p: Option<String>| problems.state::<Link>().inner.lock().problem = p;
    let on_conn = move |tcp: tokio::net::TcpStream, peer: SocketAddr, slot, mut conn_stop: tokio::sync::watch::Receiver<bool>| {
        // Tailscale 주소로만 듣지만, 보낸 쪽도 Tailscale 기기(또는 이 PC)인지 한 번 더 본다
        if !in_tailnet(&peer.ip()) {
            return;
        }
        let acceptor = acceptor.clone();
        let app = app.clone();
        // 연결을 끄거나 포트를 바꾸면 이미 열린 연결(keep-alive)도 끊는다 — 받다 만 녹음(.part-)은 다음 시작 때 지운다
        tokio::spawn(async move {
            let _slot = slot; // 연결이 끝나면 자리를 돌려준다
            let tls = tokio::select! {
                _ = conn_stop.changed() => return,
                t = tokio::time::timeout(Duration::from_secs(15), acceptor.accept(tcp)) => match t {
                    Ok(Ok(t)) => t,
                    _ => return,
                },
            };
            let svc = hyper::service::service_fn(move |req| {
                let app = app.clone();
                async move { Ok::<_, std::convert::Infallible>(handle(app, req, peer).await) }
            });
            let conn = http(HEADER_TIMEOUT).serve_connection(hyper_util::rt::TokioIo::new(tls), svc);
            tokio::select! {
                _ = conn => {}
                _ = conn_stop.changed() => {}
            }
        });
    };
    tauri::async_runtime::spawn(listen(port, first, listen_addr, ADDR_CHECK, stop_rx, on_problem, on_conn));
    Ok(stop_tx)
}

/// HTTP 서버 설정 — 머리글을 끝내 보내지 않는 연결은 `header_timeout` 뒤에 끊는다
fn http(header_timeout: Duration) -> hyper::server::conn::http1::Builder {
    let mut b = hyper::server::conn::http1::Builder::new();
    b.timer(hyper_util::rt::TokioTimer::new()).header_read_timeout(header_timeout);
    b
}

/// 그 주소 하나에만 포트를 연다 (0.0.0.0 으로 열면 공용 Wi-Fi 의 다른 기기도 닿는다)
fn bind(ip: Ipv4Addr, port: u16) -> std::io::Result<std::net::TcpListener> {
    let l = std::net::TcpListener::bind(SocketAddr::from((ip, port)))?;
    l.set_nonblocking(true)?;
    Ok(l)
}

fn bind_problem(port: u16, e: &std::io::Error) -> String {
    if e.kind() == std::io::ErrorKind::AddrInUse {
        format!("포트 {port} 를 다른 프로그램이 쓰고 있어요 — 설정에서 다른 포트로 바꿔 주세요")
    } else {
        format!("포트 {port} 를 열지 못했어요 ({e})")
    }
}

/// `find` 가 알려 주는 주소에서만 듣는다 — 주소가 없으면 닫아 두고, 생기거나 바뀌면 그 주소로 다시 연다
async fn listen(
    port: u16,
    first: Option<(Ipv4Addr, std::net::TcpListener)>,
    find: impl Fn() -> Option<Ipv4Addr>,
    check_every: Duration,
    mut stop: tokio::sync::watch::Receiver<bool>,
    on_problem: impl Fn(Option<String>),
    on_conn: impl Fn(tokio::net::TcpStream, SocketAddr, tokio::sync::OwnedSemaphorePermit, tokio::sync::watch::Receiver<bool>),
) {
    let slots = Arc::new(tokio::sync::Semaphore::new(MAX_CONNS));
    let mut open = first.and_then(|(ip, l)| Some((ip, tokio::net::TcpListener::from_std(l).ok()?)));
    let mut check = tokio::time::interval(check_every);
    check.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    loop {
        tokio::select! {
            _ = stop.changed() => break,
            _ = check.tick() => {
                let want = find();
                if open.as_ref().map(|(ip, _)| *ip) == want {
                    continue;
                }
                if open.take().is_some() {
                    log::info!("휴대폰 연결: Tailscale 주소가 바뀌거나 꺼져 포트를 닫음");
                }
                let Some(ip) = want else {
                    on_problem(None);
                    continue;
                };
                match bind(ip, port).and_then(tokio::net::TcpListener::from_std) {
                    Ok(l) => {
                        log::info!("휴대폰 연결: Tailscale 주소에서 듣기 시작 (포트 {port})");
                        open = Some((ip, l));
                        on_problem(None);
                    }
                    // 주소가 아직 준비되지 않음 — 다음에 다시
                    Err(e) if e.kind() == std::io::ErrorKind::AddrNotAvailable => {}
                    Err(e) => on_problem(Some(bind_problem(port, &e))),
                }
            }
            acc = accept(open.as_ref().map(|(_, l)| l)) => match acc {
                // 자리가 없으면 바로 끊는다
                Ok((tcp, peer)) => if let Ok(slot) = slots.clone().try_acquire_owned() {
                    on_conn(tcp, peer, slot, stop.clone());
                },
                // 오류가 이어질 때 쉬지 않고 돌지 않게
                Err(_) => tokio::time::sleep(Duration::from_millis(200)).await,
            },
        }
    }
}

/// 듣는 중이 아니면 끝없이 기다린다
async fn accept(l: Option<&tokio::net::TcpListener>) -> std::io::Result<(tokio::net::TcpStream, SocketAddr)> {
    match l {
        Some(l) => l.accept().await,
        None => std::future::pending().await,
    }
}

// ───────────────────────── QR · 상태 (설정 화면) ─────────────────────────

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LinkStatus {
    enabled: bool,
    running: bool,
    port: u16,
    problem: Option<String>,
    addresses: Vec<String>,
    /// 주소를 찾지 못한 까닭 (찾았으면 None)
    address_problem: Option<String>,
    devices: Vec<DeviceView>,
    /// 휴대폰에 보일 이 PC 의 이름 (별명이 없으면 컴퓨터 이름)
    pc_name: String,
    /// 컴퓨터 이름 — 별명을 지우면 돌아갈 이름
    pc_host_name: String,
}

/// 설정 화면에 보일 휴대폰 — 푸시 구독 내용(엔드포인트 · 키) 대신 알림을 받는지만
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DeviceView {
    #[serde(flatten)]
    device: Device,
    alerts: bool,
}

#[tauri::command]
pub fn link_status(app: AppHandle) -> LinkStatus {
    let (enabled, port) = {
        let st = app.state::<AppState>();
        let s = st.settings.lock();
        (s.link_enabled, s.link_port)
    };
    let addresses = host_strings();
    let address_problem = addresses.is_empty().then(no_tailscale);
    let link = app.state::<Link>();
    let i = link.inner.lock();
    LinkStatus {
        enabled,
        running: i.running.is_some(),
        port,
        problem: i.problem.clone(),
        addresses,
        address_problem,
        devices: i
            .book
            .devices
            .iter()
            .map(|d| DeviceView { alerts: d.push.is_some(), device: Device { push: None, ..d.clone() } })
            .collect(),
        pc_name: i.book.pc_label(),
        pc_host_name: host_name(),
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PairQr {
    svg: String,
    url: String,
    /// 남은 초
    expires_in: u64,
}

/// QR 에 넣을 내용 (짧은 키 — QR 이 덜 빽빽하게)
#[derive(Serialize, Deserialize, Debug, PartialEq)]
pub struct PairPayload {
    /// 프로토콜 판
    pub v: u32,
    /// PC 연결 번호
    pub id: String,
    /// PC 이름
    pub n: String,
    /// 주소들 (Tailscale)
    pub h: Vec<String>,
    pub p: u16,
    /// 인증서 SHA-256 (hex)
    pub fp: String,
    /// 일회용 코드
    pub c: String,
}

/// 새 등록 QR — 이전 QR 은 무효가 된다
#[tauri::command]
pub fn link_pair_qr(app: AppHandle) -> Result<PairQr, String> {
    let port = app.state::<AppState>().settings.lock().link_port;
    let link = app.state::<Link>();
    let cert = load_or_make_cert(&link.cert_dir).map_err(|e| e.to_string())?;
    let mut i = link.inner.lock();
    if i.running.is_none() {
        return Err(i.problem.clone().unwrap_or_else(|| "휴대폰 연결이 꺼져 있어요".into()));
    }
    let h = host_strings();
    if h.is_empty() {
        return Err(no_tailscale());
    }
    let code = random::<16>();
    i.pairing = Some(Pairing { code_sha256: sha256(&code), expires: Instant::now() + CODE_TTL });
    i.fails.clear();
    let payload = PairPayload {
        v: PROTOCOL,
        id: i.book.pc_id.clone(),
        n: i.book.pc_label(),
        h,
        p: port,
        fp: cert.fingerprint(),
        c: b64url(&code),
    };
    let url = format!("{PAIR_URL}#{}", b64url(&serde_json::to_vec(&payload).map_err(|e| e.to_string())?));
    let qr = qrcode::QrCode::with_error_correction_level(url.as_bytes(), qrcode::EcLevel::L).map_err(|e| e.to_string())?;
    let svg = qr
        .render::<qrcode::render::svg::Color>()
        .min_dimensions(220, 220)
        .quiet_zone(true)
        .dark_color(qrcode::render::svg::Color("#1c1917"))
        .light_color(qrcode::render::svg::Color("#ffffff"))
        .build();
    Ok(PairQr { svg, url, expires_in: CODE_TTL.as_secs() })
}

/// 등록한 휴대폰을 지운다 (그 휴대폰의 토큰은 바로 쓸 수 없게 된다)
#[tauri::command]
pub fn link_revoke(app: AppHandle, id: String) -> Result<(), String> {
    let link = app.state::<Link>();
    let mut i = link.inner.lock();
    let before = i.book.devices.len();
    i.book.devices.retain(|d| d.id != id);
    if i.book.devices.len() == before {
        return Err("이미 지운 휴대폰이에요".into());
    }
    i.book.save(&link.book_path);
    drop(i);
    let _ = app.emit("bd://link", serde_json::json!({ "kind": "removed" }));
    Ok(())
}

/// 등록한 휴대폰에 별명을 붙인다 (빈 값이면 별명을 지우고 휴대폰이 알려 준 이름으로)
/// 휴대폰은 다음에 PC 에 닿을 때(`/api/v1/info`) 이 이름을 받아 자기 이름으로 삼고, 연결한 다른 PC 에도 알린다
#[tauri::command]
pub fn link_rename(app: AppHandle, id: String, alias: String) -> Result<(), String> {
    let link = app.state::<Link>();
    let mut i = link.inner.lock();
    if i.book.rename_device(&id, &alias).is_none() {
        return Err("이미 지운 휴대폰이에요".into());
    }
    i.book.save(&link.book_path);
    drop(i);
    let _ = app.emit("bd://link", serde_json::json!({ "kind": "renamed" }));
    Ok(())
}

/// 이 PC 의 이름 (빈 값이면 컴퓨터 이름으로) — 연결한 휴대폰들이 다음에 PC 에 닿을 때 이 이름을 받는다
#[tauri::command]
pub fn link_rename_pc(app: AppHandle, alias: String) {
    let link = app.state::<Link>();
    let mut i = link.inner.lock();
    if i.book.rename_pc(&alias) {
        i.book.save(&link.book_path);
    }
    drop(i);
    let _ = app.emit("bd://link", serde_json::json!({ "kind": "renamed" }));
}

/// 자동 점검: 휴대폰이 하나 연결된 것처럼 — 화면의 이름 바꾸기를 보려고 (점검용 임시 폴더의 link.json 에만 남는다)
pub fn smoke_add_phone(app: &AppHandle) {
    if !crate::smoke::enabled() {
        return;
    }
    let link = app.state::<Link>();
    link.inner.lock().book.devices.push(Device { id: "smoke".into(), name: "점검 기종".into(), ..Default::default() });
}

/// 이 PC 의 컴퓨터 이름 (Windows 의 COMPUTERNAME)
fn host_name() -> String {
    std::env::var("COMPUTERNAME").ok().filter(|s| !s.is_empty()).unwrap_or_else(|| "내 PC".into())
}

/// Tailscale 주소가 없을 때의 안내 — 설정 화면 · 새 QR · 로그가 같은 말을 쓴다
fn no_tailscale() -> String {
    no_tailscale_text(&ipv4_adapters())
}

/// 어댑터 이름을 바꿔 못 찾은 것 같으면 그 이름을 알려 준다 (통신사 CGNAT 일 수도 있어 단정하지 않는다)
fn no_tailscale_text(adapters: &[(String, Ipv4Addr)]) -> String {
    match adapters.iter().find(|(name, a)| in_tailnet(&IpAddr::V4(*a)) && !is_tailscale(name, a)) {
        Some((name, _)) => format!(
            "이 PC 의 Tailscale 주소를 찾지 못했어요 — 네트워크 어댑터 '{name}' 이 Tailscale 이라면 Windows 의 네트워크 연결에서 이름에 'Tailscale' 을 넣어 주세요"
        ),
        None => "이 PC 의 Tailscale 주소를 찾지 못했어요 — Tailscale 을 켜고 로그인해 주세요".into(),
    }
}

/// 이 PC 의 네트워크 어댑터 이름과 IPv4 주소
fn ipv4_adapters() -> Vec<(String, Ipv4Addr)> {
    let Ok(ifs) = if_addrs::get_if_addrs() else {
        return Vec::new();
    };
    ifs.into_iter()
        .filter_map(|i| match i.ip() {
            IpAddr::V4(a) => Some((i.name, a)),
            _ => None,
        })
        .collect()
}

/// 휴대폰에 알릴 이 PC 의 주소 — Tailscale 어댑터의 IPv4(100.64.0.0/10)만.
/// 같은 Wi-Fi · VMware · WSL 같은 다른 주소는 넣지 않는다 (밖에서 닿지 않는 주소를 차례로 기다리지 않게).
pub fn hosts() -> Vec<Ipv4Addr> {
    let mut v: Vec<Ipv4Addr> =
        ipv4_adapters().into_iter().filter(|(name, a)| is_tailscale(name, a)).map(|(_, a)| a).collect();
    v.sort_by_key(|a| a.octets());
    // 듣는 주소는 하나다 (listen_addr) — 듣지 않는 주소를 알리지 않는다
    v.truncate(1);
    v
}

fn host_strings() -> Vec<String> {
    hosts().iter().map(Ipv4Addr::to_string).collect()
}

/// 포트를 열 주소 — 이 PC 의 Tailscale 주소 (QR 의 첫 주소와 같다). Tailscale 이 꺼져 있으면 None
fn listen_addr() -> Option<Ipv4Addr> {
    hosts().into_iter().next()
}

/// Tailscale 어댑터(이름에 "tailscale")의 100.64.0.0/10 주소인가 — 같은 대역을 쓰는 통신사 CGNAT 주소는 빼려고 이름도 본다
fn is_tailscale(adapter: &str, a: &Ipv4Addr) -> bool {
    in_tailnet(&IpAddr::V4(*a)) && adapter.to_lowercase().contains("tailscale")
}

/// Tailscale 기기들이 쓰는 주소(100.64.0.0/10)인가
fn in_tailnet(ip: &IpAddr) -> bool {
    matches!(ip, IpAddr::V4(a) if a.octets()[0] == 100 && (64..128).contains(&a.octets()[1]))
}

// ───────────────────────── 요청 처리 ─────────────────────────

type Resp = Response<Full<Bytes>>;

fn json<T: Serialize>(status: StatusCode, v: &T) -> Resp {
    let body = serde_json::to_vec(v).unwrap_or_default();
    Response::builder()
        .status(status)
        .header("content-type", "application/json; charset=utf-8")
        .header("cache-control", "no-store")
        .body(Full::new(Bytes::from(body)))
        .unwrap_or_else(|_| Response::new(Full::new(Bytes::new())))
}

fn error(status: StatusCode, message: &str) -> Resp {
    json(status, &serde_json::json!({ "error": message }))
}

async fn handle(app: AppHandle, req: Request<Incoming>, peer: SocketAddr) -> Resp {
    let path = req.uri().path().trim_end_matches('/').to_string();
    let method = req.method().clone();
    // 끄는 사이에 들어온 요청도 받지 않는다 (연결은 위에서 곧 끊긴다)
    if !app.state::<AppState>().settings.lock().link_enabled {
        return error(StatusCode::SERVICE_UNAVAILABLE, "PC 에서 휴대폰 연결이 꺼져 있어요");
    }
    let r = match (method.clone(), path.as_str()) {
        (Method::GET, "/api/v1/hello") => json(StatusCode::OK, &serde_json::json!({ "app": "badasugi", "v": PROTOCOL })),
        (Method::POST, "/api/v1/pair") => pair(&app, req, peer).await,
        _ => match authorize(&app, &req) {
            Err(r) => r,
            Ok(device) => route(&app, req, &device, method, &path).await,
        },
    };
    r
}

async fn route(app: &AppHandle, req: Request<Incoming>, device: &Device, method: Method, path: &str) -> Resp {
    match (method, path) {
        (Method::GET, "/api/v1/info") => info(app, device),
        (Method::POST, "/api/v1/names") => rename_from_phone(app, req, device).await,
        (Method::POST, "/api/v1/uploads") => upload(app, req, device).await,
        (Method::GET, "/api/v1/uploads") => uploads(app, req.uri().query()),
        (Method::GET, "/api/v1/templates") => templates(app),
        (Method::GET, "/api/v1/sessions") => sessions(app, req.uri().query()),
        (Method::GET, p) if p.starts_with("/api/v1/sessions/") => session(app, &p["/api/v1/sessions/".len()..]),
        (Method::POST, "/api/v1/push") => push_subscribe(app, req, device).await,
        (Method::DELETE, "/api/v1/push") => {
            set_push(app, &device.id, None);
            json(StatusCode::OK, &serde_json::json!({ "ok": true }))
        }
        (Method::POST, "/api/v1/push/test") => push_test(app, device).await,
        (Method::POST, "/api/v1/events") => phone_event(app, req, device).await,
        (Method::DELETE, "/api/v1/devices/self") => {
            let link = app.state::<Link>();
            let mut i = link.inner.lock();
            i.book.devices.retain(|d| d.id != device.id);
            i.book.save(&link.book_path);
            drop(i);
            let _ = app.emit("bd://link", serde_json::json!({ "kind": "removed", "name": device.label() }));
            json(StatusCode::OK, &serde_json::json!({ "ok": true }))
        }
        _ => error(StatusCode::NOT_FOUND, "없는 주소예요"),
    }
}

fn bearer(req: &Request<Incoming>) -> Option<String> {
    let h = req.headers().get(hyper::header::AUTHORIZATION)?.to_str().ok()?;
    h.strip_prefix("Bearer ").map(|t| t.trim().to_string())
}

fn authorize(app: &AppHandle, req: &Request<Incoming>) -> Result<Device, Resp> {
    let Some(token) = bearer(req) else {
        return Err(error(StatusCode::UNAUTHORIZED, "등록되지 않은 휴대폰이에요"));
    };
    let h = hex::encode(sha256(token.as_bytes()));
    let link = app.state::<Link>();
    let mut i = link.inner.lock();
    let Some(pos) = i.book.devices.iter().position(|d| same(d.token_sha256.as_bytes(), h.as_bytes())) else {
        return Err(error(StatusCode::UNAUTHORIZED, "이 PC 에서 등록이 지워졌어요 — QR 로 다시 등록해 주세요"));
    };
    i.book.devices[pos].last_seen = now_str();
    let d = i.book.devices[pos].clone();
    let due = i.seen_saved.get(&d.id).is_none_or(|t| t.elapsed() >= SEEN_SAVE_EVERY);
    if due {
        i.seen_saved.insert(d.id.clone(), Instant::now());
        i.book.save(&link.book_path);
    }
    Ok(d)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairReq {
    code: String,
    device_id: String,
    device_name: String,
    #[serde(default)]
    platform: String,
}

async fn read_small(req: Request<Incoming>, limit: usize) -> Result<Bytes, Resp> {
    let body = http_body_util::Limited::new(req.into_body(), limit);
    match tokio::time::timeout(BODY_TIMEOUT, body.collect()).await {
        Ok(Ok(c)) => Ok(c.to_bytes()),
        Ok(Err(_)) => Err(error(StatusCode::PAYLOAD_TOO_LARGE, "요청이 너무 커요")),
        Err(_) => Err(error(StatusCode::REQUEST_TIMEOUT, "요청이 끝까지 오지 않았어요")),
    }
}

async fn pair(app: &AppHandle, req: Request<Incoming>, peer: SocketAddr) -> Resp {
    let body = match read_small(req, 16 * 1024).await {
        Ok(b) => b,
        Err(r) => return r,
    };
    let Ok(p) = serde_json::from_slice::<PairReq>(&body) else {
        return error(StatusCode::BAD_REQUEST, "잘못된 요청이에요");
    };
    let code = base64::engine::general_purpose::URL_SAFE_NO_PAD.decode(p.code.trim()).unwrap_or_default();
    let link = app.state::<Link>();
    let mut i = link.inner.lock();
    let now = Instant::now();
    while i.fails.front().is_some_and(|t| now.duration_since(*t) > CODE_TTL) {
        i.fails.pop_front();
    }
    if i.fails.len() >= MAX_FAILS {
        return error(StatusCode::TOO_MANY_REQUESTS, "잘못된 코드가 너무 많았어요 — PC 에서 QR 을 새로 만들어 주세요");
    }
    let ok = i.pairing.as_ref().is_some_and(|pg| now < pg.expires && same(&pg.code_sha256, &sha256(&code)));
    if !ok {
        i.fails.push_back(now);
        log::warn!("휴대폰 등록 실패 ({peer}): 코드가 틀리거나 지났음");
        return error(StatusCode::FORBIDDEN, "QR 이 지났거나 맞지 않아요 — PC 에서 QR 을 새로 만들어 주세요");
    }
    // 한 번만 쓴다
    i.pairing = None;
    let token = b64url(&random::<32>());
    let device_id = p.device_id.chars().filter(|c| c.is_ascii_alphanumeric() || *c == '-').take(64).collect::<String>();
    let name = clean_alias(&p.device_name);
    let name = if name.is_empty() { "휴대폰".to_string() } else { name };
    // 같은 휴대폰을 다시 등록하면 예전 항목을 바꾼다 (PC 에서 붙인 별명은 남긴다)
    let alias = i.book.devices.iter().find(|d| !device_id.is_empty() && d.id == device_id).map(|d| d.alias.clone()).unwrap_or_default();
    i.book.devices.retain(|d| d.id != device_id || device_id.is_empty());
    let id = if device_id.is_empty() { hex::encode(random::<8>()) } else { device_id };
    let label = if alias.is_empty() { name.clone() } else { alias.clone() };
    i.book.devices.push(Device {
        id: id.clone(),
        name: name.clone(),
        alias,
        platform: p.platform.chars().take(20).collect(),
        token_sha256: hex::encode(sha256(token.as_bytes())),
        paired_at: now_str(),
        last_seen: now_str(),
        // 다시 등록하면 알림도 휴대폰이 새로 등록한다 (새 토큰과 함께)
        push: None,
    });
    i.book.save(&link.book_path);
    let pc_id = i.book.pc_id.clone();
    let pc_name = i.book.pc_label();
    drop(i);
    log::info!("휴대폰 등록: {label}");
    let _ = app.emit("bd://link", serde_json::json!({ "kind": "paired", "name": label }));
    json(
        StatusCode::OK,
        &serde_json::json!({
            "token": token,
            "deviceId": id,
            "pcId": pc_id,
            "pcName": pc_name,
            "pcHostName": host_name(),
            "deviceName": label,
            "version": app.package_info().version.to_string(),
            "v": PROTOCOL,
        }),
    )
}

fn info(app: &AppHandle, device: &Device) -> Resp {
    let st = app.state::<AppState>();
    let recording = *st.rec.lock() != crate::RecState::Idle && !crate::watch::job_running(app);
    let (pc_id, mut names) = {
        let link = app.state::<Link>();
        let i = link.inner.lock();
        (i.book.pc_id.clone(), names_json(&i.book, &device.id))
    };
    names["pcId"] = pc_id.into();
    names["version"] = app.package_info().version.to_string().into();
    names["v"] = PROTOCOL.into();
    names["recording"] = recording.into();
    // 지금 주소 — 휴대폰이 등록할 때 받은 주소를 새로 고친다 (Tailscale 주소가 바뀌었거나, 예전에 Wi-Fi 주소까지 받았거나)
    names["hosts"] = host_strings().into();
    names["engineProblem"] = serde_json::to_value(crate::engine_problem(app)).unwrap_or_default();
    json(StatusCode::OK, &names)
}

/// 두 이름 — 이 PC 의 이름 · 컴퓨터 이름 · 이 PC 가 그 휴대폰을 부르는 이름 (`deviceName` 이 있으면 이름을 맞추는 PC).
/// ts = 답한 때(알림의 `ts` 와 같은 PC 시계) — 휴대폰이 그보다 먼저 보낸 알림의 옛 이름 · 주소로 되돌리지 않게
fn names_json(book: &Book, device_id: &str) -> serde_json::Value {
    let device = book.devices.iter().find(|d| d.id == device_id).map(|d| d.label().to_string()).unwrap_or_default();
    serde_json::json!({ "pcName": book.pc_label(), "pcHostName": host_name(), "deviceName": device, "ts": chrono::Utc::now().timestamp_millis() })
}

/// 휴대폰이 이름을 바꾼다 — 이 PC 의 이름 · 그 휴대폰의 이름 (`NamesReq`)
async fn rename_from_phone(app: &AppHandle, req: Request<Incoming>, device: &Device) -> Resp {
    let body = match read_small(req, 4 * 1024).await {
        Ok(b) => b,
        Err(r) => return r,
    };
    let Ok(names) = serde_json::from_slice::<NamesReq>(&body) else {
        return error(StatusCode::BAD_REQUEST, "이름을 읽지 못했어요");
    };
    let link = app.state::<Link>();
    let mut i = link.inner.lock();
    let changed = i.book.apply_names(&device.id, &names);
    if changed {
        i.book.save(&link.book_path);
    }
    let out = names_json(&i.book, &device.id);
    drop(i);
    if changed {
        log::info!("휴대폰({})이 이름을 바꿈: PC {} · 휴대폰 {}", device.label(), out["pcName"], out["deviceName"]);
        let _ = app.emit("bd://link", serde_json::json!({ "kind": "renamed" }));
    }
    json(StatusCode::OK, &out)
}

/// 휴대폰이 보낸 녹음 이름을 안전하게 — 경로 · 제어 문자를 빼고, 받아 적을 수 있는 확장자만
pub fn safe_name(raw: &str) -> Option<String> {
    let base = raw.rsplit(['/', '\\']).next().unwrap_or("").trim();
    let cleaned: String = base
        .chars()
        .filter(|c| !c.is_control() && !matches!(c, '<' | '>' | ':' | '"' | '|' | '?' | '*'))
        .take(120)
        .collect();
    let cleaned = cleaned.trim().trim_start_matches('.').to_string();
    crate::watch::is_audio_name(&cleaned).then_some(cleaned)
}

fn query_param(q: Option<&str>, key: &str) -> Option<String> {
    q?.split('&').find_map(|kv| {
        let (k, v) = kv.split_once('=')?;
        (k == key).then(|| percent_decode(v))
    })
}

fn percent_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        match b[i] {
            b'+' => {
                out.push(b' ');
                i += 1;
            }
            b'%' if i + 2 < b.len() => match (hex_val(b[i + 1]), hex_val(b[i + 2])) {
                (Some(h), Some(l)) => {
                    out.push(h << 4 | l);
                    i += 3;
                }
                _ => {
                    out.push(b'%');
                    i += 1;
                }
            },
            c => {
                out.push(c);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn hex_val(c: u8) -> Option<u8> {
    (c as char).to_digit(16).map(|d| d as u8)
}

/// 녹음 받기 — 본문을 그대로 파일에 쓰고, 다 받은 뒤에야 받은 편지함에 옮겨 놓는다
async fn upload(app: &AppHandle, req: Request<Incoming>, device: &Device) -> Resp {
    let q = req.uri().query().map(str::to_string);
    let Some(name) = query_param(q.as_deref(), "name").and_then(|n| safe_name(&n)) else {
        return error(StatusCode::BAD_REQUEST, "받아 적을 수 없는 파일이에요 (m4a · mp3 · wav · ogg · opus · flac · mp4)");
    };
    let want_sha = req.headers().get("x-content-sha256").and_then(|v| v.to_str().ok()).map(|s| s.to_ascii_lowercase());
    let len = req
        .headers()
        .get(hyper::header::CONTENT_LENGTH)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.parse::<u64>().ok());
    if len.is_some_and(|l| l > MAX_UPLOAD) {
        return error(StatusCode::PAYLOAD_TOO_LARGE, "녹음이 너무 커요 (2GB 까지)");
    }
    let inbox = app.state::<Link>().inbox.clone();
    let _ = tokio::fs::create_dir_all(&inbox).await;
    // 크기를 알리지 않은 요청은 가장 큰 녹음으로 본다
    if free_space(&inbox).is_some_and(|free| free < len.unwrap_or(MAX_UPLOAD) + KEEP_FREE) {
        log::warn!("휴대폰({})이 보낸 녹음을 받지 않음: 디스크 공간이 모자람", device.label());
        return error(StatusCode::INSUFFICIENT_STORAGE, "PC 의 디스크 공간이 모자라요 — 공간을 비운 뒤 다시 보내 주세요");
    }
    toast(app, "휴대폰에서 녹음을 받는 중이에요", &format!("{} · {name}", device.label()));
    let id = format!("{}-{}", chrono::Local::now().format("%Y%m%d-%H%M%S"), hex::encode(random::<3>()));
    let tmp_dir = inbox.join(format!(".part-{id}"));
    let final_dir = inbox.join(&id);
    if let Err(e) = tokio::fs::create_dir_all(&tmp_dir).await {
        return error(StatusCode::INTERNAL_SERVER_ERROR, &format!("받을 폴더를 만들지 못했어요 ({e})"));
    }
    let r = write_body(req.into_body(), &tmp_dir.join(&name), want_sha.as_deref()).await;
    if let Err(msg) = r {
        let _ = tokio::fs::remove_dir_all(&tmp_dir).await;
        return error(StatusCode::BAD_REQUEST, &msg);
    }
    // 보낸 휴대폰 · 요약 여부 · 녹음 종류(요약 틀)를 옆에 적어 둔다 (받아 적은 뒤 요약할지 · 어떤 틀로 · 화면에 누가 보냈는지)
    let summarize = query_param(q.as_deref(), "summarize").map_or(true, |v| v != "0");
    let template = query_param(q.as_deref(), "template").and_then(|t| clean_template_id(&t));
    let meta = serde_json::json!({ "device": device.label(), "deviceId": device.id, "summarize": summarize, "template": template, "name": name });
    let _ = tokio::fs::write(tmp_dir.join(crate::watch::PHONE_META), serde_json::to_vec(&meta).unwrap_or_default()).await;
    if let Err(e) = tokio::fs::rename(&tmp_dir, &final_dir).await {
        let _ = tokio::fs::remove_dir_all(&tmp_dir).await;
        return error(StatusCode::INTERNAL_SERVER_ERROR, &format!("받은 녹음을 옮기지 못했어요 ({e})"));
    }
    log::info!("휴대폰({})에서 녹음을 받음: {name}", device.label());
    let _ = app.emit("bd://link", serde_json::json!({ "kind": "received", "name": name, "device": device.label() }));
    crate::watch::wake(app);
    json(StatusCode::OK, &serde_json::json!({ "id": id }))
}

/// 그 폴더가 있는 디스크의 남은 공간 (알 수 없으면 None)
#[cfg(windows)]
fn free_space(dir: &Path) -> Option<u64> {
    use std::os::windows::ffi::OsStrExt;
    let wide: Vec<u16> = dir.as_os_str().encode_wide().chain(Some(0)).collect();
    let mut free = 0u64;
    let ok = unsafe {
        windows_sys::Win32::Storage::FileSystem::GetDiskFreeSpaceExW(wide.as_ptr(), &mut free, std::ptr::null_mut(), std::ptr::null_mut())
    };
    (ok != 0).then_some(free)
}

#[cfg(not(windows))]
fn free_space(_: &Path) -> Option<u64> {
    None
}

async fn write_body(mut body: Incoming, path: &Path, want_sha: Option<&str>) -> Result<(), String> {
    use tokio::io::AsyncWriteExt;
    let mut f = tokio::fs::File::create(path).await.map_err(|e| format!("파일을 만들지 못했어요 ({e})"))?;
    let mut hasher = Sha256::new();
    let mut total: u64 = 0;
    loop {
        let next = tokio::time::timeout(UPLOAD_STALL, body.frame()).await;
        let Some(frame) = next.map_err(|_| "녹음이 오다가 멈췄어요 — 다시 보내 주세요".to_string())? else { break };
        let frame = frame.map_err(|e| format!("받는 중에 연결이 끊겼어요 ({e})"))?;
        if let Ok(data) = frame.into_data() {
            total += data.len() as u64;
            if total > MAX_UPLOAD {
                return Err("녹음이 너무 커요 (2GB 까지)".into());
            }
            hasher.update(&data);
            f.write_all(&data).await.map_err(|e| format!("저장하지 못했어요 ({e})"))?;
        }
    }
    f.flush().await.map_err(|e| e.to_string())?;
    if total == 0 {
        return Err("빈 파일이에요".into());
    }
    if let Some(w) = want_sha {
        if hex::encode(hasher.finalize()) != w {
            return Err("받은 파일이 보낸 것과 달라요 — 다시 보내 주세요".into());
        }
    }
    Ok(())
}

/// 받은 녹음의 진행 — `ids` 로 기다리는 번호를 물으면 그것만, 지운 기록 · 없어진 녹음까지 분명히 답한다
fn uploads(app: &AppHandle, q: Option<&str>) -> Resp {
    match query_param(q, "ids") {
        Some(ids) => json(StatusCode::OK, &crate::watch::phone_jobs_for(app, &upload_ids(&ids))),
        None => json(StatusCode::OK, &crate::watch::phone_jobs(app)),
    }
}

/// 휴대폰이 묻는 받은 번호들 (쉼표로) — 폴더 이름으로 쓰므로 번호 모양만 받는다
fn upload_ids(raw: &str) -> Vec<String> {
    raw.split(',')
        .map(str::trim)
        .filter(|t| !t.is_empty() && t.len() <= 64 && t.chars().all(|c| c.is_ascii_alphanumeric() || c == '-'))
        .take(200)
        .map(str::to_string)
        .collect()
}

/// 휴대폰이 고른 녹음 종류(요약 틀 id) — 틀 id 모양(영문 · 숫자 · `-` · `_`, 64자까지)만 받는다.
/// 없어진 틀이면 요약할 때 설정의 기본 틀로 간다 (templates::resolve)
fn clean_template_id(raw: &str) -> Option<String> {
    let t = raw.trim();
    (!t.is_empty() && t.len() <= 64 && t.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')).then(|| t.to_string())
}

/// 휴대폰이 보낼 때 고를 녹음 종류 — 기본 틀 + PC 설정의 내 틀, 그리고 PC 의 기본 틀
fn templates(app: &AppHandle) -> Resp {
    let cfg = app.state::<AppState>().settings.lock().summary.clone();
    let list: Vec<_> = crate::templates::list(&cfg)
        .into_iter()
        .map(|t| serde_json::json!({ "id": t.id, "name": t.name, "desc": t.desc }))
        .collect();
    let default = crate::templates::resolve(&cfg, None).id;
    json(StatusCode::OK, &serde_json::json!({ "templates": list, "default": default }))
}

fn sessions(app: &AppHandle, q: Option<&str>) -> Resp {
    let limit = query_param(q, "limit").and_then(|v| v.parse::<usize>().ok()).unwrap_or(50).clamp(1, 500);
    let list = app.state::<AppState>().store.lock().list();
    let list: Vec<_> = list.into_iter().take(limit).collect();
    json(StatusCode::OK, &list)
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LineDto {
    start_ms: u64,
    end_ms: u64,
    speaker: String,
    speaker_no: Option<u32>,
    text: String,
}

fn session(app: &AppHandle, id: &str) -> Resp {
    if id.is_empty() || id.contains(['/', '\\', ':', '.']) {
        return error(StatusCode::BAD_REQUEST, "잘못된 기록이에요");
    }
    // 404 는 "PC 에서 지운 기록" 이라는 뜻으로만 쓴다 — 휴대폰은 404 를 보면 기다리기를 그만두고 다시 보낼 수 있게 한다.
    // 파일이 잠깐 잡혀 있는 것(OneDrive · 백신) 같은 다른 실패는 500 이라 휴대폰이 나중에 다시 묻는다
    let doc = match app.state::<AppState>().store.lock().load(id) {
        Ok(d) => d,
        Err(e) if is_not_found(&e) => return error(StatusCode::NOT_FOUND, "PC 에서 지운 기록이에요"),
        Err(e) => {
            log::warn!("휴대폰이 찾는 기록을 읽지 못함: {id} ({e:#})");
            return error(StatusCode::INTERNAL_SERVER_ERROR, "기록을 읽지 못했어요 — 잠시 뒤 다시 가져와요");
        }
    };
    // 실제로 요약한 틀 — 휴대폰이 고른 종류가 PC 에 없으면 기본 틀로 요약하므로 고른 것과 다를 수 있다
    let template = doc.summary_template.as_deref().and_then(|t| {
        let cfg = app.state::<AppState>().settings.lock().summary.clone();
        let t = crate::templates::list(&cfg).into_iter().find(|x| x.id == t)?;
        Some(serde_json::json!({ "id": t.id, "name": t.name }))
    });
    let lines: Vec<LineDto> = doc
        .utterances
        .iter()
        .filter(|u| !u.text.trim().is_empty())
        .map(|u| LineDto {
            start_ms: u.start_ms,
            end_ms: u.end_ms,
            speaker: doc.speaker_name(u.speaker),
            speaker_no: u.speaker,
            text: u.text.clone(),
        })
        .collect();
    json(
        StatusCode::OK,
        &serde_json::json!({
            "id": doc.id,
            "title": doc.title,
            "startedAt": doc.started_at,
            "durationMs": doc.duration_ms,
            "engine": doc.engine,
            "sourceFile": doc.source_file,
            "summary": doc.summary,
            "template": template,
            "lines": lines,
        }),
    )
}

// ───────────────────────── 알림 (push.rs · Windows 알림) ─────────────────────────

/// 알림을 받을 휴대폰 (기기 id · 구독)과 알림에 넣을 이 PC 의 번호 · 이름
fn subscribers(app: &AppHandle, only: Option<&str>) -> (String, String, Vec<(String, crate::push::PushSub)>) {
    let link = app.state::<Link>();
    let i = link.inner.lock();
    let subs = i
        .book
        .devices
        .iter()
        .filter(|d| only.is_none_or(|id| d.id == id))
        .filter_map(|d| d.push.clone().map(|p| (d.id.clone(), p)))
        .collect();
    (i.book.pc_id.clone(), i.book.pc_label(), subs)
}

/// 새 알림의 순번을 받아 적어 둔다
fn next_seq(app: &AppHandle) -> i64 {
    let link = app.state::<Link>();
    let mut i = link.inner.lock();
    let seq = i.book.next_seq(chrono::Utc::now().timestamp_millis());
    i.book.save(&link.book_path);
    seq
}

fn set_push(app: &AppHandle, device_id: &str, sub: Option<crate::push::PushSub>) {
    let link = app.state::<Link>();
    let mut i = link.inner.lock();
    let Some(d) = i.book.devices.iter_mut().find(|d| d.id == device_id) else {
        return;
    };
    if d.push == sub {
        return;
    }
    d.push = sub;
    i.book.save(&link.book_path);
    drop(i);
    let _ = app.emit("bd://link", serde_json::json!({ "kind": "alerts" }));
}

/// 휴대폰에 알린다 — 연결을 켰고 구독한 휴대폰이 있을 때만. 보내기는 따로 돌린다 (중계 서버를 기다리지 않게)
/// `ttl` 이 지나도록 휴대폰에 닿지 못하면 중계 서버가 버린다 (지난 '녹음 중' 알림이 뒤늦게 뜨지 않게)
pub fn tell_phones(app: &AppHandle, only: Option<&str>, kind: &str, title: &str, body: &str, ttl: Duration) {
    if !app.state::<AppState>().settings.lock().link_enabled {
        return;
    }
    let (pc_id, pc_name, subs) = subscribers(app, only);
    if subs.is_empty() {
        return;
    }
    let notice = crate::push::Notice::new(&pc_id, &pc_name, kind, title, body).with_hosts(host_strings()).with_seq(next_seq(app));
    let app = app.clone();
    let _ = std::thread::Builder::new().name("bd-push".into()).spawn(move || {
        for (device_id, sub) in subs {
            match crate::push::send(&sub, &notice, ttl) {
                crate::push::Sent::Ok => {}
                crate::push::Sent::Gone => {
                    log::info!("중계 서버가 휴대폰 알림 주소를 모름 — 구독을 지움");
                    set_push(&app, &device_id, None);
                }
                crate::push::Sent::Failed(e) => log::warn!("휴대폰 알림을 보내지 못함 ({}): {e}", notice.kind),
            }
        }
    });
}

/// 휴대폰이 보낸 녹음을 받아 적었다 (`failure` 가 있으면 못 했다) — 그 휴대폰에만
pub fn tell_phone_done(app: &AppHandle, device_id: &str, name: &str, failure: Option<&str>) {
    let day = Duration::from_secs(24 * 3600);
    match failure {
        None => tell_phones(app, Some(device_id), "phone_done", "받아 적었어요", name, day),
        Some(why) => tell_phones(app, Some(device_id), "phone_failed", "받아 적지 못했어요", &format!("{name} — {why}"), day),
    }
}

/// 녹음 시작 · 끝을 휴대폰에 알렸는지 · 언제 시작했는지 (녹음 폴더 파일 받아쓰기는 알리지 않는다)
static REC_TOLD: Mutex<Option<Instant>> = parking_lot::const_mutex(None);

/// 녹음 상태가 바뀔 때 (main.rs set_rec) — 녹음 시작 · 끝을 휴대폰에 알린다
pub fn on_rec_state(app: &AppHandle, state: crate::RecState) {
    let mut told = REC_TOLD.lock();
    match state {
        crate::RecState::Recording if told.is_none() && !crate::watch::job_running(app) => {
            *told = Some(Instant::now());
            drop(told);
            // 10분 안에 닿지 못하면 버린다 — 늦게 닿은 '녹음 중' 알림은 틀린 알림이다
            tell_phones(app, None, "rec_started", "PC 에서 녹음 중이에요", "", Duration::from_secs(600));
        }
        crate::RecState::Idle => {
            if let Some(started) = told.take() {
                drop(told);
                let mins = (started.elapsed().as_secs() + 30) / 60;
                let body = if mins == 0 { "1분이 안 되는 녹음".to_string() } else { format!("{mins}분 녹음") };
                tell_phones(app, None, "rec_stopped", "PC 녹음이 끝났어요", &body, Duration::from_secs(3600));
            }
        }
        _ => {}
    }
}

/// 회의 앱이 마이크를 쓰기 시작했는데 녹음하지 않고 있다 (meeting.rs)
pub fn tell_meeting(app: &AppHandle, meeting_app: &str, event: Option<&str>) {
    let body = match event {
        Some(e) => format!("{meeting_app} · {e} — PC 에서 받아쓸지 물어보고 있어요"),
        None => format!("{meeting_app} — PC 에서 받아쓸지 물어보고 있어요"),
    };
    tell_phones(app, None, "meeting", "회의가 시작된 것 같아요", &body, Duration::from_secs(300));
}

/// Windows 알림 (휴대폰에서 일어난 일)
fn toast(app: &AppHandle, title: &str, body: &str) {
    use tauri_plugin_notification::NotificationExt;
    if let Err(e) = app.notification().builder().title(title).body(body).show() {
        log::warn!("Windows 알림을 띄우지 못함: {e}");
    }
}

async fn push_subscribe(app: &AppHandle, req: Request<Incoming>, device: &Device) -> Resp {
    let body = match read_small(req, 4096).await {
        Ok(b) => b,
        Err(r) => return r,
    };
    let Ok(sub) = serde_json::from_slice::<crate::push::PushSub>(&body) else {
        return error(StatusCode::BAD_REQUEST, "알림 등록 내용을 읽지 못했어요");
    };
    if let Err(msg) = crate::push::validate(&sub) {
        return error(StatusCode::BAD_REQUEST, msg);
    }
    set_push(app, &device.id, Some(sub));
    log::info!("휴대폰({})이 알림을 등록함", device.label());
    json(StatusCode::OK, &serde_json::json!({ "ok": true }))
}

/// 시험 알림 — 이 휴대폰에만, 보내지는지 기다려 결과를 돌려준다
async fn push_test(app: &AppHandle, device: &Device) -> Resp {
    let (pc_id, pc_name, subs) = subscribers(app, Some(&device.id));
    let Some((_, sub)) = subs.into_iter().next() else {
        return error(StatusCode::CONFLICT, "이 휴대폰은 PC 에 알림을 등록하지 않았어요");
    };
    let notice = crate::push::Notice::new(&pc_id, &pc_name, "test", "시험 알림이에요", "PC 에서 보낸 알림이 잘 와요")
        .with_hosts(host_strings())
        .with_seq(next_seq(app));
    let sent = tokio::task::spawn_blocking(move || crate::push::send(&sub, &notice, Duration::from_secs(600))).await;
    match sent {
        Ok(crate::push::Sent::Ok) => json(StatusCode::OK, &serde_json::json!({ "ok": true })),
        Ok(crate::push::Sent::Gone) => {
            set_push(app, &device.id, None);
            error(StatusCode::GONE, "중계 서버가 이 휴대폰의 알림 주소를 몰라요 — 알림을 다시 켜 주세요")
        }
        Ok(crate::push::Sent::Failed(e)) => error(StatusCode::BAD_GATEWAY, &format!("알림을 보내지 못했어요 ({e})")),
        Err(_) => error(StatusCode::INTERNAL_SERVER_ERROR, "알림을 보내지 못했어요"),
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PhoneEvent {
    kind: String,
    /// 녹음한 시간 (끝났을 때)
    #[serde(default)]
    duration_ms: Option<u64>,
}

/// 휴대폰에서 일어난 일 — Windows 알림으로 보인다
async fn phone_event(app: &AppHandle, req: Request<Incoming>, device: &Device) -> Resp {
    let body = match read_small(req, 1024).await {
        Ok(b) => b,
        Err(r) => return r,
    };
    let Ok(ev) = serde_json::from_slice::<PhoneEvent>(&body) else {
        return error(StatusCode::BAD_REQUEST, "알림 내용을 읽지 못했어요");
    };
    match ev.kind.as_str() {
        "rec_started" => toast(app, "휴대폰에서 녹음을 시작했어요", device.label()),
        "rec_stopped" => {
            let mins = ev.duration_ms.map(|ms| (ms / 1000 + 30) / 60);
            let body = match mins {
                Some(0) => format!("{} · 1분이 안 되는 녹음", device.label()),
                Some(m) => format!("{} · {m}분 녹음", device.label()),
                None => device.label().to_string(),
            };
            toast(app, "휴대폰 녹음이 끝났어요", &body);
        }
        _ => return error(StatusCode::BAD_REQUEST, "모르는 알림이에요"),
    }
    log::info!("휴대폰({})에서 알림: {}", device.label(), ev.kind);
    json(StatusCode::OK, &serde_json::json!({ "ok": true }))
}

/// 기록 파일이 없어서(지워서) 못 읽었는지
fn is_not_found(e: &anyhow::Error) -> bool {
    e.downcast_ref::<std::io::Error>().is_some_and(|e| e.kind() == std::io::ErrorKind::NotFound)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_a_missing_file_counts_as_deleted() {
        let gone = anyhow::Error::from(std::io::Error::new(std::io::ErrorKind::NotFound, "없음"));
        assert!(is_not_found(&gone));
        let locked = anyhow::Error::from(std::io::Error::new(std::io::ErrorKind::PermissionDenied, "잡혀 있음"));
        assert!(!is_not_found(&locked));
        let broken = anyhow::Error::from(serde_json::from_str::<serde_json::Value>("{").unwrap_err());
        assert!(!is_not_found(&broken));
    }

    #[test]
    fn alias_is_cleaned_and_preferred() {
        assert_eq!(clean_alias("  거실 폰
 "), "거실 폰");
        assert_eq!(clean_alias("   "), "");
        assert_eq!(clean_alias(&"가".repeat(80)).chars().count(), 60);
        let mut d = Device { name: "samsung SM-S921N".into(), ..Default::default() };
        assert_eq!(d.label(), "samsung SM-S921N");
        d.alias = "내 폰".into();
        assert_eq!(d.label(), "내 폰");
        // 예전 link.json (alias 없음)도 그대로 읽힌다
        let old: Device = serde_json::from_str(r#"{"id":"a","name":"Pixel 9"}"#).unwrap();
        assert_eq!(old.label(), "Pixel 9");
    }

    #[test]
    fn names_are_shared_from_either_side() {
        let host = host_name();
        let mut b = Book { pc_id: "pc1".into(), ..Default::default() };
        b.devices.push(Device { id: "ph1".into(), name: "samsung SM-S921N".into(), ..Default::default() });
        assert_eq!(b.pc_label(), host, "별명이 없으면 컴퓨터 이름");

        // 휴대폰이 두 이름을 함께 바꾼다
        let req = NamesReq { pc: Some(" 서재 PC ".into()), device: Some("S24".into()) };
        assert!(b.apply_names("ph1", &req));
        assert_eq!(b.pc_label(), "서재 PC");
        assert_eq!(names_json(&b, "ph1")["deviceName"], "S24");
        assert!(!b.apply_names("ph1", &req), "같은 이름이면 바뀐 것이 없다");

        // 없는 칸은 그대로, 빈 값 · 원래 이름은 별명을 지운다
        assert!(b.apply_names("ph1", &NamesReq { pc: Some(String::new()), device: None }));
        assert_eq!(b.pc_label(), host);
        assert_eq!(names_json(&b, "ph1")["deviceName"], "S24");
        assert!(b.apply_names("ph1", &NamesReq { pc: None, device: Some("samsung SM-S921N".into()) }));
        assert_eq!(b.devices[0].alias, "");
        assert!(b.rename_pc(&host) == false && b.pc_alias.is_empty(), "컴퓨터 이름과 같으면 별명을 두지 않는다");

        // 다른 휴대폰의 이름은 바꾸지 못한다 (요청한 휴대폰 것만)
        assert!(!b.apply_names("ph2", &NamesReq { pc: None, device: Some("남의 폰".into()) }));
        assert_eq!(b.rename_device("ph2", "x"), None);

        // 예전 link.json (pcAlias 없음)도 읽힌다
        let old: Book = serde_json::from_str(r#"{"pcId":"a","devices":[]}"#).unwrap();
        assert_eq!(old.pc_label(), host);
    }

    #[test]
    fn names_from_the_phone_are_made_safe() {
        assert_eq!(safe_name("회의 12월 5일.m4a").as_deref(), Some("회의 12월 5일.m4a"));
        assert_eq!(safe_name("../../Windows/evil.m4a").as_deref(), Some("evil.m4a"));
        assert_eq!(safe_name(r"C:\x\..\a.mp3").as_deref(), Some("a.mp3"));
        assert_eq!(safe_name("...hidden.wav").as_deref(), Some("hidden.wav"));
        assert_eq!(safe_name("a?b*c.ogg").as_deref(), Some("abc.ogg"));
        assert_eq!(safe_name("메모.txt"), None);
        assert_eq!(safe_name(""), None);
        assert_eq!(safe_name("noext"), None);
    }

    #[test]
    fn query_values_are_decoded() {
        assert_eq!(query_param(Some("name=%ED%9A%8C%EC%9D%98.m4a&summarize=0"), "name").as_deref(), Some("회의.m4a"));
        assert_eq!(query_param(Some("name=a+b.m4a"), "name").as_deref(), Some("a b.m4a"));
        assert_eq!(query_param(Some("summarize=0"), "summarize").as_deref(), Some("0"));
        assert_eq!(query_param(Some("x=1"), "name"), None);
        assert_eq!(query_param(None, "name"), None);
        assert_eq!(query_param(Some("name=100%"), "name").as_deref(), Some("100%"));
    }

    #[test]
    fn upload_ids_from_the_phone_are_checked() {
        assert_eq!(upload_ids("20261208-150000-abcdef, 20261209-1-a"), ["20261208-150000-abcdef", "20261209-1-a"]);
        assert!(upload_ids("").is_empty());
        assert!(upload_ids("..,../x,a\\b,C:,.part-1").is_empty());
        assert_eq!(upload_ids(&"a,".repeat(300)).len(), 200);
    }

    #[test]
    fn template_ids_from_the_phone_are_checked() {
        assert_eq!(clean_template_id("small_group").as_deref(), Some("small_group"));
        assert_eq!(clean_template_id(" my-1a2b ").as_deref(), Some("my-1a2b"));
        assert_eq!(clean_template_id(""), None);
        assert_eq!(clean_template_id("../x"), None);
        assert_eq!(clean_template_id("회의"), None);
        assert_eq!(clean_template_id(&"a".repeat(65)), None);
    }

    #[test]
    fn constant_time_compare() {
        assert!(same(b"abc", b"abc"));
        assert!(!same(b"abc", b"abd"));
        assert!(!same(b"abc", b"ab"));
    }

    #[test]
    fn a_renamed_tailscale_adapter_is_named_in_the_hint() {
        let wifi = ("Wi-Fi".to_string(), Ipv4Addr::new(192, 168, 0, 5));
        assert!(no_tailscale_text(&[wifi.clone()]).contains("로그인해"));
        let hint = no_tailscale_text(&[wifi, ("회사망".to_string(), Ipv4Addr::new(100, 101, 2, 3))]);
        assert!(hint.contains("'회사망'") && !hint.contains("100.101"), "{hint}");
    }

    /// 시계가 뒤로 가도(NTP 보정 · 손으로 바꿈), 앱을 다시 켜도 순번은 커진다
    #[test]
    fn notice_numbers_grow_even_if_the_clock_goes_back() {
        let mut b = Book::default();
        assert_eq!(b.next_seq(5_000), 5_000);
        assert_eq!(b.next_seq(5_000), 5_001);
        assert_eq!(b.next_seq(1_000), 5_002);
        let mut again: Book = serde_json::from_str(&serde_json::to_string(&b).unwrap()).unwrap();
        assert_eq!(again.next_seq(1_000), 5_003);
        assert_eq!(again.next_seq(9_000), 9_000);
        // 순번이 없던 예전 link.json
        assert_eq!(serde_json::from_str::<Book>(r#"{"pcId":"a"}"#).unwrap().next_seq(7), 7);
    }

    #[test]
    fn only_tailscale_addresses_are_announced() {
        assert!(is_tailscale("Tailscale", &Ipv4Addr::new(100, 123, 134, 41)));
        assert!(is_tailscale("tailscale0", &Ipv4Addr::new(100, 64, 0, 1)));
        assert!(is_tailscale("Tailscale", &Ipv4Addr::new(100, 127, 255, 254)));
        // 같은 Wi-Fi · 가상 어댑터
        assert!(!is_tailscale("Wi-Fi", &Ipv4Addr::new(192, 168, 45, 101)));
        assert!(!is_tailscale("VMware Network Adapter VMnet8", &Ipv4Addr::new(192, 168, 79, 1)));
        assert!(!is_tailscale("vEthernet (WSL (Hyper-V firewall))", &Ipv4Addr::new(172, 24, 240, 1)));
        // 같은 대역이라도 Tailscale 어댑터가 아니면 (통신사 CGNAT)
        assert!(!is_tailscale("Wi-Fi", &Ipv4Addr::new(100, 101, 1, 2)));
        // Tailscale 어댑터라도 대역 밖이면
        assert!(!is_tailscale("Tailscale", &Ipv4Addr::new(100, 128, 0, 1)));
        assert!(!is_tailscale("Tailscale", &Ipv4Addr::new(100, 63, 255, 255)));
    }

    #[test]
    fn only_tailnet_peers_are_let_in() {
        let ok = |s: &str| in_tailnet(&s.parse().unwrap());
        assert!(ok("100.64.0.1") && ok("100.127.255.254"));
        // 같은 Wi-Fi · 인터넷 · 루프백 · IPv6
        for s in ["192.168.0.7", "10.0.0.3", "172.20.1.1", "8.8.8.8", "100.128.0.1", "100.63.0.1", "127.0.0.1", "::1", "fd7a:115c:a1e0::1"] {
            assert!(!ok(s), "{s}");
        }
    }

    fn runtime() -> tokio::runtime::Runtime {
        tokio::runtime::Builder::new_multi_thread().worker_threads(2).enable_all().build().unwrap()
    }

    async fn reaches(ip: Ipv4Addr, port: u16) -> bool {
        let t = tokio::time::timeout(Duration::from_secs(5), tokio::net::TcpStream::connect((ip, port))).await;
        matches!(t, Ok(Ok(_)))
    }

    async fn wait_until(ip: Ipv4Addr, port: u16, want: bool) -> bool {
        let t = Instant::now();
        while t.elapsed() < Duration::from_secs(20) {
            if reaches(ip, port).await == want {
                return true;
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        false
    }

    /// 127.0.0.1 · 127.0.0.2 는 이 PC 의 서로 다른 두 주소 — 0.0.0.0 으로 열면 둘 다 닿는다
    #[test]
    fn listens_only_on_the_given_address_and_follows_it() {
        let (a, b) = (Ipv4Addr::new(127, 0, 0, 1), Ipv4Addr::new(127, 0, 0, 2));
        runtime().block_on(async {
            let first = bind(a, 0).unwrap();
            let port = first.local_addr().unwrap().port();
            let addr = Arc::new(Mutex::new(Some(a)));
            let (stop, stop_rx) = tokio::sync::watch::channel(false);
            let find = {
                let addr = addr.clone();
                move || *addr.lock()
            };
            let task = tokio::spawn(listen(port, Some((a, first)), find, Duration::from_millis(50), stop_rx, |_| {}, |_, _, _, _| {}));
            assert!(wait_until(a, port, true).await);
            assert!(!reaches(b, port).await, "다른 주소로는 닿지 않는다");

            *addr.lock() = Some(b);
            assert!(wait_until(b, port, true).await, "주소가 바뀌면 따라간다");
            assert!(!reaches(a, port).await);

            *addr.lock() = None;
            assert!(wait_until(b, port, false).await, "Tailscale 이 꺼지면 닫는다");

            *addr.lock() = Some(a);
            assert!(wait_until(a, port, true).await, "다시 켜지면 연다");
            stop.send(true).unwrap();
            task.await.unwrap();
            assert!(!reaches(a, port).await);
        });
    }

    #[test]
    fn extra_connections_are_dropped_at_once() {
        runtime().block_on(async {
            let ip = Ipv4Addr::LOCALHOST;
            let first = bind(ip, 0).unwrap();
            let port = first.local_addr().unwrap().port();
            let (_stop, stop_rx) = tokio::sync::watch::channel(false);
            let held = Arc::new(Mutex::new(Vec::new()));
            let keep = held.clone();
            tokio::spawn(listen(port, Some((ip, first)), move || Some(ip), Duration::from_secs(60), stop_rx, |_| {}, move |tcp, _, slot, _| {
                keep.lock().push((tcp, slot));
            }));
            let mut clients = Vec::new();
            for _ in 0..MAX_CONNS + 1 {
                clients.push(tokio::net::TcpStream::connect((ip, port)).await.unwrap());
            }
            // 마지막 하나는 PC 가 끊는다
            let last = clients.last_mut().unwrap();
            let n = tokio::time::timeout(Duration::from_secs(5), tokio::io::AsyncReadExt::read(last, &mut [0u8; 8])).await;
            assert!(matches!(n, Ok(Ok(0)) | Ok(Err(_))), "넘친 연결이 끊기지 않음");
            assert_eq!(held.lock().len(), MAX_CONNS);
        });
    }

    #[test]
    fn unfinished_headers_time_out() {
        runtime().block_on(async {
            let (mut client, server) = tokio::io::duplex(1024);
            let svc = hyper::service::service_fn(|_req: Request<Incoming>| async {
                Ok::<_, std::convert::Infallible>(error(StatusCode::OK, ""))
            });
            let conn = http(Duration::from_millis(200)).serve_connection(hyper_util::rt::TokioIo::new(server), svc);
            tokio::io::AsyncWriteExt::write_all(&mut client, b"GET / HTTP/1.1\r\nHost: x\r\n").await.unwrap();
            let done = tokio::time::timeout(Duration::from_secs(5), conn).await;
            assert!(done.is_ok(), "머리글을 끝내지 않은 연결이 끊기지 않음");
        });
    }

    #[test]
    fn free_space_is_known_on_this_disk() {
        assert!(free_space(&std::env::temp_dir()).is_some_and(|n| n > 0));
        assert_eq!(free_space(Path::new(r"C:\no-such-folder-bd\x")), None);
    }

    #[test]
    fn pair_payload_round_trips() {
        let p = PairPayload {
            v: 1,
            id: "abc".into(),
            n: "내 PC".into(),
            h: vec!["100.101.2.3".into()],
            p: 47821,
            fp: "00".into(),
            c: "code".into(),
        };
        let s = serde_json::to_string(&p).unwrap();
        assert_eq!(serde_json::from_str::<PairPayload>(&s).unwrap(), p);
    }
}
