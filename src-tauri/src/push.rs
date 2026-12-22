//! 휴대폰 알림 — PC 에서 일어난 일(녹음 시작 · 끝, 회의 감지, 휴대폰이 보낸 녹음의 받아 적기 결과)을 등록한 휴대폰에
//! 푸시로 알린다 (docs/LINK.md › 알림)
//!
//! - **ntfy 중계 (UnifiedPush)**: 휴대폰의 ntfy 앱이 준 엔드포인트(https URL)로 보낸다. PC 와 휴대폰이 떨어져 있어도
//!   (Tailscale 이 꺼져 있어도) 닿는다.
//! - **끝에서 끝 암호화 (RFC 8291 · RFC 8188 aes128gcm)**: 휴대폰이 준 공개키(p256dh) · 인증 비밀(auth)로 암호화해
//!   ntfy 는 암호문만 본다.
//! - **잃어버린 엔드포인트는 지운다**: 중계 서버가 404 · 410 을 주면 그 휴대폰의 구독을 지운다 (휴대폰이 다시 등록한다).

use std::time::Duration;

use base64::Engine as _;
use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_128_GCM};
use ring::agreement::{self, EphemeralPrivateKey, UnparsedPublicKey, ECDH_P256};
use ring::hmac;
use ring::rand::{SecureRandom, SystemRandom};
use serde::{Deserialize, Serialize};

/// 엔드포인트 URL 의 최대 길이
const MAX_ENDPOINT: usize = 1000;
/// 레코드 크기 — 한 레코드에 다 넣는다 (ntfy 는 4096 바이트까지 받는다)
const RECORD_SIZE: u32 = 4096;
/// 평문(JSON)의 최대 크기 — 머리(86) + 구분 바이트(1) + 태그(16) 를 더해도 레코드 하나에 들게
pub const MAX_PLAINTEXT: usize = 3000;

/// 휴대폰이 등록한 푸시 구독 (link.json 의 기기마다)
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct PushSub {
    pub endpoint: String,
    /// 휴대폰의 P-256 공개키 (압축하지 않은 65바이트, base64url)
    pub p256dh: String,
    /// 인증 비밀 (16바이트, base64url)
    pub auth: String,
}

fn b64(s: &str) -> Option<Vec<u8>> {
    let s = s.trim().trim_end_matches('=');
    base64::engine::general_purpose::URL_SAFE_NO_PAD.decode(s).ok()
}

/// 구독이 쓸 만한지 — https 만, 사용자 정보 없이, 이 PC · 사설망 주소가 아닌 곳, 키 길이가 맞는 것
pub fn validate(sub: &PushSub) -> Result<(), &'static str> {
    if sub.endpoint.len() > MAX_ENDPOINT {
        return Err("알림 주소가 너무 길어요");
    }
    let url = reqwest::Url::parse(&sub.endpoint).map_err(|_| "알림 주소가 올바르지 않아요")?;
    if url.scheme() != "https" {
        return Err("알림 주소는 https 여야 해요");
    }
    if !url.username().is_empty() || url.password().is_some() {
        return Err("알림 주소에 사용자 정보를 넣을 수 없어요");
    }
    let Some(host) = url.host() else {
        return Err("알림 주소에 서버가 없어요");
    };
    if !public_host(&host) {
        return Err("이 PC · 사설망 주소로는 알림을 보내지 않아요");
    }
    match b64(&sub.p256dh) {
        Some(k) if k.len() == 65 && k[0] == 4 => {}
        _ => return Err("알림 공개키가 올바르지 않아요"),
    }
    match b64(&sub.auth) {
        Some(a) if a.len() == 16 => {}
        _ => return Err("알림 인증 비밀이 올바르지 않아요"),
    }
    Ok(())
}

fn public_host(host: &url::Host<&str>) -> bool {
    use std::net::IpAddr;
    let ip = match host {
        url::Host::Domain(d) => {
            let d = d.trim_end_matches('.').to_ascii_lowercase();
            // 점 없는 이름 · localhost · mDNS · 내부용 이름은 이 PC 나 사설망을 가리킨다
            return d.contains('.')
                && d != "localhost"
                && !d.ends_with(".localhost")
                && !d.ends_with(".local")
                && !d.ends_with(".internal")
                && !d.ends_with(".lan")
                && !d.ends_with(".home.arpa")
                && !d.ends_with(".ts.net");
        }
        url::Host::Ipv4(a) => IpAddr::V4(*a),
        url::Host::Ipv6(a) => IpAddr::V6(*a),
    };
    match ip {
        IpAddr::V4(a) => {
            let [o1, o2, ..] = a.octets();
            !(a.is_private()
                || a.is_loopback()
                || a.is_link_local()
                || a.is_unspecified()
                || a.is_broadcast()
                || a.is_multicast()
                || (o1 == 100 && (64..128).contains(&o2)))
        }
        IpAddr::V6(a) => {
            let first = a.segments()[0];
            !(a.is_loopback()
                || a.is_unspecified()
                || a.is_multicast()
                || (first & 0xfe00) == 0xfc00
                || (first & 0xffc0) == 0xfe80
                || a.to_ipv4_mapped().is_some())
        }
    }
}

// ───────────────────────── 암호화 (RFC 8291) ─────────────────────────

fn hmac256(key: &[u8], data: &[&[u8]]) -> [u8; 32] {
    let k = hmac::Key::new(hmac::HMAC_SHA256, key);
    let mut ctx = hmac::Context::with_key(&k);
    for d in data {
        ctx.update(d);
    }
    let mut out = [0u8; 32];
    out.copy_from_slice(ctx.sign().as_ref());
    out
}

/// ECDH 비밀까지 정해진 다음의 암호화 — 머리(salt · rs · keyid) + 암호문 한 레코드
fn seal_with(ecdh: &[u8], as_pub: &[u8], ua_pub: &[u8], auth: &[u8], salt: &[u8; 16], plain: &[u8]) -> Vec<u8> {
    // IKM = HKDF(auth, ecdh, "WebPush: info" 0 ua_pub as_pub, 32)
    let prk_key = hmac256(auth, &[ecdh]);
    let ikm = hmac256(&prk_key, &[b"WebPush: info\0", ua_pub, as_pub, &[1]]);
    // CEK · NONCE = HKDF(salt, IKM, ...)
    let prk = hmac256(salt, &[&ikm]);
    let cek = hmac256(&prk, &[b"Content-Encoding: aes128gcm\0", &[1]]);
    let nonce = hmac256(&prk, &[b"Content-Encoding: nonce\0", &[1]]);

    let key = LessSafeKey::new(UnboundKey::new(&AES_128_GCM, &cek[..16]).expect("16바이트 키"));
    let mut nonce12 = [0u8; 12];
    nonce12.copy_from_slice(&nonce[..12]);
    let mut body = Vec::with_capacity(plain.len() + 17);
    body.extend_from_slice(plain);
    body.push(2); // 마지막 레코드 구분자
    key.seal_in_place_append_tag(Nonce::assume_unique_for_key(nonce12), Aad::empty(), &mut body)
        .expect("AES-GCM 암호화");

    let mut out = Vec::with_capacity(21 + as_pub.len() + body.len());
    out.extend_from_slice(salt);
    out.extend_from_slice(&RECORD_SIZE.to_be_bytes());
    out.push(as_pub.len() as u8);
    out.extend_from_slice(as_pub);
    out.extend_from_slice(&body);
    out
}

/// 휴대폰의 공개키 · 인증 비밀로 평문을 암호화한다 (보낼 때마다 새 임시 키 · salt)
pub fn seal(sub: &PushSub, plain: &[u8]) -> Result<Vec<u8>, String> {
    if plain.len() > MAX_PLAINTEXT {
        return Err("알림 내용이 너무 커요".into());
    }
    let ua_pub = b64(&sub.p256dh).ok_or("알림 공개키가 올바르지 않아요")?;
    let auth = b64(&sub.auth).ok_or("알림 인증 비밀이 올바르지 않아요")?;
    let rng = SystemRandom::new();
    let mut salt = [0u8; 16];
    rng.fill(&mut salt).map_err(|_| "난수를 만들지 못했어요")?;
    let private = EphemeralPrivateKey::generate(&ECDH_P256, &rng).map_err(|_| "임시 키를 만들지 못했어요")?;
    let as_pub = private.compute_public_key().map_err(|_| "임시 키를 만들지 못했어요")?;
    let as_pub = as_pub.as_ref().to_vec();
    agreement::agree_ephemeral(private, &UnparsedPublicKey::new(&ECDH_P256, &ua_pub), |ecdh| {
        seal_with(ecdh, &as_pub, &ua_pub, &auth, &salt, plain)
    })
    .map_err(|_| "알림 공개키로 키를 맞추지 못했어요".to_string())
}

// ───────────────────────── 보낼 내용 ─────────────────────────

/// 휴대폰에 보내는 알림 (암호화 전 JSON)
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Notice {
    pub v: u32,
    /// 같은 알림을 두 번 받았을 때 알아보는 번호
    pub id: String,
    pub pc_id: String,
    pub pc_name: String,
    /// rec_started · rec_stopped · meeting · phone_done · phone_failed · test
    pub kind: String,
    pub title: String,
    pub body: String,
    /// 일이 일어난 때 (유닉스 밀리초) — 녹음 중 알림의 경과 시간을 맞춘다
    pub ts: i64,
    /// 이 PC 의 지금 주소 — 주소가 바뀌어 휴대폰이 닿지 못해도 알림은 닿으니 여기서 새 주소를 받는다
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub hosts: Vec<String>,
    /// 이 PC 가 보낸 알림의 순번 — 늘 커진다. 늦게 닿은 녹음 알림을 PC 시계(ts)가 아니라 이것으로 가린다
    pub seq: i64,
}

/// 글자 수로 자른다 (UTF-8 바이트가 넘치지 않게 — 한글 한 자는 3바이트)
fn clip(s: &str, max_chars: usize) -> String {
    if s.chars().count() <= max_chars {
        return s.to_string();
    }
    let mut out: String = s.chars().take(max_chars.saturating_sub(1)).collect();
    out.push('…');
    out
}

impl Notice {
    pub fn new(pc_id: &str, pc_name: &str, kind: &str, title: &str, body: &str) -> Self {
        let mut id = [0u8; 8];
        let _ = SystemRandom::new().fill(&mut id);
        Self {
            v: 1,
            id: hex::encode(id),
            pc_id: pc_id.to_string(),
            pc_name: clip(pc_name, 60),
            kind: kind.to_string(),
            title: clip(title, 80),
            // 한글 700자 ≈ 2100바이트 — 나머지 필드를 더해도 MAX_PLAINTEXT 안에 든다
            body: clip(body, 700),
            ts: chrono::Utc::now().timestamp_millis(),
            hosts: Vec::new(),
            seq: 0,
        }
    }

    pub fn with_seq(mut self, seq: i64) -> Self {
        self.seq = seq;
        self
    }

    /// 주소는 네 개까지 (알림 크기를 넘기지 않게)
    pub fn with_hosts(mut self, mut hosts: Vec<String>) -> Self {
        hosts.truncate(4);
        self.hosts = hosts;
        self
    }

    pub fn to_json(&self) -> Vec<u8> {
        serde_json::to_vec(self).unwrap_or_default()
    }
}

// ───────────────────────── 보내기 ─────────────────────────

#[derive(Debug, PartialEq, Eq)]
pub enum Sent {
    Ok,
    /// 중계 서버가 이 엔드포인트를 모른다 (404 · 410) — 구독을 지운다
    Gone,
    Failed(String),
}

/// 한 휴대폰에 보낸다 (블로킹 — 별도 스레드에서 부른다)
pub fn send(sub: &PushSub, notice: &Notice, ttl: Duration) -> Sent {
    let body = match seal(sub, &notice.to_json()) {
        Ok(b) => b,
        Err(e) => return Sent::Failed(e),
    };
    // 다른 주소로 돌려보내는 답은 따르지 않는다 — validate 를 통과한 공개 주소가 이 PC · 사설망으로 넘기지 못하게
    let client = reqwest::blocking::Client::builder()
        .timeout(Duration::from_secs(15))
        .redirect(reqwest::redirect::Policy::none())
        .build();
    let client = match client {
        Ok(c) => c,
        Err(e) => return Sent::Failed(e.to_string()),
    };
    let r = client
        .post(&sub.endpoint)
        .header("Content-Encoding", "aes128gcm")
        .header("Content-Type", "application/octet-stream")
        .header("TTL", ttl.as_secs().to_string())
        .header("Urgency", "high")
        .body(body)
        .send();
    match r {
        Ok(resp) if resp.status().is_success() => Sent::Ok,
        Ok(resp) if matches!(resp.status().as_u16(), 404 | 410) => Sent::Gone,
        Ok(resp) => Sent::Failed(refused(resp.status().as_u16())),
        Err(e) => Sent::Failed(if e.is_timeout() { "중계 서버가 답하지 않아요".into() } else { e.to_string() }),
    }
}

/// 중계 서버가 받지 않은 까닭 — 시험 알림의 결과로 휴대폰에 그대로 보인다
fn refused(status: u16) -> String {
    match status {
        // ntfy 는 듣고 있는 구독자가 없는 UnifiedPush 주소로는 받지 않는다 (50701). 막 설치하고 한 번도 열지 않은 ntfy 는
        // Android 가 뒤에서 듣기 서비스를 띄우지 못하게 해 이렇게 된다 — 한 번 열면 그 뒤로는 스스로 듣는다
        507 => "휴대폰의 ntfy 가 알림을 기다리고 있지 않아요 — 휴대폰에서 ntfy 앱을 한 번 열어 주세요".into(),
        429 => "중계 서버가 잠시 너무 많이 보냈다고 해요 — 조금 뒤에 다시 해 주세요".into(),
        s => format!("중계 서버가 {s} 을 돌려줬어요"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn d(s: &str) -> Vec<u8> {
        b64(s).unwrap()
    }

    /// RFC 8291 부록 A 의 예
    #[test]
    fn matches_rfc8291_example() {
        let plain = d("V2hlbiBJIGdyb3cgdXAsIEkgd2FudCB0byBiZSBhIHdhdGVybWVsb24");
        let as_pub = d("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8");
        let ua_pub = d("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4");
        let auth = d("BTBZMqHH6r4Tts7J_aSIgg");
        let ecdh = d("kyrL1jIIOHEzg3sM2ZWRHDRB62YACZhhSlknJ672kSs");
        let mut salt = [0u8; 16];
        salt.copy_from_slice(&d("DGv6ra1nlYgDCS1FRnbzlw"));
        let out = seal_with(&ecdh, &as_pub, &ua_pub, &auth, &salt, &plain);
        let mut want = d("DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8");
        want.extend(d("8pfeW0KbunFT06SuDKoJH9Ql87S1QUrdirN6GcG7sFz1y1sqLgVi1VhjVkHsUoEsbI_0LpXMuGvnzQ"));
        assert_eq!(out, want);
    }

    fn sub(endpoint: &str) -> PushSub {
        PushSub {
            endpoint: endpoint.into(),
            p256dh: "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4".into(),
            auth: "BTBZMqHH6r4Tts7J_aSIgg".into(),
        }
    }

    #[test]
    fn only_public_https_endpoints_are_accepted() {
        assert!(validate(&sub("https://ntfy.sh/upAbC123?up=1")).is_ok());
        assert!(validate(&sub("https://push.example.com:8443/x")).is_ok());
        for bad in [
            "http://ntfy.sh/x",
            "https://user:pw@ntfy.sh/x",
            "https://localhost/x",
            "https://ntfy/x",
            "https://printer.local/x",
            "https://pc.tail1234.ts.net/x",
            "https://127.0.0.1/x",
            "https://192.168.0.10/x",
            "https://10.1.2.3/x",
            "https://100.101.1.2/x",
            "https://169.254.1.1/x",
            "https://[::1]/x",
            "https://[fd00::1]/x",
            "https://[::ffff:192.168.0.1]/x",
            "not a url",
        ] {
            assert!(validate(&sub(bad)).is_err(), "{bad}");
        }
        assert!(validate(&sub(&format!("https://ntfy.sh/{}", "a".repeat(1000)))).is_err());
        let mut s = sub("https://ntfy.sh/x");
        s.auth = "AAAA".into();
        assert!(validate(&s).is_err());
        let mut s = sub("https://ntfy.sh/x");
        s.p256dh = "BTBZMqHH6r4Tts7J_aSIgg".into();
        assert!(validate(&s).is_err());
    }

    #[test]
    fn sealed_message_has_one_record_with_a_fresh_key() {
        let s = sub("https://ntfy.sh/x");
        let a = seal(&s, b"hello").unwrap();
        let b = seal(&s, b"hello").unwrap();
        assert_eq!(&a[16..20], &RECORD_SIZE.to_be_bytes());
        assert_eq!(a[20], 65);
        assert_eq!(a.len(), 21 + 65 + 5 + 1 + 16);
        assert_ne!(a, b, "salt · 임시 키는 보낼 때마다 달라야 한다");
        assert!(seal(&s, &vec![b'x'; MAX_PLAINTEXT + 1]).is_err());
    }

    #[test]
    fn a_relay_refusal_says_what_to_do() {
        assert!(refused(507).contains("ntfy 앱을 한 번 열어"));
        assert!(refused(429).contains("조금 뒤에"));
        assert_eq!(refused(500), "중계 서버가 500 을 돌려줬어요");
    }

    /// 실제 ntfy.sh 로 보내고 구독으로 되받아, 중계 서버가 암호문을 바이트 그대로 전하는지 본다 (네트워크 — 손으로만:
    /// `cargo test -p badasugi --bin badasugi ntfy_relays -- --ignored`)
    #[test]
    #[ignore]
    fn ntfy_relays_the_ciphertext_unchanged() {
        use std::io::BufRead;
        let mut id = [0u8; 6];
        SystemRandom::new().fill(&mut id).unwrap();
        let topic = format!("up{}", hex::encode(id));
        // 구독부터 (UnifiedPush 토픽은 구독자가 있어야 받는다)
        let url = format!("https://ntfy.sh/{topic}/json");
        let (tx, rx) = std::sync::mpsc::channel();
        std::thread::spawn(move || {
            let resp = reqwest::blocking::Client::builder().timeout(Duration::from_secs(40)).build().unwrap().get(&url).send().unwrap();
            for line in std::io::BufReader::new(resp).lines() {
                let v: serde_json::Value = serde_json::from_str(&line.unwrap()).unwrap();
                if v["event"] == "open" {
                    tx.send(None).unwrap();
                } else if v["event"] == "message" {
                    tx.send(Some(v)).unwrap();
                    return;
                }
            }
        });
        assert!(rx.recv_timeout(Duration::from_secs(15)).unwrap().is_none(), "구독이 열리지 않음");
        let s = sub(&format!("https://ntfy.sh/{topic}?up=1"));
        let n = Notice::new("pc", "시험 PC", "test", "시험", &"가".repeat(700));
        // 보낸 암호문을 알아야 비교할 수 있으니 send 와 같은 머리로 직접 보낸다
        let body = seal(&s, &n.to_json()).unwrap();
        let r = reqwest::blocking::Client::new()
            .post(&s.endpoint)
            .header("Content-Encoding", "aes128gcm")
            .header("TTL", "60")
            .body(body.clone())
            .send()
            .unwrap();
        assert!(r.status().is_success(), "ntfy 가 받지 않음: {}", r.status());
        let m = rx.recv_timeout(Duration::from_secs(20)).unwrap().expect("메시지");
        let got = if m["encoding"] == "base64" {
            base64::engine::general_purpose::STANDARD.decode(m["message"].as_str().unwrap()).unwrap()
        } else {
            m["message"].as_str().unwrap().as_bytes().to_vec()
        };
        assert_eq!(got, body, "중계 서버가 암호문을 바꿈");
        // 실제 보내기 함수(머리 · TTL · Urgency)도 받아 주는지
        assert_eq!(send(&s, &n, Duration::from_secs(60)), Sent::Ok);
    }

    #[test]
    fn long_notices_fit_in_one_record() {
        let long = "가".repeat(5000);
        let n = Notice::new("pc", &long, "test", &long, &long).with_hosts(vec!["100.127.255.255".into(); 9]).with_seq(i64::MAX);
        assert_eq!(n.hosts.len(), 4);
        assert!(n.to_json().len() <= MAX_PLAINTEXT, "{}", n.to_json().len());
        assert!(n.body.ends_with('…'));
    }
}
