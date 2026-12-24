//! 회의 기록: 진행 중 자동 저장(JSON + Markdown), 기록 목록, 내보내기

use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant, SystemTime};

use anyhow::{anyhow, Result};
use badasugi_core::diarize::{match_voices, KnownVoice, SpeakerVoice, UtteranceVoice};
use parking_lot::Mutex;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Utterance {
    pub id: u64,
    pub start_ms: u64,
    pub end_ms: u64,
    pub speaker: Option<u32>,
    pub text: String,
    /// 사람이 글을 고친 문장 (화면에서 고쳐 저장할 때 앱이 표시한다) — 녹음 뒤 다시 받아 적기가 건드리지 않는다
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub edited: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct SessionDoc {
    pub version: u32,
    /// 파일 이름 (확장자 제외)
    pub id: String,
    pub title: String,
    /// "2026-11-12 14:30"
    pub started_at: String,
    pub duration_ms: u64,
    pub engine: String,
    /// 화자 번호 → 이름 (바꾼 경우만)
    pub speakers: BTreeMap<u32, String>,
    pub utterances: Vec<Utterance>,
    pub summary: Option<String>,
    /// 사람이 요약을 직접 고쳤다 (AI 로 다시 요약하기 전에 물어본다)
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub summary_edited: bool,
    /// 마지막 AI 요약에 쓴 요약 틀 id (다시 요약하면 이 틀로) — 틀이 생기기 전 요약은 없음 = 일반 회의
    #[serde(skip_serializing_if = "Option::is_none")]
    pub summary_template: Option<String>,
    /// 회의를 보면서 적은 메모 (사람만 고친다). `[시각]` 으로 시작하는 줄은 그 시각 문장에 단 코멘트다
    /// ([`note_comments`]) — 코멘트는 따로 저장하지 않고 메모 한 곳에만 있다.
    #[serde(skip_serializing_if = "String::is_empty")]
    pub notes: String,
    /// 예전 버전(0.4.9 까지)의 문장 코멘트: 발화 id → 코멘트. 읽을 때 메모의 `[시각]` 줄로 옮기고
    /// ([`SessionDoc::fold_comments`]) 비우므로 새로 저장하는 파일에는 남지 않는다.
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    pub comments: BTreeMap<u64, String>,
    pub audio_file: Option<String>,
    /// 합친 화자: 원래 번호 → 합쳐진 번호 (녹음 중 새로 들어오는 발화에도 적용)
    pub speaker_map: BTreeMap<u32, u32>,
    /// 자동으로 붙인 제목이면 요약 때 AI 가 제안한 제목으로 바꾼다
    pub auto_title: bool,
    /// 일정(Outlook)에서 가져온 참석자 — 화자 이름을 바꿀 때 고를 수 있게
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub attendees: Vec<String>,
    /// 파일 받아쓰기라면 원본 파일 이름
    pub source_file: Option<String>,
    /// 파일 받아쓰기라면 원본 파일 전체 경로 (다시 듣기용)
    pub source_path: Option<String>,
    /// 화면에서 지운 발화 id (저장 요청에만 쓰고 파일에는 남기지 않는다)
    #[serde(skip_serializing)]
    pub deleted: Vec<u64>,
    /// 회의 후 화자 다시 정리를 반영할 때마다 1씩 오른다. 이보다 오래된 화면 사본이 늦게 저장되면
    /// 화자 배정 · 이름은 지키고 제목 · 글자 · 삭제만 반영한다 (정리 결과를 덮어쓰지 않게).
    pub speaker_rev: u32,
    /// 회의 후 화자 다시 정리 전(녹음 중에 정해진) 화자 배정 · 이름 — 정리가 마음에 들지 않으면 되돌린다
    #[serde(skip_serializing_if = "Option::is_none")]
    pub before_refine: Option<SpeakerSnapshot>,
    /// 회의에 묻고 받은 답 (오래된 것부터). 앱만 고친다 — 화면 사본을 저장할 때는 저장된 것을 지킨다
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub qa: Vec<QaItem>,
    /// 문장 번역 (녹음 중 실시간 번역 · 번역 단추). 앱만 고친다 — 화면 사본을 저장할 때는 저장된 것을 지킨다
    #[serde(skip_serializing_if = "Option::is_none")]
    pub translation: Option<crate::translate::Translation>,
    /// 녹음 뒤 더 정확한 모델로 다시 받아 적기 (redo.rs). 앱만 고친다 — 화면 사본을 저장할 때는 저장된 것을 지킨다
    #[serde(skip_serializing_if = "Option::is_none")]
    pub redo: Option<Redo>,
    /// 다시 받아 적은 글을 넣거나 되돌릴 때마다 1씩 오른다 (화면에도 알린다). 이보다 오래된 화면 사본이 늦게 저장되면
    /// 고치지 않은 문장은 다시 받아 적은 글을 지킨다 — 다시 받아 적은 뒤의 사본에서 원래 글로 고친 것은 그대로
    #[serde(skip_serializing_if = "is_zero")]
    pub redo_rev: u32,
}

fn is_zero(n: &u32) -> bool {
    *n == 0
}

/// 녹음 뒤 다시 받아 적기의 진행 · 바꾼 문장
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Redo {
    /// 다시 받아 적는 모델 (설정의 모델 id 또는 모델 폴더의 파일 이름)
    pub model: String,
    /// 이 시각(ms)에 시작하는 문장까지 다시 받아 적었다 — 멈췄다 이어서 할 때 그 뒤부터
    pub done_ms: Option<u64>,
    pub finished: bool,
    /// 바꾼 문장: 발화 id → 원래 글 · 바꾼 글 (되돌리기 · 늦게 도착한 화면 사본 맞추기)
    pub changed: BTreeMap<u64, RedoChange>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct RedoChange {
    /// 처음 글 (되돌리면 이 글로)
    pub before: String,
    pub after: String,
    /// 그 사이 다시 받아 적기가 바꾼 중간 글 (모델을 바꿔 다시 받아 적은 경우) — 늦게 도착한 옛 사본의 글인지 가린다
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub between: Vec<String>,
}

impl RedoChange {
    /// 다시 받아 적기가 이 문장에서 바꿔 치운 글인지 (처음 글 · 중간 글)
    fn replaced(&self, text: &str) -> bool {
        self.before == text || self.between.iter().any(|t| t == text)
    }
}

/// 다시 받아 적어 바꾼 문장 하나 (화면에 알린다)
#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RedoEdit {
    pub id: u64,
    /// 바꾸기 전 글 — 화면도 이 글 그대로일 때만 바꾼다 (그 사이 화면에서 고친 문장은 두게)
    pub before: String,
    pub text: String,
}

/// 내보내기의 녹취록 — 원문 · 번역 · 둘 다 (번역이 없는 문장은 원문)
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum TrMode {
    #[default]
    Orig,
    Tr,
    Both,
}

impl TrMode {
    pub fn parse(s: Option<&str>) -> Self {
        match s {
            Some("tr") => TrMode::Tr,
            Some("both") => TrMode::Both,
            _ => TrMode::Orig,
        }
    }
}

/// 묻고 답한 것 하나를 내용으로 찾아 지운다 (없으면 그대로). `item` 이 없으면 모두
pub fn remove_qa(qa: &mut Vec<QaItem>, item: Option<&QaItem>) {
    match item {
        Some(x) => {
            if let Some(i) = qa.iter().position(|y| y == x) {
                qa.remove(i);
            }
        }
        None => qa.clear(),
    }
}

/// 회의에 묻고 받은 답 하나
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct QaItem {
    pub q: String,
    pub a: String,
    /// 물은 때 "2026-11-19 14:30"
    pub at: String,
    /// 답한 모델
    pub model: String,
    /// 회의가 길어 녹취록 일부만 보고 답했다
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub partial: bool,
}

/// 한 시점의 화자 배정 · 이름
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct SpeakerSnapshot {
    /// 화자 번호 → 이름
    pub speakers: BTreeMap<u32, String>,
    /// [발화 id, 화자] — 화자가 없는 발화는 뺀다
    pub assign: Vec<(u64, u32)>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SearchHit {
    #[serde(flatten)]
    pub meta: SessionMeta,
    /// 찾은 곳 앞뒤 문장
    pub snippet: String,
    pub hits: usize,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionMeta {
    pub id: String,
    pub title: String,
    pub started_at: String,
    pub duration_ms: u64,
    pub count: usize,
    pub speakers: usize,
    pub preview: String,
}

/// 회의가 끝난 뒤 목소리로 이름을 붙이려면 그 화자가 이만큼(초) 말해야 한다
const NAME_MIN_SECS: f32 = 8.0;

/// 다시 정리를 반영한 결과
#[derive(Debug)]
pub struct Refined {
    /// 화자가 바뀐 문장 수
    pub moved: usize,
    /// 목소리가 있는 화자 수
    pub speakers: usize,
    /// 목소리로 새로 이름을 붙인 화자 수
    pub named: usize,
}

fn resolve_with(map: &BTreeMap<u32, u32>, s: Option<u32>) -> Option<u32> {
    let mut s = s?;
    for _ in 0..16 {
        match map.get(&s) {
            Some(&t) if t != s => s = t,
            _ => break,
        }
    }
    Some(s)
}

/// 기본 화자 이름 "화자 3" → 3 (사람이 붙인 이름이면 None)
fn default_speaker_no(name: &str) -> Option<u32> {
    let n = name.strip_prefix("화자 ")?;
    n.bytes().all(|b| b.is_ascii_digit()).then(|| n.parse().ok()).flatten()
}

/// 글 속 기본 화자 이름 "화자 3"(또는 "화자3")을 번호표대로 한 번에 바꾼다 (바꾼 이름이 다시 바뀌지 않게).
/// "발화자 3" · "화자 30" · "화자 3명" 은 그 화자가 아니므로 그대로. 화면(ui/app.js `SPK_DEFAULT_RE`)과 같은 규칙
fn replace_default_speakers(text: &str, map: &BTreeMap<u32, String>) -> String {
    const KEY: &str = "화자";
    if map.is_empty() {
        return text.to_string();
    }
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(i) = rest.find(KEY) {
        // 앞 글자는 이미 내보낸 글의 끝 (바꿔 넣은 이름이 아니라 원래 글로 본다)
        let prev = text[..text.len() - rest.len() + i].chars().next_back();
        out.push_str(&rest[..i]);
        let after = &rest[i + KEY.len()..];
        let digits = after.strip_prefix(' ').unwrap_or(after);
        let len = digits.bytes().take_while(u8::is_ascii_digit).count();
        let name = (len > 0 && !prev.is_some_and(char::is_alphanumeric) && !digits[len..].starts_with('명'))
            .then(|| digits[..len].parse::<u32>().ok())
            .flatten()
            .and_then(|n| map.get(&n));
        match name {
            Some(name) => {
                out.push_str(name);
                rest = &digits[len..];
            }
            None => {
                out.push_str(KEY);
                rest = after;
            }
        }
    }
    out.push_str(rest);
    out
}

/// AI 에 보내는 녹취록([`SessionDoc::to_ai_text`])에서 한 사람이 길게 이어 말한 문단은, 앞에 적은 시각에서
/// 이만큼 지난 문장 앞에 시각을 다시 적는다. 근거 시각이 실제 문장보다 이보다 많이 앞서지 않는다
pub const AI_TIME_EVERY_MS: u64 = 10_000;

pub fn fmt_time(ms: u64) -> String {
    let s = ms / 1000;
    if s >= 3600 {
        format!("{}:{:02}:{:02}", s / 3600, (s / 60) % 60, s % 60)
    } else {
        format!("{:02}:{:02}", s / 60, s % 60)
    }
}

/// 메모 속 코멘트 하나: `[시각]` 으로 시작하는 줄부터 다음 `[시각]` 줄 · 빈 줄 바로 앞까지.
/// (`- [12:34] …` 처럼 목록 표시가 앞에 있어도 된다)
#[derive(Debug, Clone, PartialEq)]
pub struct NoteComment {
    /// 적힌 시각 (ms)
    pub ms: u64,
    /// 메모의 몇째 줄부터 (0부터, `\n` 기준)
    pub from: usize,
    /// 몇째 줄 앞까지
    pub to: usize,
    /// 시각을 뺀 글 (여러 줄이면 줄바꿈으로 잇는다)
    pub text: String,
}

/// 줄이 `[mm:ss]` · `[h:mm:ss]` 로 시작하면 (시각 ms, 시각 뒤의 글)
fn parse_stamp(line: &str) -> Option<(u64, &str)> {
    let mut s = line.trim_start();
    if let Some(r) = s.strip_prefix(['-', '*']) {
        if r.starts_with(char::is_whitespace) {
            s = r.trim_start();
        }
    }
    let r = s.strip_prefix('[')?;
    let end = r.find(']')?;
    let parts: Vec<&str> = r[..end].split(':').collect();
    if !(2..=3).contains(&parts.len())
        || parts.iter().any(|p| p.is_empty() || p.len() > 3 || !p.bytes().all(|b| b.is_ascii_digit()))
        || parts[parts.len() - 1].len() != 2
    {
        return None;
    }
    let n: Vec<u64> = parts.iter().filter_map(|p| p.parse().ok()).collect();
    let (h, m, sec) = if n.len() == 3 { (n[0], n[1], n[2]) } else { (0, n[0], n[1]) };
    if sec >= 60 || (n.len() == 3 && m >= 60) {
        return None;
    }
    let rest = &r[end + 1..];
    Some(((h * 3600 + m * 60 + sec) * 1000, rest.strip_prefix(' ').unwrap_or(rest)))
}

/// 메모에서 코멘트(`[시각]` 줄)를 찾는다 — 글이 없는 시각 줄은 코멘트가 아니다
pub fn note_comments(notes: &str) -> Vec<NoteComment> {
    let lines: Vec<&str> = notes.split('\n').collect();
    let mut out = Vec::new();
    let mut i = 0;
    while i < lines.len() {
        let Some((ms, first)) = parse_stamp(lines[i]) else {
            i += 1;
            continue;
        };
        let from = i;
        let mut text = vec![first.trim_end()];
        i += 1;
        while i < lines.len() && !lines[i].trim().is_empty() && parse_stamp(lines[i]).is_none() {
            text.push(lines[i].trim_end());
            i += 1;
        }
        let text = text.join("\n").trim().to_string();
        if !text.is_empty() {
            out.push(NoteComment { ms, from, to: i, text });
        }
    }
    out
}

/// 화자 한 명의 발언 통계 ([`SessionDoc::speaker_stats`])
#[derive(Debug, Clone, PartialEq)]
pub struct SpeakerStat {
    /// 화자 번호 (합친 화자를 따라간 번호)
    pub speaker: u32,
    /// 말한 시간 — 문장 길이의 합 (ms)
    pub ms: u64,
    /// 발언 수 — 같은 화자가 15초 안에 이어 말한 문장은 한 번 (녹취록의 문단과 같은 묶음)
    pub turns: usize,
    /// 가장 길게 이어 말한 발언의 길이 · 시작 시각 (ms)
    pub longest_ms: u64,
    pub longest_at: u64,
}

/// 걸린 시간을 읽기 좋게: "45초" · "3분 12초" · "3분" · "1시간 5분"
pub fn fmt_dur(ms: u64) -> String {
    let s = (ms + 500) / 1000;
    match s {
        0..=59 => format!("{s}초"),
        60..=3599 if s % 60 == 0 => format!("{}분", s / 60),
        60..=3599 => format!("{}분 {}초", s / 60, s % 60),
        _ if (s / 60) % 60 == 0 => format!("{}시간", s / 3600),
        _ => format!("{}시간 {}분", s / 3600, (s / 60) % 60),
    }
}

/// 파일 이름을 화면 · 제목에 보일 모양으로 — 휴대폰은 파일 이름에 못 쓰는 ':' 를 비슷한 '∶'(U+2236)로 바꿔 보낸다
pub fn shown_name(name: &str) -> String {
    name.replace('\u{2236}', ":")
}

/// 요약이 제안한 제목을 자동 제목 뒤에 붙인다: "12월 03일 15:33 회의" + "MIS 개발 회의"
/// → "12월 03일 15:33 회의 - MIS 개발 회의". 날짜(언제 한 회의인지)는 남기고 무슨 회의인지를 더한다.
/// 모델이 자동 제목까지 되풀이해 적었으면 한 번만, 자동 제목이 비어 있으면 제안한 제목만
pub fn with_ai_title(base: &str, ai: &str) -> String {
    let (base, ai) = (base.trim(), ai.trim());
    if base.is_empty() || ai.starts_with(base) {
        return ai.to_string();
    }
    format!("{base} - {ai}")
}

/// 중요 표시 ⭐ 코멘트면 ⭐ 뒤의 글(없으면 빈 글) — 메모의 `[12:34] ⭐` · `[12:34] ⭐ 가격 다시 확인` 줄.
/// (화면의 ⭐ 단축키 · 문장 도구가 이렇게 적는다. 화면 쪽 app.js 의 starNote 와 같은 규칙)
pub fn star_note(text: &str) -> Option<&str> {
    let rest = text.strip_prefix('⭐')?;
    Some(rest.trim_start_matches('\u{FE0F}').trim_start())
}

/// 메모에 `[시각] 글` 코멘트를 시각 순서에 맞는 자리에 넣는다: 시각이 같거나 이른 코멘트 중 메모에서
/// 마지막 것 바로 뒤, 그런 게 없으면 더 늦은 첫 코멘트 바로 앞, 코멘트가 하나도 없으면 맨 끝.
/// (빈 줄은 코멘트를 끝내므로 글 속 빈 줄은 뺀다)
pub fn insert_note_comment(notes: &str, ms: u64, text: &str) -> String {
    let body: Vec<&str> = text.lines().map(str::trim_end).filter(|l| !l.trim().is_empty()).collect();
    let Some(first) = body.first() else {
        return notes.to_string();
    };
    let mut add = vec![format!("[{}] {}", fmt_time(ms), first.trim_start())];
    add.extend(body[1..].iter().map(|s| s.to_string()));
    let blocks = note_comments(notes);
    let at = blocks
        .iter()
        .filter(|b| b.ms <= ms)
        .last()
        .map(|b| b.to)
        .or_else(|| blocks.iter().find(|b| b.ms > ms).map(|b| b.from));
    let mut lines: Vec<String> = if notes.is_empty() {
        Vec::new()
    } else {
        notes.split('\n').map(String::from).collect()
    };
    let at = at.unwrap_or_else(|| {
        // 맨 끝에: 끝 줄바꿈(마지막 빈 줄)은 그대로 끝에 둔다
        if lines.last().is_some_and(|l| l.is_empty()) {
            lines.len() - 1
        } else {
            lines.len()
        }
    });
    lines.splice(at..at, add);
    lines.join("\n")
}

impl SessionDoc {
    pub fn new(engine: String) -> Self {
        let now = chrono::Local::now();
        Self {
            version: 1,
            id: now.format("%Y-%m-%d_%H%M%S").to_string(),
            title: format!("{} 회의", now.format("%m월 %d일 %H:%M")),
            started_at: now.format("%Y-%m-%d %H:%M").to_string(),
            engine,
            auto_title: true,
            ..Default::default()
        }
    }

    /// 합친 화자를 따라가 최종 화자 번호를 돌려준다
    pub fn resolve(&self, s: Option<u32>) -> Option<u32> {
        resolve_with(&self.speaker_map, s)
    }

    /// 회의가 끝난 뒤 다시 정리한 화자를 반영한다.
    ///
    /// - `labels`: [발화 id, 실시간 화자, 다시 정리한 화자]. 사람이 직접 화자를 바꾼 문장은 건드리지 않고,
    ///   녹음 중에 합친 화자(`speaker_map`)는 그대로 지킨다 (다시 정리도 합친 화자를 한 화자로 묶어 계산한다).
    /// - `utterances`: 문장별 목소리 — 화자별 목소리는 지금의 문장 배정대로 모은다 (사람이 옮긴 문장도 따라감)
    /// - 화자가 합쳐져 사라지면 그 이름은 합쳐진 쪽이 이어받는다 (그쪽에 이름이 없을 때).
    /// - `known` 목소리와 닮은 화자에 이름을 붙인다. 녹음 중에 목소리로 붙였던 이름(`auto_named`: 화자 → 이름)은
    ///   그 화자에 그대로 붙어 있을 때만 자동 이름으로 보고, 회의 전체로 다시 보고 아니면 거둔다.
    ///   사람이 고쳤거나 직접 붙인 이름은 그대로.
    /// - 화자 번호를 1부터 빈틈없이 다시 매긴다 (합쳐져 "화자 3" 이 비는 일 없게).
    pub fn apply_refinement(
        &mut self,
        labels: &[[u64; 3]],
        utterances: &[UtteranceVoice],
        auto_named: &BTreeMap<u32, String>,
        known: &[KnownVoice],
    ) -> Refined {
        let before = self.speaker_snapshot();
        let smap = self.speaker_map.clone();
        // 자동으로 붙인 이름 중 지금도 그 화자에 그대로 붙어 있는 것만 자동 이름 (사람이 고쳤으면 사람 이름)
        let mut auto: BTreeMap<u32, String> =
            auto_named.iter().filter(|(l, n)| self.speakers.get(l) == Some(*n)).map(|(l, n)| (*l, n.clone())).collect();
        let map: HashMap<u64, (u32, u32)> = labels.iter().map(|l| (l[0], (l[1] as u32, l[2] as u32))).collect();
        // 화자별로 말이 어디로 옮겨 갔나 (이름 이어받기)
        let mut flow: BTreeMap<u32, BTreeMap<u32, u64>> = BTreeMap::new();
        let mut moved = 0;
        for u in self.utterances.iter_mut() {
            let Some(&(on, re)) = map.get(&u.id) else {
                continue;
            };
            let from = resolve_with(&smap, Some(on));
            if u.speaker != from {
                continue;
            }
            let to = resolve_with(&smap, Some(re));
            if let (Some(f), Some(t)) = (from, to) {
                *flow.entry(f).or_default().entry(t).or_default() += u.end_ms.saturating_sub(u.start_ms);
            }
            if to != u.speaker {
                u.speaker = to;
                moved += 1;
            }
        }
        let used: BTreeSet<u32> = self.utterances.iter().filter_map(|u| u.speaker).collect();
        for (f, dests) in &flow {
            if used.contains(f) {
                continue;
            }
            let Some(name) = self.speakers.get(f).cloned() else {
                continue;
            };
            if let Some((&t, _)) = dests.iter().max_by_key(|x| *x.1) {
                if !self.speakers.contains_key(&t) {
                    // 자동 이름이었다면 이어받은 쪽에서도 자동 이름
                    if auto.get(f) == Some(&name) {
                        auto.insert(t, name.clone());
                    }
                    self.speakers.insert(t, name);
                }
            }
        }
        self.speakers.retain(|k, _| used.contains(k));
        auto.retain(|l, n| self.speakers.get(l) == Some(n));

        // 화자별 목소리: 지금 문장 배정대로 모은다
        let finals = self.speaker_voices(utterances);

        // 목소리로 이름 붙이기 (회의 전체 기준)
        let mut named = 0;
        if !known.is_empty() {
            let matched: BTreeMap<u32, String> = match_voices(&finals, known, NAME_MIN_SECS).into_iter().collect();
            // 사람이 붙인 이름은 다른 화자가 가져가지 못한다
            let manual: BTreeSet<String> =
                self.speakers.iter().filter(|(l, _)| !auto.contains_key(l)).map(|(_, n)| n.clone()).collect();
            for v in &finals {
                let cur = self.speakers.get(&v.speaker).cloned();
                if cur.is_some() && !auto.contains_key(&v.speaker) {
                    continue;
                }
                match matched.get(&v.speaker).filter(|n| !manual.contains(*n)) {
                    Some(n) => {
                        if cur.as_ref() != Some(n) {
                            if cur.is_none() {
                                named += 1;
                            }
                            self.speakers.insert(v.speaker, n.clone());
                        }
                    }
                    None => {
                        if cur.is_some() {
                            self.speakers.remove(&v.speaker);
                        }
                    }
                }
            }
        }

        // 번호 다시 매기기 (사용자가 새로 나눈 100번대 화자는 그대로)
        let renum: BTreeMap<u32, u32> = used
            .iter()
            .filter(|&&l| l < 100)
            .enumerate()
            .map(|(i, &l)| (l, i as u32))
            .collect();
        let re = |l: u32| renum.get(&l).copied().unwrap_or(l);
        for u in self.utterances.iter_mut() {
            u.speaker = u.speaker.map(re);
        }
        self.speakers = std::mem::take(&mut self.speakers).into_iter().map(|(k, v)| (re(k), v)).collect();
        // 모든 문장이 최종 화자로 정리됐으므로 합친 기록은 더 필요 없다
        self.speaker_map.clear();
        self.speaker_rev += 1;
        // 화면에 보이는 것(문장마다 화자 이름)이 바뀌었을 때만 되돌릴 거리를 남긴다
        let shown = |snap: &SpeakerSnapshot| -> Vec<String> {
            let by_id: HashMap<u64, u32> = snap.assign.iter().copied().collect();
            let mut d = SessionDoc {
                speakers: snap.speakers.clone(),
                utterances: self.utterances.clone(),
                ..Default::default()
            };
            for u in d.utterances.iter_mut() {
                u.speaker = by_id.get(&u.id).copied();
            }
            d.utterances.iter().map(|u| d.speaker_name(u.speaker)).collect()
        };
        let changed = shown(&before) != shown(&self.speaker_snapshot());
        self.before_refine = changed.then_some(before);
        Refined {
            moved,
            speakers: finals.len(),
            named,
        }
    }

    /// 지금의 화자 배정 · 이름 (합친 화자는 따라가서)
    pub fn speaker_snapshot(&self) -> SpeakerSnapshot {
        SpeakerSnapshot {
            speakers: self.speakers.clone(),
            assign: self.utterances.iter().filter_map(|u| Some((u.id, self.resolve(u.speaker)?))).collect(),
        }
    }

    /// 회의 후 화자 다시 정리를 되돌린다: 녹음 중에 정해진 화자 배정 · 이름으로. 되돌릴 것이 없으면 false.
    /// 글자 고친 것 · 지운 문장은 그대로 두고, 정리 뒤에 사람이 바꾼 화자 배정 · 이름은 정리 전 것으로 돌아간다.
    pub fn undo_refinement(&mut self) -> bool {
        let Some(snap) = self.before_refine.take() else {
            return false;
        };
        let by_id: HashMap<u64, u32> = snap.assign.iter().copied().collect();
        for u in self.utterances.iter_mut() {
            if let Some(&s) = by_id.get(&u.id) {
                u.speaker = Some(s);
            }
        }
        self.speakers = snap.speakers;
        self.speaker_map.clear();
        // 되돌리기 전에 만든 화면 사본이 늦게 저장돼도 되돌린 배정을 덮지 않게
        self.speaker_rev += 1;
        true
    }

    /// 화자별 목소리: 문장별 목소리를 지금의 화자 배정(합친 화자 포함)대로 모은다.
    /// 기록에 없는(지운) 문장 · 화자가 없는 문장은 뺀다.
    pub fn speaker_voices(&self, utterances: &[UtteranceVoice]) -> Vec<SpeakerVoice> {
        let by_id: HashMap<u64, &UtteranceVoice> = utterances.iter().map(|u| (u.id, u)).collect();
        let mut sums: BTreeMap<u32, (Vec<f32>, f32)> = BTreeMap::new();
        for u in &self.utterances {
            let (Some(spk), Some(v)) = (self.resolve(u.speaker), by_id.get(&u.id)) else {
                continue;
            };
            let e = sums.entry(spk).or_insert_with(|| (vec![0.0; v.embedding.len()], 0.0));
            if e.0.len() != v.embedding.len() {
                continue;
            }
            let secs = v.dur_ms as f32 / 1000.0;
            let w = secs.clamp(0.3, 6.0);
            e.0.iter_mut().zip(&v.embedding).for_each(|(a, b)| *a += b * w);
            e.1 += secs;
        }
        sums.into_iter()
            .map(|(speaker, (mut e, secs))| {
                let n = e.iter().map(|x| x * x).sum::<f32>().sqrt().max(1e-8);
                e.iter_mut().for_each(|x| *x /= n);
                SpeakerVoice {
                    speaker,
                    embedding: e,
                    secs,
                }
            })
            .collect()
    }

    /// 이름 붙은 화자의 목소리 (목소리 기억에 넣을 것): (이름, 목소리, 말한 초).
    /// 문장별 목소리를 지금의 화자 배정대로 모으므로, 사람이 문단을 옮기거나 화자를 합친 결과를 따른다.
    pub fn named_voices(&self, utterances: &[UtteranceVoice]) -> Vec<(String, Vec<f32>, f32)> {
        self.speaker_voices(utterances)
            .into_iter()
            .filter_map(|v| Some((self.speakers.get(&v.speaker)?.clone(), v.embedding, v.secs)))
            .collect()
    }

    pub fn speaker_name(&self, s: Option<u32>) -> String {
        match s {
            Some(n) => self
                .speakers
                .get(&n)
                .cloned()
                .unwrap_or_else(|| {
                    // 사용자가 나눈 새 화자(100번부터)는 자동 화자 번호 뒤에 이어 붙인다
                    if n >= 100 {
                        let auto = self
                            .utterances
                            .iter()
                            .filter_map(|u| u.speaker)
                            .filter(|&s| s < 100)
                            .map(|s| s + 1)
                            .max()
                            .unwrap_or(0);
                        format!("화자 {}", auto + n - 99)
                    } else {
                        format!("화자 {}", n + 1)
                    }
                }),
            None => "발화".into(),
        }
    }

    /// 기록으로 남길 내용이 있나: 받아 적은 문장 · 직접 쓴 메모 · 요약
    /// (문장이 하나도 받아 적히지 않았어도 회의 중 쓴 메모는 버리지 않는다)
    pub fn has_content(&self) -> bool {
        !self.utterances.is_empty()
            || !self.notes.trim().is_empty()
            || self.summary.as_deref().is_some_and(|s| !s.trim().is_empty())
    }

    /// 다시 받아 적은 글을 넣는다. `results` 는 (발화 id, 다시 받아 적기를 시작할 때의 글, 새 글) —
    /// 그 사이 사람이 고친 문장 · 지운 문장은 두고 넘어간다. 바꾼 문장을 돌려준다.
    pub fn apply_redo(&mut self, model: &str, results: &[(u64, String, String)]) -> Vec<RedoEdit> {
        let redo = self.redo.get_or_insert_with(|| Redo {
            model: model.to_string(),
            ..Default::default()
        });
        let mut edits = Vec::new();
        for (id, seen, new) in results {
            let Some(u) = self.utterances.iter_mut().find(|u| u.id == *id) else {
                continue;
            };
            // 사람이 고친 문장 · 다시 받아 적는 사이 바뀐 문장은 두고, 같은 글이면 넘어간다
            if u.edited || u.text != *seen || u.text == *new {
                continue;
            }
            // 두 번 다시 받아 적어도 되돌릴 글은 처음 글 (그 사이 글은 중간 글로 기억한다)
            let ch = redo.changed.entry(*id).or_insert_with(|| RedoChange {
                before: u.text.clone(),
                ..Default::default()
            });
            if !ch.after.is_empty() && !ch.replaced(&u.text) {
                ch.between.push(u.text.clone());
            }
            ch.after = new.clone();
            edits.push(RedoEdit {
                id: *id,
                before: std::mem::replace(&mut u.text, new.clone()),
                text: new.clone(),
            });
        }
        if !edits.is_empty() {
            self.redo_rev += 1;
        }
        edits
    }

    /// 다시 받아 적기를 되돌린다: 바꾼 문장을 원래 글로 (그 뒤 사람이 고친 문장은 그대로). 되돌린 문장 수 —
    /// 되돌릴 것이 없으면 None
    pub fn undo_redo(&mut self) -> Option<usize> {
        let redo = self.redo.take()?;
        let mut n = 0;
        for u in self.utterances.iter_mut() {
            if let Some(ch) = redo.changed.get(&u.id).filter(|ch| u.text == ch.after) {
                u.text = ch.before.clone();
                n += 1;
            }
        }
        self.redo_rev += 1;
        Some(n)
    }

    pub fn upsert(&mut self, u: Utterance) {
        self.duration_ms = self.duration_ms.max(u.end_ms);
        match self.utterances.iter_mut().find(|x| x.id == u.id) {
            Some(x) => *x = u,
            None => {
                let pos = self.utterances.partition_point(|x| x.start_ms <= u.start_ms);
                self.utterances.insert(pos, u);
            }
        }
    }

    /// 말한 화자 이름 (처음 말한 차례로)
    pub fn speaker_names(&self) -> Vec<String> {
        let mut seen = BTreeSet::new();
        self.utterances
            .iter()
            .filter(|u| u.speaker.is_some() && seen.insert(u.speaker))
            .map(|u| self.speaker_name(u.speaker))
            .collect()
    }

    /// `then` 기록으로 만든 요약 글의 기본 화자 이름("화자 3")을 지금 이름으로 — 요약하는 동안 사람이
    /// 이름을 붙이거나 합쳤어도 요약이 옛 이름으로 남지 않게. 문장마다 그때 이름 → 지금 이름을 보고,
    /// 그 화자 문장의 과반이 간 이름으로 바꾼다 (문단 몇 개만 다른 화자로 옮긴 것은 이름이 바뀐 게 아니다).
    /// 사람이 붙인 이름은 요약 속 다른 낱말과 겹칠 수 있어 그대로 둔다. 화면(ui/app.js
    /// `followSpeakerNames`)도 같은 규칙으로 이름을 바꿀 때마다 요약을 고친다.
    pub fn carry_speaker_names(&self, text: &str, then: &SessionDoc) -> String {
        let now: HashMap<u64, String> =
            self.utterances.iter().map(|u| (u.id, self.speaker_name(self.resolve(u.speaker)))).collect();
        // 그때 기본 이름의 번호 → (그 화자 문장 수, 지금 이름별 문장 수)
        let mut votes: BTreeMap<u32, (usize, BTreeMap<&str, usize>)> = BTreeMap::new();
        for u in &then.utterances {
            let old = then.speaker_name(u.speaker);
            let (Some(n), Some(new)) = (default_speaker_no(&old), now.get(&u.id)) else {
                continue;
            };
            let v = votes.entry(n).or_default();
            v.0 += 1;
            if *new != old {
                *v.1.entry(new.as_str()).or_default() += 1;
            }
        }
        let map: BTreeMap<u32, String> = votes
            .into_iter()
            .filter_map(|(n, (all, to))| {
                let (name, c) = to.into_iter().max_by_key(|x| x.1)?;
                (c * 2 > all).then(|| (n, name.to_string()))
            })
            .collect();
        replace_default_speakers(text, &map)
    }

    fn speaker_count(&self) -> usize {
        let mut v: Vec<u32> = self.utterances.iter().filter_map(|u| u.speaker).collect();
        v.sort_unstable();
        v.dedup();
        v.len()
    }

    /// 연속된 같은 화자 발화를 한 문단으로 묶는다 (화자, 시작, 끝, 글, 문단에 든 발화 id)
    pub(crate) fn paragraphs(&self) -> Vec<(Option<u32>, u64, u64, String, Vec<u64>)> {
        let mut out: Vec<(Option<u32>, u64, u64, String, Vec<u64>)> = Vec::new();
        for u in &self.utterances {
            if let Some(last) = out.last_mut() {
                if last.0 == u.speaker && u.start_ms.saturating_sub(last.2) < 15_000 {
                    last.2 = u.end_ms;
                    last.3.push(' ');
                    last.3.push_str(&u.text);
                    last.4.push(u.id);
                    continue;
                }
            }
            out.push((u.speaker, u.start_ms, u.end_ms, u.text.clone(), vec![u.id]));
        }
        out
    }

    /// 메모의 코멘트와 그 코멘트가 붙는 문장 id — 그 시각에 말하던 문장, 말 사이 빈 곳이면 앞뒤 중 가까운 문장.
    /// 시각은 초 단위라 `[20:35]` 는 20:35.000 ~ 20:35.999 를 뜻한다 (문장에서 단 코멘트는 그 문장의 시작 초를
    /// 적으므로 다시 그 문장에 붙는다). 문장이 하나도 없으면 None.
    pub fn anchored_comments(&self) -> Vec<(NoteComment, Option<u64>)> {
        let blocks = note_comments(&self.notes);
        if blocks.is_empty() {
            return Vec::new();
        }
        let mut sorted: Vec<&Utterance> = self.utterances.iter().collect();
        sorted.sort_by_key(|u| (u.start_ms, u.id));
        blocks
            .into_iter()
            .map(|b| {
                let i = sorted.partition_point(|u| u.start_ms < b.ms + 1000);
                let prev = i.checked_sub(1).map(|k| sorted[k]);
                let at = match (prev, sorted.get(i)) {
                    (None, next) => next.map(|u| u.id),
                    (Some(p), None) => Some(p.id),
                    (Some(p), Some(n)) => Some(if p.end_ms >= b.ms || b.ms - p.end_ms <= n.start_ms - b.ms {
                        p.id
                    } else {
                        n.id
                    }),
                };
                (b, at)
            })
            .collect()
    }

    /// 예전 버전의 문장 코멘트(발화 id → 글)를 메모의 `[문장 시각] 글` 줄로 옮긴다 (시각 순서에 맞는 자리로).
    /// 이미 지운 문장의 코멘트 · 빈 코멘트는 버린다.
    pub fn fold_comments(&mut self) {
        if self.comments.is_empty() {
            return;
        }
        let starts: HashMap<u64, u64> = self.utterances.iter().map(|u| (u.id, u.start_ms)).collect();
        let mut items: Vec<(u64, u64, String)> = std::mem::take(&mut self.comments)
            .into_iter()
            .filter(|(_, c)| !c.trim().is_empty())
            .filter_map(|(id, c)| Some((*starts.get(&id)?, id, c)))
            .collect();
        items.sort();
        for (ms, _, c) in items {
            self.notes = insert_note_comment(&self.notes, ms, &c);
        }
    }

    /// 회의록(Markdown · Word · PDF)에 싣는 메모와 코멘트: 문장에 붙는 코멘트는 녹취록 그 문장 아래에만 —
    /// 메모 칸에는 나머지 줄만 (같은 글이 두 번 나오지 않게). 코멘트는 문장 id → 그 문장에 붙는 코멘트
    /// (메모에 적힌 시각 · 메모 순서대로).
    pub(crate) fn memo_and_comments(&self) -> (String, HashMap<u64, Vec<NoteComment>>) {
        let mut by_id: HashMap<u64, Vec<NoteComment>> = HashMap::new();
        let mut taken = vec![false; self.notes.split('\n').count()];
        for (c, at) in self.anchored_comments() {
            if let Some(id) = at {
                taken[c.from..c.to].iter_mut().for_each(|t| *t = true);
                by_id.entry(id).or_default().push(c);
            }
        }
        for list in by_id.values_mut() {
            list.sort_by_key(|c| (c.ms, c.from));
        }
        let mut memo: Vec<&str> = Vec::new();
        for (line, _) in self.notes.split('\n').zip(&taken).filter(|(_, t)| !**t) {
            let line = line.trim_end();
            if line.is_empty() && memo.last().is_none_or(|l| l.is_empty()) {
                continue;
            }
            memo.push(line);
        }
        (memo.join("\n"), by_id)
    }

    pub fn to_markdown(&self) -> String {
        self.markdown(TrMode::Orig)
    }

    /// 문장 id → 지금 원문에 맞는 번역
    pub(crate) fn tr_map(&self) -> HashMap<u64, &str> {
        let Some(t) = self.translation.as_ref() else {
            return HashMap::new();
        };
        self.utterances.iter().filter_map(|u| Some((u.id, t.get(u.id, &u.text)?))).collect()
    }

    /// 문장들의 번역 — 번역된 문장만 빈칸으로 잇는다. 하나도 없으면 None ("둘 다" 의 문단 아래 줄)
    pub(crate) fn tr_join(map: &HashMap<u64, &str>, ids: &[u64]) -> Option<String> {
        let parts: Vec<&str> = ids.iter().filter_map(|id| map.get(id).copied()).filter(|t| !t.trim().is_empty()).collect();
        (!parts.is_empty()).then(|| parts.join(" "))
    }

    /// 문장 id → 원문
    pub(crate) fn orig_map(&self) -> HashMap<u64, &str> {
        self.utterances.iter().map(|u| (u.id, u.text.as_str())).collect()
    }

    /// "번역만" 의 문단 글 — 문장마다 번역, 번역이 없는 문장(멈춘 번역 · 빠진 번호 · 고친 문장)은 원문으로 채운다
    pub(crate) fn tr_only(tr: &HashMap<u64, &str>, orig: &HashMap<u64, &str>, ids: &[u64]) -> String {
        ids.iter()
            .filter_map(|id| tr.get(id).copied().filter(|t| !t.trim().is_empty()).or_else(|| orig.get(id).copied()))
            .map(str::trim)
            .filter(|t| !t.is_empty())
            .collect::<Vec<_>>()
            .join(" ")
    }

    /// Markdown 회의록 — `mode`: 녹취록을 원문 · 번역 · 둘 다(문단 아래 🌐 번역)
    pub fn markdown(&self, mode: TrMode) -> String {
        let tr = if mode == TrMode::Orig { HashMap::new() } else { self.tr_map() };
        let mut s = format!("# {}\n\n", self.title);
        let (memo, by_id) = self.memo_and_comments();
        s.push_str(&format!(
            "- 일시: {}\n- 길이: {}\n- 참석(화자): {}\n- 엔진: {}\n\n",
            self.started_at,
            fmt_time(self.duration_ms),
            self.speaker_count(),
            self.engine
        ));
        if let Some(sum) = self.summary.as_deref().filter(|s| !s.trim().is_empty()) {
            s.push_str("## 요약\n\n");
            s.push_str(sum.trim());
            s.push_str("\n\n");
        }
        if !memo.trim().is_empty() {
            s.push_str("## 메모\n\n");
            s.push_str(memo.trim());
            s.push_str("\n\n");
        }
        if !self.qa.is_empty() {
            s.push_str("## 묻고 답하기\n\n");
            for x in &self.qa {
                let q = x.q.split_whitespace().collect::<Vec<_>>().join(" ");
                s.push_str(&format!("**Q. {q}**\n\n{}\n\n", x.a.trim()));
            }
        }
        s.push_str(&self.stats_markdown());
        s.push_str("## 녹취록\n\n");
        let orig = self.orig_map();
        for (spk, start, _, text, ids) in self.paragraphs() {
            let t = Self::tr_join(&tr, &ids);
            let body = match (mode, &t) {
                (TrMode::Tr, Some(_)) => Self::tr_only(&tr, &orig, &ids),
                _ => text,
            };
            s.push_str(&format!("**{}** `{}`  \n{}\n\n", self.speaker_name(spk), fmt_time(start), body));
            if let (TrMode::Both, Some(t)) = (mode, &t) {
                s.push_str(&format!("🌐 {t}\n\n"));
            }
            // 문단 안 문장에 붙는 코멘트는 문단 바로 아래 인용으로 (메모에 적힌 시각을 붙여, 문장 순서 · 시각 순으로)
            for id in ids {
                let Some(list) = by_id.get(&id) else {
                    continue;
                };
                for c in list {
                    let (icon, text) = match star_note(&c.text) {
                        Some("") => ("⭐", "중요 표시"),
                        Some(note) => ("⭐", note),
                        None => ("💬", c.text.as_str()),
                    };
                    let body = text.lines().collect::<Vec<_>>().join("  \n> ");
                    s.push_str(&format!("> {icon} `{}` {}\n\n", fmt_time(c.ms), body));
                }
            }
        }
        s
    }

    pub fn to_text(&self) -> String {
        self.text(TrMode::Orig)
    }

    /// 텍스트 녹취록 — `mode`: 원문 · 번역 · 둘 다(줄 아래 "  ↳ 번역")
    pub fn text(&self, mode: TrMode) -> String {
        let tr = if mode == TrMode::Orig { HashMap::new() } else { self.tr_map() };
        let orig = self.orig_map();
        let mut s = String::new();
        for (spk, start, _, text, ids) in self.paragraphs() {
            let t = Self::tr_join(&tr, &ids);
            let body = match (mode, &t) {
                (TrMode::Tr, Some(_)) => Self::tr_only(&tr, &orig, &ids),
                _ => text,
            };
            s.push_str(&format!("[{}] {}: {}\n", fmt_time(start), self.speaker_name(spk), body));
            if let (TrMode::Both, Some(t)) = (mode, &t) {
                s.push_str(&format!("  ↳ {t}\n"));
            }
        }
        s
    }

    /// 화자별 발언 통계 — 말한 시간이 많은 순. 화자가 없는 문장은 뺀다.
    /// (화면 app.js 의 speakerStats 와 같은 규칙: 같은 화자가 앞 발언 끝에서 15초 안에 다시 말하면 같은 발언)
    pub fn speaker_stats(&self) -> Vec<SpeakerStat> {
        let mut us: Vec<(u32, &Utterance)> =
            self.utterances.iter().filter_map(|u| Some((self.resolve(u.speaker)?, u))).collect();
        us.sort_by_key(|(_, u)| (u.start_ms, u.id));
        let mut by: BTreeMap<u32, SpeakerStat> = BTreeMap::new();
        // 지금 이어지는 발언 (화자, 시작, 끝)
        let mut cur: Option<(u32, u64, u64)> = None;
        let close = |by: &mut BTreeMap<u32, SpeakerStat>, cur: Option<(u32, u64, u64)>| {
            if let Some((s, start, end)) = cur {
                let st = by.get_mut(&s).expect("발언을 연 화자");
                let len = end.saturating_sub(start);
                if st.turns == 1 || len > st.longest_ms {
                    st.longest_ms = len;
                    st.longest_at = start;
                }
            }
        };
        for (s, u) in us {
            let st = by.entry(s).or_insert(SpeakerStat { speaker: s, ms: 0, turns: 0, longest_ms: 0, longest_at: 0 });
            st.ms += u.end_ms.saturating_sub(u.start_ms);
            if let Some((cs, _, end)) = cur.as_mut() {
                if *cs == s && u.start_ms.saturating_sub(*end) < 15_000 {
                    *end = (*end).max(u.end_ms);
                    continue;
                }
            }
            close(&mut by, cur.take());
            by.get_mut(&s).expect("방금 넣은 화자").turns += 1;
            cur = Some((s, u.start_ms, u.end_ms));
        }
        close(&mut by, cur);
        let mut v: Vec<SpeakerStat> = by.into_values().collect();
        v.sort_by(|a, b| b.ms.cmp(&a.ms).then(a.speaker.cmp(&b.speaker)));
        v
    }

    /// Markdown 회의록의 발언 통계 표 (화자가 둘 이상일 때만)
    fn stats_markdown(&self) -> String {
        let stats = self.speaker_stats();
        if stats.len() < 2 {
            return String::new();
        }
        let total: u64 = stats.iter().map(|x| x.ms).sum();
        let mut s = String::from("## 발언 통계\n\n| 화자 | 말한 시간 | 비율 | 발언 수 | 가장 긴 발언 |\n|---|---:|---:|---:|---|\n");
        for x in &stats {
            let pct = if total > 0 { (x.ms as f64 * 100.0 / total as f64).round() as u64 } else { 0 };
            s.push_str(&format!(
                "| {} | {} | {}% | {}번 | {} (`{}`부터) |\n",
                self.speaker_name(Some(x.speaker)).replace('|', "\\|"),
                fmt_dur(x.ms),
                pct,
                x.turns,
                fmt_dur(x.longest_ms),
                fmt_time(x.longest_at)
            ));
        }
        s.push('\n');
        s
    }

    /// 중요 표시 ⭐ 가 붙은 문장 id — 메모에서 ⭐ 로 시작하는 코멘트가 붙는 문장
    pub fn starred_ids(&self) -> HashSet<u64> {
        self.anchored_comments()
            .into_iter()
            .filter(|(c, _)| star_note(&c.text).is_some())
            .filter_map(|(_, at)| at)
            .collect()
    }

    /// AI(요약 · 회의에 묻기 · 따라잡기)에 보내는 녹취록: [`to_text`](Self::to_text) 처럼 문단마다
    /// "[시각] 화자: 글" 한 줄이되, 한 사람이 길게 이어 말한 문단은 앞에 적은 시각에서
    /// [`AI_TIME_EVERY_MS`] 이상 지난 문장 앞에도 `[시각]` 을 다시 적는다.
    ///
    /// 모델은 근거 시각을 녹취록에 적힌 것 가운데서 고르므로, 문단 첫 시각만 있으면 문단 중간 문장의 근거가
    /// 실제보다 수십 초 앞을 가리킨다 (2026-11-19 회의: [20:12] 에 시작한 문단 속 [20:39] 문장의 근거가
    /// [20:12] → 눌러 보면 "감사합니다."). 적는 시각은 그 문장이 시작한 초라, 화면에서 누르면 그 문장으로 간다.
    /// 문장(발화)마다 다 적으면 짧은 발화가 많아 글이 30% 남짓 늘어 간격을 둔다 (실제 회의 두 개에서 5% 안팎).
    ///
    /// `starred`: 중요 표시 ⭐ 한 문장 앞에 `⭐ ` 를 붙인다 (요약만 — 메모 · 코멘트 글은 보내지 않고 표시한 곳만 알린다)
    pub fn to_ai_text(&self, starred: bool) -> String {
        let stars = if starred { self.starred_ids() } else { HashSet::new() };
        let mut s = String::new();
        // 문단은 utterances 에서 이어진 문장들이다 — 차례로 짚는다 (id 로 찾지 않는다)
        let mut i = 0;
        for (spk, start, _, _, ids) in self.paragraphs() {
            s.push_str(&format!("[{}] {}:", fmt_time(start), self.speaker_name(spk)));
            let mut last = start;
            for u in &self.utterances[i..i + ids.len()] {
                s.push(' ');
                if u.start_ms >= last + AI_TIME_EVERY_MS && !u.text.trim().is_empty() {
                    s.push_str(&format!("[{}] ", fmt_time(u.start_ms)));
                    last = u.start_ms;
                }
                if stars.contains(&u.id) {
                    s.push_str("⭐ ");
                }
                s.push_str(&u.text);
            }
            i += ids.len();
            s.push('\n');
        }
        s
    }

    /// 자막 — `mode`: 원문 · 번역 · 둘 다(원문 줄 아래 번역 줄, 두 줄 자막)
    pub fn srt(&self, mode: TrMode) -> String {
        let tr = if mode == TrMode::Orig { HashMap::new() } else { self.tr_map() };
        fn ts(ms: u64) -> String {
            format!(
                "{:02}:{:02}:{:02},{:03}",
                ms / 3_600_000,
                (ms / 60_000) % 60,
                (ms / 1000) % 60,
                ms % 1000
            )
        }
        let mut s = String::new();
        for (i, u) in self.utterances.iter().enumerate() {
            let t = tr.get(&u.id).copied().filter(|t| !t.trim().is_empty());
            let body = match (mode, t) {
                (TrMode::Tr, Some(t)) => t.to_string(),
                (TrMode::Both, Some(t)) => format!("{}\n{t}", u.text),
                _ => u.text.clone(),
            };
            s.push_str(&format!(
                "{}\n{} --> {}\n{}: {}\n\n",
                i + 1,
                ts(u.start_ms),
                ts(u.end_ms),
                self.speaker_name(u.speaker),
                body
            ));
        }
        s
    }

    pub fn meta(&self) -> SessionMeta {
        let preview: String = self
            .utterances
            .iter()
            .map(|u| u.text.as_str())
            .collect::<Vec<_>>()
            .join(" ")
            .chars()
            .take(80)
            .collect();
        SessionMeta {
            id: self.id.clone(),
            title: self.title.clone(),
            started_at: self.started_at.clone(),
            duration_ms: self.duration_ms,
            count: self.utterances.len(),
            speakers: self.speaker_count(),
            preview,
        }
    }
}

/// 회의 기록 폴더 관리 (기본: 문서\받아쓰기)
pub struct SessionStore {
    pub dir: PathBuf,
    pub current: Option<SessionDoc>,
    dirty: bool,
    last_save: Instant,
    last_md: Instant,
}

/// 녹음 중 자동 저장 간격: 기록 전체를 다시 쓰므로 회의가 길수록(문장이 많을수록) 덜 자주 — 2초에서 최대 10초.
/// (OneDrive 로 동기화되는 문서 폴더에서 몇 초마다 큰 파일을 다시 올리지 않게)
fn autosave_every(utterances: usize) -> Duration {
    Duration::from_millis((2_000 + utterances as u64 * 5).min(10_000))
}

/// 녹음 중 Markdown 사본은 이 간격으로만 (녹음이 끝나면 바로 최종본을 쓴다)
const MD_EVERY: Duration = Duration::from_secs(30);

impl SessionStore {
    pub fn new(dir: PathBuf) -> Self {
        Self {
            dir,
            current: None,
            dirty: false,
            last_save: Instant::now(),
            last_md: Instant::now(),
        }
    }

    fn json_path(&self, id: &str) -> PathBuf {
        self.dir.join(format!("{id}.json"))
    }

    /// 새 녹음 파일 경로 (Ogg Opus). 예전 기록의 `.wav` 는 `audio_file` 에 적힌 이름 그대로 읽는다.
    pub fn audio_path(&self, id: &str) -> PathBuf {
        self.dir.join(format!("{id}.opus"))
    }

    /// 이미 있는 기록과 겹치지 않는 id — 겹치면 뒤에 -2, -3 … (기록 id 는 초 단위 시각이라, 같은 초에 이어 시작한
    /// 받아쓰기(녹음 폴더의 짧은 파일들)가 앞 기록을 덮어쓰지 않게)
    pub fn unique_id(&self, id: &str) -> String {
        let taken = |x: &str| {
            self.current.as_ref().is_some_and(|c| c.id == x)
                || ["json", "opus", "wav", "md"].iter().any(|e| self.dir.join(format!("{x}.{e}")).exists())
        };
        if !taken(id) {
            return id.to_string();
        }
        (2..).map(|n| format!("{id}-{n}")).find(|x| !taken(x)).unwrap_or_else(|| id.to_string())
    }

    pub fn begin(&mut self, doc: SessionDoc) {
        self.current = Some(doc);
        self.dirty = true;
    }

    pub fn mark_dirty(&mut self) {
        self.dirty = true;
    }

    /// 자주 불러도 몇 초에 한 번만 실제로 쓴다 ([`autosave_every`]). Markdown 사본은 30초마다.
    pub fn autosave(&mut self) -> Result<()> {
        let n = self.current.as_ref().map_or(0, |d| d.utterances.len());
        if !self.dirty || self.last_save.elapsed() <= autosave_every(n) {
            return Ok(());
        }
        let Some(doc) = self.current.as_ref().filter(|d| d.has_content()) else {
            return Ok(());
        };
        let md = self.last_md.elapsed() >= MD_EVERY;
        let r = write_json(&self.dir, doc).and_then(|_| if md { write_md(&self.dir, doc) } else { Ok(()) });
        // 실패해도 간격만큼 뒤에 다시 시도한다 (매 발화마다 디스크를 두드리지 않게)
        self.last_save = Instant::now();
        if r.is_ok() {
            self.dirty = false;
            if md {
                self.last_md = Instant::now();
            }
        }
        r
    }

    pub fn flush(&mut self) -> Result<()> {
        let Some(doc) = self.current.as_ref() else {
            return Ok(());
        };
        if !doc.has_content() {
            return Ok(());
        }
        write_doc(&self.dir, doc)?;
        self.dirty = false;
        self.last_save = Instant::now();
        self.last_md = Instant::now();
        Ok(())
    }

    /// 기록 목록. 파일 크기 · 수정 시각이 그대로인 기록은 지난번에 읽은 요약을 다시 쓴다
    /// (긴 회의 기록 수백 개를 열 때마다 모두 다시 읽지 않게).
    pub fn list(&self) -> Vec<SessionMeta> {
        let mut cache = META_CACHE.lock();
        let mut seen = BTreeSet::new();
        let mut out: Vec<SessionMeta> = std::fs::read_dir(&self.dir)
            .into_iter()
            .flatten()
            .flatten()
            .filter(|e| e.path().extension().and_then(|x| x.to_str()) == Some("json"))
            .filter_map(|e| {
                let path = e.path();
                let md = e.metadata().ok()?;
                let stamp = (md.len(), md.modified().ok());
                seen.insert(path.clone());
                if let Some((st, meta)) = cache.get(&path) {
                    if *st == stamp {
                        return Some(meta.clone());
                    }
                }
                let doc = serde_json::from_str::<SessionDoc>(&std::fs::read_to_string(&path).ok()?).ok()?;
                let meta = doc.meta();
                cache.insert(path, (stamp, meta.clone()));
                Some(meta)
            })
            .collect();
        // 지운 기록 · 다른 폴더의 기록은 비운다
        cache.retain(|p, _| seen.contains(p) || p.parent() != Some(self.dir.as_path()));
        out.sort_by(|a, b| b.id.cmp(&a.id));
        out
    }

    pub fn load(&self, id: &str) -> Result<SessionDoc> {
        if let Some(cur) = self.current.as_ref().filter(|c| c.id == id) {
            return Ok(cur.clone());
        }
        let s = std::fs::read_to_string(self.json_path(safe_id(id)?))?;
        let mut doc: SessionDoc = serde_json::from_str(&s)?;
        doc.fold_comments(); // 예전 버전의 문장 코멘트 → 메모의 [시각] 줄
        Ok(doc)
    }

    /// 지운 기록인가 — 보관함은 보이는데 그 기록 파일이 없다 (잠깐 못 읽는 것 · 보관함이 안 보이는 것은 아니다)
    pub fn is_deleted(&self, id: &str) -> bool {
        let Ok(id) = safe_id(id) else {
            return false;
        };
        self.current.as_ref().is_none_or(|c| c.id != id)
            && self.dir.is_dir()
            && std::fs::metadata(self.json_path(id)).is_err_and(|e| e.kind() == std::io::ErrorKind::NotFound)
    }

    pub fn save_doc(&mut self, mut doc: SessionDoc) -> Result<()> {
        safe_id(&doc.id)?;
        doc.fold_comments();
        if let Some(cur) = self.current.as_mut().filter(|c| c.id == doc.id) {
            // 녹음 중인 기록: 화면에서 고친 것만 반영하고, 그 사이 새로 들어온 발화는 지킨다
            // 화자 다시 정리 전에 만든 사본이면 화자 배정 · 이름은 정리된 것을 지킨다
            let stale = doc.speaker_rev < cur.speaker_rev;
            cur.title = doc.title.clone();
            cur.auto_title = doc.auto_title;
            if !stale {
                cur.speakers = doc.speakers.clone();
                cur.speaker_map = doc.speaker_map.clone();
            }
            cur.summary = doc.summary.clone();
            cur.summary_edited = doc.summary_edited;
            cur.summary_template = doc.summary_template.clone();
            // 메모(코멘트 포함)는 화면에서만 고친다 → 화면 것을 그대로
            cur.notes = doc.notes.clone();
            // 화면이 지웠다고 알린 발화만 지우고, 그 사이 새로 들어온 발화는 지킨다
            // (긴 회의에서 편집할 때마다 문장 수의 제곱만큼 찾지 않게 id 로 한 번에)
            let deleted: std::collections::HashSet<u64> = doc.deleted.iter().copied().collect();
            let edited: HashMap<u64, &Utterance> = doc.utterances.iter().map(|u| (u.id, u)).collect();
            cur.utterances.retain_mut(|x| {
                if deleted.contains(&x.id) {
                    return false;
                }
                if let Some(u) = edited.get(&x.id) {
                    // 화면에서 글을 고쳤다 — 녹음 뒤 다시 받아 적기가 이 문장은 건드리지 않게 표시한다
                    if x.text != u.text {
                        x.text = u.text.clone();
                        x.edited = true;
                    }
                    if !stale {
                        x.speaker = u.speaker;
                    }
                }
                true
            });
            // (지운 문장에 붙어 있던 코멘트는 메모의 시각 그대로라 가장 가까운 문장으로 옮겨 붙는다)
            let map = cur.speaker_map.clone();
            if !map.is_empty() {
                let resolved: Vec<Option<u32>> = cur.utterances.iter().map(|u| cur.resolve(u.speaker)).collect();
                for (u, s) in cur.utterances.iter_mut().zip(resolved) {
                    u.speaker = s;
                }
            }
            self.dirty = true;
            return self.flush_any();
        }
        // 이미 지운 기록은 되살리지 않는다 (지운 뒤 화면에 남은 사본을 고친 경우)
        let path = self.json_path(&doc.id);
        let Some(old) = std::fs::read_to_string(&path)
            .ok()
            .and_then(|t| serde_json::from_str::<SessionDoc>(&t).ok())
        else {
            return Err(anyhow!("지운 기록이에요"));
        };
        let mut doc = doc;
        // 묻고 답한 것은 앱만 고친다 — 묻는 동안 늦게 도착한 화면 사본이 새 답을 지우지 않게
        doc.qa = old.qa.clone();
        // 번역도 앱만 고친다 (번역하는 동안 늦게 도착한 화면 사본이 새 번역을 지우지 않게)
        doc.translation = old.translation.clone();
        // 녹음 파일 이름도 앱만 고친다 (보관 기간이 지나 녹음을 지운 뒤 늦게 도착한 화면 사본이 이름을 되살리지 않게)
        doc.audio_file = old.audio_file.clone();
        // 다시 받아 적기도 앱만 고친다. 다시 받아 적은 글이 들어가기 전에 만든 화면 사본이 늦게 도착하면
        // (화면이 받은 마지막 다시 받아 적기 번호가 저장된 것보다 작으면), 화면에서 고치지 않은 문장(원래 글 그대로)은
        // 다시 받아 적은 글을 지킨다. 다시 받아 적은 뒤의 사본이면 원래 글로 고친 것도 사람이 고친 것이므로 그대로 둔다
        doc.redo = old.redo.clone();
        if let Some(redo) = old.redo.as_ref().filter(|_| doc.redo_rev < old.redo_rev) {
            let saved: HashMap<u64, &str> = old.utterances.iter().map(|u| (u.id, u.text.as_str())).collect();
            for u in doc.utterances.iter_mut() {
                if let (Some(ch), Some(&now)) = (redo.changed.get(&u.id), saved.get(&u.id)) {
                    // 옛 사본의 글이 다시 받아 적기가 바꿔 치운 글(처음 · 중간)이면 저장된 글을 지킨다
                    if u.text != now && ch.replaced(&u.text) {
                        u.text = now.to_string();
                    }
                }
            }
        }
        doc.redo_rev = old.redo_rev;
        // 화면에서 글을 고친 문장 표시 (앱이 정한다 — 다시 받아 적기가 건드리지 않게). 늦은 옛 사본의 글은 위에서 걸렀다
        let before: HashMap<u64, (&str, bool)> =
            old.utterances.iter().map(|u| (u.id, (u.text.as_str(), u.edited))).collect();
        for u in doc.utterances.iter_mut() {
            // 저장된 기록에 없는 문장은 화면에서 새로 만든 것 (나누기 등)
            u.edited = before.get(&u.id).is_none_or(|&(text, edited)| edited || u.text != text);
        }
        if doc.speaker_rev < old.speaker_rev {
            // 화자 다시 정리 전에 만든 화면 사본이 늦게 저장됨: 화자 배정 · 이름은 저장된(정리된) 것을 지키고
            // 제목 · 글자 · 삭제만 반영한다
            let by_id: HashMap<u64, Option<u32>> = old.utterances.iter().map(|u| (u.id, u.speaker)).collect();
            for u in doc.utterances.iter_mut() {
                if let Some(&s) = by_id.get(&u.id) {
                    u.speaker = s;
                }
            }
            doc.speakers = old.speakers.clone();
            doc.speaker_map = old.speaker_map.clone();
            doc.speaker_rev = old.speaker_rev;
            doc.before_refine = old.before_refine.clone();
        }
        // 화면 사본은 발화가 도착 순서로 쌓여 있을 수 있다 → 시간 순으로 저장 (MD·TXT·SRT 순서)
        doc.utterances.sort_by(|a, b| a.start_ms.cmp(&b.start_ms).then(a.id.cmp(&b.id)));
        doc.duration_ms = doc.duration_ms.max(old.duration_ms);
        write_doc(&self.dir, &doc)
    }

    /// 저장된 기록의 화자 다시 정리를 되돌리고 되돌린 기록을 돌려준다 (녹음 중인 기록은 끝난 뒤에)
    pub fn undo_refinement(&mut self, id: &str) -> Result<SessionDoc> {
        if self.current.as_ref().is_some_and(|c| c.id == id) {
            return Err(anyhow!("녹음이 끝난 뒤에 되돌릴 수 있어요"));
        }
        let mut doc = self.load(id)?;
        if !doc.undo_refinement() {
            return Err(anyhow!("되돌릴 화자 정리가 없어요"));
        }
        write_doc(&self.dir, &doc)?;
        Ok(doc)
    }

    /// 저장된(녹음이 끝난) 기록을 고쳐 저장한다 — 다시 받아 적기. 지운 기록 · 녹음 중인 기록이면 오류
    pub fn update_saved<T>(&mut self, id: &str, f: impl FnOnce(&mut SessionDoc) -> T) -> Result<T> {
        if self.current.as_ref().is_some_and(|c| c.id == id) {
            return Err(anyhow!("녹음이 끝난 뒤에 할 수 있어요"));
        }
        let mut doc: SessionDoc = std::fs::read_to_string(self.json_path(safe_id(id)?))
            .ok()
            .and_then(|t| serde_json::from_str(&t).ok())
            .ok_or_else(|| anyhow!("지운 기록이에요"))?;
        doc.fold_comments();
        let r = f(&mut doc);
        write_doc(&self.dir, &doc)?;
        Ok(r)
    }

    /// 다시 받아 적기를 되돌리고 되돌린 기록 · 되돌린 문장 수를 돌려준다
    pub fn undo_redo(&mut self, id: &str) -> Result<(SessionDoc, usize)> {
        let (n, doc) = self.update_saved(id, |d| (d.undo_redo(), d.clone()))?;
        let n = n.ok_or_else(|| anyhow!("되돌릴 다시 받아 적기가 없어요"))?;
        Ok((doc, n))
    }

    /// 번역을 고쳐 저장한다 (녹음 중인 기록이면 그 기록에) → 고친 뒤의 번역
    pub fn update_translation(
        &mut self,
        id: &str,
        f: impl FnOnce(&mut Option<crate::translate::Translation>),
    ) -> Result<Option<crate::translate::Translation>> {
        if let Some(cur) = self.current.as_mut().filter(|c| c.id == id) {
            f(&mut cur.translation);
            let t = cur.translation.clone();
            self.dirty = true;
            self.flush_any()?;
            return Ok(t);
        }
        let path = self.json_path(safe_id(id)?);
        let mut doc: SessionDoc = std::fs::read_to_string(&path)
            .ok()
            .and_then(|t| serde_json::from_str(&t).ok())
            .ok_or_else(|| anyhow!("지운 기록이에요"))?;
        f(&mut doc.translation);
        write_doc(&self.dir, &doc)?;
        Ok(doc.translation)
    }

    /// 묻고 답한 목록을 고쳐 저장한다 (녹음 중인 기록이면 그 기록에)
    pub fn update_qa(&mut self, id: &str, f: impl FnOnce(&mut Vec<QaItem>)) -> Result<()> {
        if let Some(cur) = self.current.as_mut().filter(|c| c.id == id) {
            f(&mut cur.qa);
            self.dirty = true;
            return self.flush_any();
        }
        let path = self.json_path(safe_id(id)?);
        let mut doc: SessionDoc = std::fs::read_to_string(&path)
            .ok()
            .and_then(|t| serde_json::from_str(&t).ok())
            .ok_or_else(|| anyhow!("지운 기록이에요"))?;
        f(&mut doc.qa);
        write_doc(&self.dir, &doc)
    }

    /// 발화를 모두 지운 경우에도 저장 (flush 는 빈 기록을 건너뛴다)
    fn flush_any(&mut self) -> Result<()> {
        let Some(doc) = self.current.as_ref() else {
            return Ok(());
        };
        if !doc.has_content() {
            let p = self.json_path(&doc.id);
            if p.exists() {
                write_doc(&self.dir, doc)?;
            }
            return Ok(());
        }
        self.flush()
    }

    /// 이 폴더의 기록 전부 (최근 것이 앞) — 모든 회의에 묻기. 녹음 중인 기록은 화면이 아니라 앱이 들고 있는 것을
    /// 따로 넣는다 (`SessionStore::current` 는 이 사본에 없다)
    pub fn all_docs(&self) -> Vec<SessionDoc> {
        let mut out: Vec<SessionDoc> = std::fs::read_dir(&self.dir)
            .into_iter()
            .flatten()
            .flatten()
            .filter(|e| e.path().extension().and_then(|x| x.to_str()) == Some("json"))
            .filter_map(|e| std::fs::read_to_string(e.path()).ok())
            .filter_map(|s| serde_json::from_str::<SessionDoc>(&s).ok())
            .map(|mut d| {
                d.fold_comments();
                d
            })
            .collect();
        out.sort_by(|a, b| b.started_at.cmp(&a.started_at).then(b.id.cmp(&a.id)));
        out
    }

    /// 녹음 중인 기록 (앱이 들고 있는 것)
    pub fn current_doc(&self) -> Option<SessionDoc> {
        self.current.clone()
    }

    /// 제목·녹취록 전체에서 찾기 (대소문자 무시)
    pub fn search(&self, query: &str) -> Vec<SearchHit> {
        let q = shown_name(&query.trim().to_lowercase());
        if q.is_empty() {
            return Vec::new();
        }
        let mut out: Vec<SearchHit> = std::fs::read_dir(&self.dir)
            .into_iter()
            .flatten()
            .flatten()
            .filter(|e| e.path().extension().and_then(|x| x.to_str()) == Some("json"))
            .filter_map(|e| std::fs::read_to_string(e.path()).ok())
            .filter_map(|s| serde_json::from_str::<SessionDoc>(&s).ok())
            .filter_map(|d| {
                let in_title = shown_name(&d.title.to_lowercase()).contains(&q);
                let mut hits = 0;
                let mut snippet = String::new();
                for u in &d.utterances {
                    if u.text.to_lowercase().contains(&q) {
                        hits += 1;
                        if snippet.is_empty() {
                            snippet = format!("{} · {}", fmt_time(u.start_ms), around(&u.text, &q, 60));
                        }
                    }
                }
                // 직접 적은 메모 · 코멘트에서도 찾는다
                for c in d.comments.values() {
                    if c.to_lowercase().contains(&q) {
                        hits += 1;
                        if snippet.is_empty() {
                            snippet = format!("코멘트 · {}", around(c, &q, 60));
                        }
                    }
                }
                if d.notes.to_lowercase().contains(&q) {
                    hits += 1;
                    if snippet.is_empty() {
                        snippet = format!("메모 · {}", around(&d.notes, &q, 60));
                    }
                }
                for x in &d.qa {
                    for t in [&x.q, &x.a] {
                        if t.to_lowercase().contains(&q) {
                            hits += 1;
                            if snippet.is_empty() {
                                snippet = format!("묻기 · {}", around(t, &q, 60));
                            }
                        }
                    }
                }
                if !in_title && hits == 0 {
                    return None;
                }
                Some(SearchHit {
                    meta: d.meta(),
                    snippet,
                    hits,
                })
            })
            .collect();
        out.sort_by(|a, b| b.meta.id.cmp(&a.meta.id));
        out
    }

    /// 딸린 파일부터 지우고 기록(`.json`)은 맨 나중에 — 녹음 파일이 다른 프로그램에 잡혀 있어(OneDrive · 백신 · 재생 중)
    /// 못 지우면 기록이 목록에 그대로 남아 나중에 다시 지울 수 있다 (녹음 파일만 고아로 남지 않게)
    pub fn delete(&mut self, id: &str) -> Result<()> {
        let id = safe_id(id)?;
        for ext in ["opus", "wav", "voices", "md", "json"] {
            let p = self.dir.join(format!("{id}.{ext}"));
            match std::fs::remove_file(&p) {
                Ok(()) => {}
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
                Err(e) => {
                    return Err(anyhow!(
                        "{} 파일을 지우지 못했어요 — 다른 프로그램(OneDrive · 백신 · 재생 중인 플레이어)이 쓰고 있을 수 있어요. 잠시 뒤 다시 해 보세요. ({e})",
                        p.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default()
                    ))
                }
            }
        }
        Ok(())
    }
}

/// 찾은 낱말 주변 n 글자
fn around(text: &str, q_lower: &str, n: usize) -> String {
    let chars: Vec<char> = text.chars().collect();
    let lower: Vec<char> = text.to_lowercase().chars().collect();
    let q: Vec<char> = q_lower.chars().collect();
    // 소문자 변환으로 길이가 달라지는 드문 경우엔 앞부분만
    if lower.len() != chars.len() || q.is_empty() {
        return chars.iter().take(n).collect();
    }
    let pos = lower.windows(q.len()).position(|w| w == q.as_slice()).unwrap_or(0);
    let start = pos.saturating_sub(n / 3);
    let end = (start + n).min(chars.len());
    let mut s: String = chars[start..end].iter().collect();
    if start > 0 {
        s.insert(0, '…');
    }
    if end < chars.len() {
        s.push('…');
    }
    s
}

pub(crate) fn safe_id(id: &str) -> Result<&str> {
    if id.is_empty() || id.contains(['/', '\\', ':', '.']) {
        return Err(anyhow!("잘못된 기록 이름"));
    }
    Ok(id)
}

/// 기록 목록용 요약 캐시: 파일 경로 → ((크기, 수정 시각), 요약)
type MetaCache = HashMap<PathBuf, ((u64, Option<SystemTime>), SessionMeta)>;
static META_CACHE: std::sync::LazyLock<Mutex<MetaCache>> = std::sync::LazyLock::new(|| Mutex::new(HashMap::new()));

/// 기록(JSON) + 읽기용 Markdown
pub(crate) fn write_doc(dir: &Path, doc: &SessionDoc) -> Result<()> {
    write_json(dir, doc)?;
    write_md(dir, doc)
}

fn write_json(dir: &Path, doc: &SessionDoc) -> Result<()> {
    std::fs::create_dir_all(dir)?;
    let json = dir.join(format!("{}.json", doc.id));
    let tmp = dir.join(format!("{}.json.tmp", doc.id));
    {
        // 디스크에 다 쓴 뒤에 바꿔치기한다 — 갑자기 전원이 꺼져도 빈 파일이 남지 않게
        use std::io::Write;
        let mut f = std::fs::File::create(&tmp)?;
        f.write_all(&serde_json::to_vec_pretty(doc)?)?;
        f.sync_all()?;
    }
    std::fs::rename(&tmp, &json)?;
    Ok(())
}

fn write_md(dir: &Path, doc: &SessionDoc) -> Result<()> {
    std::fs::write(dir.join(format!("{}.md", doc.id)), doc.to_markdown())?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 예전에 '∶' 로 남은 제목도 ':' 로 찾는다 (휴대폰이 보낸 녹음)
    #[test]
    fn titles_from_the_phone_are_found_with_a_real_colon() {
        assert_eq!(shown_name("오후 3\u{2236}00 녹음.m4a"), "오후 3:00 녹음.m4a");
        let dir = std::env::temp_dir().join(format!("bd-colon-search-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let mut d = SessionDoc::new("x".into());
        d.title = "12월 22일 오후 3\u{2236}00 녹음".into();
        std::fs::write(dir.join("a.json"), serde_json::to_string(&d).unwrap()).unwrap();
        let s = SessionStore::new(dir.clone());
        assert_eq!(s.search("3:00").len(), 1);
        assert_eq!(s.search("3\u{2236}00").len(), 1);
        assert_eq!(s.search("4:00").len(), 0);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn ai_title_goes_after_the_date_title() {
        assert_eq!(with_ai_title("12월 03일 15:33 회의", "MIS 개발 회의"), "12월 03일 15:33 회의 - MIS 개발 회의");
        assert_eq!(with_ai_title(" 12월 03일 15:33 회의 ", " 주간 보고 "), "12월 03일 15:33 회의 - 주간 보고");
        // 모델이 날짜 제목까지 되풀이해 적었으면 두 번 붙이지 않는다
        assert_eq!(with_ai_title("12월 03일 15:33 회의", "12월 03일 15:33 회의 - 주간 보고"), "12월 03일 15:33 회의 - 주간 보고");
        assert_eq!(with_ai_title("", "주간 보고"), "주간 보고");
    }

    fn u(id: u64, start: u64, speaker: u32) -> Utterance {
        Utterance {
            id,
            start_ms: start,
            end_ms: start + 4000,
            speaker: Some(speaker),
            text: format!("문장 {id}"),
            edited: false,
        }
    }

    fn uv(id: u64, e: [f32; 3]) -> UtteranceVoice {
        let n = e.iter().map(|x| x * x).sum::<f32>().sqrt();
        UtteranceVoice {
            id,
            embedding: e.iter().map(|x| x / n).collect(),
            dur_ms: 4000,
        }
    }

    #[test]
    fn ids_started_in_the_same_second_do_not_collide() {
        let dir = std::env::temp_dir().join(format!("bd-unique-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let mut store = SessionStore::new(dir.clone());
        assert_eq!(store.unique_id("2026-11-20_160102"), "2026-11-20_160102");
        std::fs::write(dir.join("2026-11-20_160102.json"), "{}").unwrap();
        assert_eq!(store.unique_id("2026-11-20_160102"), "2026-11-20_160102-2");
        // 녹음 중인 기록과도 겹치지 않게
        let mut cur = SessionDoc::new("x".into());
        cur.id = "2026-11-20_160102-2".into();
        store.begin(cur);
        assert_eq!(store.unique_id("2026-11-20_160102"), "2026-11-20_160102-3");
        assert!(safe_id("2026-11-20_160102-3").is_ok());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_record_is_deleted_only_when_its_file_is_surely_gone() {
        let dir = std::env::temp_dir().join(format!("bd-deleted-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let mut store = SessionStore::new(dir.clone());
        std::fs::write(dir.join("a.json"), "{").unwrap();
        assert!(!store.is_deleted("a"), "망가진 기록은 지운 것이 아니다");
        store.delete("a").unwrap();
        assert!(store.is_deleted("a"));
        assert!(!store.is_deleted("../a"));
        // 녹음 중인 기록은 파일이 아직 없어도 있다
        let mut cur = SessionDoc::new("x".into());
        cur.id = "now".into();
        store.begin(cur);
        assert!(!store.is_deleted("now"));
        // 보관함째 안 보이면(드라이브가 빠짐) 모르는 것
        std::fs::remove_dir_all(&dir).unwrap();
        assert!(!store.is_deleted("a"));
    }

    #[test]
    fn default_speaker_names_in_text_are_replaced_at_once() {
        let map: BTreeMap<u32, String> = [(1, "화자 2".to_string()), (2, "김 팀장".to_string())].into();
        let r = |t: &str| replace_default_speakers(t, &map);
        assert_eq!(r("- 일정 확인 (화자 2)"), "- 일정 확인 (김 팀장)");
        assert_eq!(r("화자 2: 일정 · 담당: 화자2"), "김 팀장: 일정 · 담당: 김 팀장");
        // 한 번에 바꾸므로 "화자 1" → "화자 2" 가 다시 "김 팀장" 이 되지 않는다
        assert_eq!(r("화자 1, 화자 2"), "화자 2, 김 팀장");
        // 다른 화자 · 다른 낱말은 그대로
        for t in ["화자 20 의견", "발화자 2", "화자 2명이 참석", "화자 3", "화자", "화자 "] {
            assert_eq!(r(t), t);
        }
        assert_eq!(default_speaker_no("화자 12"), Some(12));
        assert_eq!(default_speaker_no("화자 1a"), None);
        assert_eq!(default_speaker_no("김 팀장"), None);
    }

    #[test]
    fn summary_follows_names_given_while_summarizing() {
        let mut then = SessionDoc::new("로컬".into());
        then.utterances = vec![u(0, 0, 0), u(1, 5000, 1), u(2, 10000, 2), u(3, 15000, 1), u(4, 20000, 2), u(5, 25000, 2)];
        then.speakers.insert(3, "박 대리".into());
        then.utterances.push(u(6, 30000, 3));
        let text = "- 일정 확인 (화자 1)\n- 예산 (화자 2)\n- 장표 (화자 3)\n- 회의실 (박 대리)";
        let mut now = then.clone();
        // 1번(화자 2)에 이름을 붙이고, 0번(화자 1)을 2번(화자 3)에 합치고, 사람 이름은 고쳤다
        now.speakers.insert(1, "이도현".into());
        now.speaker_map.insert(0, 2);
        now.utterances[0].speaker = Some(2);
        now.speakers.insert(3, "최 부장".into());
        assert_eq!(
            now.carry_speaker_names(text, &then),
            "- 일정 확인 (화자 3)\n- 예산 (이도현)\n- 장표 (화자 3)\n- 회의실 (박 대리)"
        );
        // 문단 하나만 다른 화자로 옮긴 것은 이름이 바뀐 게 아니다 (2번 문장 셋 중 하나)
        let mut moved = then.clone();
        moved.utterances[2].speaker = Some(0);
        assert_eq!(moved.carry_speaker_names(text, &then), text);
        // 아무것도 안 바뀌면 그대로
        assert_eq!(then.carry_speaker_names(text, &then), text);
    }

    #[test]
    fn refinement_keeps_manual_edits_and_names_and_renumbers() {
        let mut d = SessionDoc::new("로컬".into());
        // 실시간: 0, 1, 2, 3 — 2는 사실 0과 같은 사람, 3번 화자 문장 하나는 사람이 100번(새 화자)으로 옮겨 둠
        d.utterances = vec![u(0, 0, 0), u(1, 5000, 1), u(2, 10000, 2), u(3, 15000, 3), u(4, 20000, 100), u(5, 25000, 1)];
        d.speakers.insert(2, "김 팀장".into());
        let labels = [[0, 0, 0], [1, 1, 1], [2, 2, 0], [3, 3, 3], [4, 3, 1], [5, 1, 1]];
        let r = d.apply_refinement(&labels, &[], &BTreeMap::new(), &[]);
        assert_eq!(r.moved, 1);
        let spk: Vec<Option<u32>> = d.utterances.iter().map(|u| u.speaker).collect();
        // 0,2 → 0 · 1 → 1 · 3 → 2 (번호를 빈틈없이) · 사람이 옮긴 100번은 그대로
        assert_eq!(spk, vec![Some(0), Some(1), Some(0), Some(2), Some(100), Some(1)]);
        // 사라진 2번 화자의 이름은 합쳐진 0번이 이어받는다
        assert_eq!(d.speakers.get(&0).map(String::as_str), Some("김 팀장"));
    }

    #[test]
    fn refinement_follows_merges_made_during_recording() {
        let mut d = SessionDoc::new("로컬".into());
        // 녹음 중에 사람이 1번을 0번에 합쳐 둠 → 다시 정리도 합친 채로 계산해 둘을 같은 곳(2번)으로 보낸다
        d.speaker_map.insert(1, 0);
        d.utterances = vec![u(0, 0, 0), u(1, 5000, 0), u(2, 10000, 2), u(3, 15000, 0)];
        let labels = [[0, 0, 2], [1, 1, 2], [2, 2, 2], [3, 0, 0]];
        let r = d.apply_refinement(&labels, &[], &BTreeMap::new(), &[]);
        assert_eq!(r.moved, 2);
        // 2번과 합쳐진 0·1 은 함께 0번(다시 매긴 번호)으로, 따로 남은 문장 3은 1번
        assert_eq!(
            d.utterances.iter().map(|u| u.speaker).collect::<Vec<_>>(),
            vec![Some(1), Some(1), Some(1), Some(0)]
        );
        assert!(d.speaker_map.is_empty());
    }

    #[test]
    fn refinement_names_by_voice_but_never_over_a_manual_name() {
        let known = vec![
            KnownVoice {
                name: "김 팀장".into(),
                embedding: vec![1.0, 0.0, 0.0],
            },
            KnownVoice {
                name: "박 대리".into(),
                embedding: vec![0.0, 1.0, 0.0],
            },
            KnownVoice {
                name: "이 과장".into(),
                embedding: vec![0.0, 0.0, 1.0],
            },
        ];
        let mut d = SessionDoc::new("로컬".into());
        d.utterances = vec![u(0, 0, 0), u(1, 5000, 0), u(2, 10000, 1), u(3, 15000, 1), u(4, 20000, 2), u(5, 25000, 2)];
        // 0번: 녹음 중 목소리로 "박 대리"라고 붙였지만 회의 전체로 보면 김 팀장 · 2번: 사람이 직접 "최 부장"
        d.speakers.insert(0, "박 대리".into());
        d.speakers.insert(2, "최 부장".into());
        let voices = [
            uv(0, [1.0, 0.05, 0.0]),
            uv(1, [1.0, 0.0, 0.05]),
            uv(2, [0.0, 1.0, 0.1]),
            uv(3, [0.05, 1.0, 0.0]),
            uv(4, [0.0, 0.0, 1.0]),
            uv(5, [0.0, 0.1, 1.0]),
        ];
        let auto: BTreeMap<u32, String> = [(0, "박 대리".to_string())].into();
        let labels = [[0, 0, 0], [1, 0, 0], [2, 1, 1], [3, 1, 1], [4, 2, 2], [5, 2, 2]];
        let r = d.apply_refinement(&labels, &voices, &auto, &known);
        assert_eq!(d.speakers.get(&0).map(String::as_str), Some("김 팀장"));
        assert_eq!(d.speakers.get(&1).map(String::as_str), Some("박 대리"));
        assert_eq!(d.speakers.get(&2).map(String::as_str), Some("최 부장"));
        assert_eq!(r.named, 1);
        // 이름 붙은 화자의 목소리 → 목소리 기억으로
        let named: Vec<String> = d.named_voices(&voices).into_iter().map(|x| x.0).collect();
        assert_eq!(named, vec!["김 팀장", "박 대리", "최 부장"]);
    }

    #[test]
    fn a_name_the_user_fixed_or_typed_is_never_taken_back() {
        let known = vec![KnownVoice {
            name: "앨리스".into(),
            embedding: vec![0.0, 0.0, 1.0],
        }];
        let mut d = SessionDoc::new("로컬".into());
        d.utterances = vec![u(0, 0, 0), u(1, 5000, 0), u(2, 10000, 1)];
        // 녹음 중 0번에 목소리로 "앨리스"가 붙었는데, 사람이 0번을 "밥"으로 고치고 1번(말이 짧음)에 "앨리스"를 직접 붙임
        d.speakers.insert(0, "밥".into());
        d.speakers.insert(1, "앨리스".into());
        let auto: BTreeMap<u32, String> = [(0, "앨리스".to_string())].into();
        let voices = [uv(0, [1.0, 0.0, 0.0]), uv(1, [1.0, 0.1, 0.0])];
        let labels = [[0, 0, 0], [1, 0, 0], [2, 1, 1]];
        d.apply_refinement(&labels, &voices, &auto, &known);
        assert_eq!(d.speakers.get(&0).map(String::as_str), Some("밥"));
        assert_eq!(d.speakers.get(&1).map(String::as_str), Some("앨리스"));
    }

    #[test]
    fn a_stale_screen_copy_cannot_undo_refinement() {
        let dir = std::env::temp_dir().join(format!("bd-stale-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut store = SessionStore::new(dir.clone());
        let mut d = SessionDoc::new("로컬".into());
        d.id = "2026-11-15_140000".into();
        d.utterances = vec![u(0, 0, 0), u(1, 5000, 1), u(2, 10000, 2)];
        // 화면이 녹음 중에 들고 있던 사본 (정리 전)
        let mut screen = d.clone();
        store.begin(d);
        // 회의가 끝나 다시 정리: 2번은 0번과 같은 사람
        store.current.as_mut().unwrap().apply_refinement(&[[0, 0, 0], [1, 1, 1], [2, 2, 0]], &[], &BTreeMap::new(), &[]);
        // 그 순간 사람이 제목 · 글자를 고친 사본이 늦게 저장됨 (녹음 중 경로)
        screen.title = "고친 제목".into();
        screen.utterances[1].text = "고친 글자".into();
        store.save_doc(screen.clone()).unwrap();
        let cur = store.current.clone().unwrap();
        assert_eq!(cur.utterances.iter().map(|u| u.speaker).collect::<Vec<_>>(), vec![Some(0), Some(1), Some(0)]);
        assert_eq!((cur.title.as_str(), cur.utterances[1].text.as_str()), ("고친 제목", "고친 글자"));
        // 녹음이 끝난 뒤(저장된 기록) 경로도 마찬가지
        store.flush().unwrap();
        store.current = None;
        screen.utterances[0].text = "또 고침".into();
        store.save_doc(screen).unwrap();
        let saved = store.load("2026-11-15_140000").unwrap();
        assert_eq!(saved.utterances.iter().map(|u| u.speaker).collect::<Vec<_>>(), vec![Some(0), Some(1), Some(0)]);
        assert_eq!(saved.utterances[0].text, "또 고침");
        assert_eq!(saved.speaker_rev, 1);
        let _ = std::fs::remove_dir_all(&dir);
    }

    fn ut(id: u64, text: &str) -> Utterance {
        Utterance {
            id,
            start_ms: id * 5000,
            end_ms: id * 5000 + 4000,
            speaker: Some(0),
            text: text.into(),
            edited: false,
        }
    }

    #[test]
    fn redo_keeps_sentences_edited_meanwhile_and_can_be_undone() {
        let mut d = SessionDoc::new("로컬".into());
        d.utterances = vec![ut(0, "가"), ut(1, "나"), ut(2, "다"), ut(3, "라")];
        // 다시 받아 적는 사이 사람이 1번을 고치고 3번을 지웠다
        d.utterances[1].text = "나 (고침)".into();
        d.utterances.remove(3);
        let results = [
            (0, "가".to_string(), "가가".to_string()),
            (1, "나".to_string(), "나나".to_string()),
            (2, "다".to_string(), "다".to_string()),
            (3, "라".to_string(), "라라".to_string()),
        ];
        let edits = d.apply_redo("large-v3-q5_0", &results);
        assert_eq!(edits, vec![RedoEdit { id: 0, before: "가".into(), text: "가가".into() }]);
        let texts = |d: &SessionDoc| d.utterances.iter().map(|u| u.text.clone()).collect::<Vec<_>>();
        assert_eq!(texts(&d), ["가가", "나 (고침)", "다"]);
        // 같은 문장을 다른 모델로 또 다시 받아 적어도 되돌릴 글은 처음 글
        d.apply_redo("large-v3-q5_0", &[(0, "가가".into(), "가가가".into())]);
        assert_eq!(
            d.redo.as_ref().unwrap().changed[&0],
            RedoChange { before: "가".into(), after: "가가가".into(), between: vec!["가가".into()] }
        );
        // 다시 받아 적은 뒤 사람이 고친 문장은 되돌리지 않는다
        d.apply_redo("large-v3-q5_0", &[(2, "다".into(), "다다".into())]);
        d.utterances[2].text = "다 (또 고침)".into();
        assert_eq!(d.undo_redo(), Some(1));
        assert_eq!(texts(&d), ["가", "나 (고침)", "다 (또 고침)"]);
        assert!(d.redo.is_none());
        assert_eq!(d.undo_redo(), None);
    }

    #[test]
    fn a_stale_screen_copy_keeps_the_redone_text() {
        let dir = std::env::temp_dir().join(format!("bd-redo-stale-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut store = SessionStore::new(dir.clone());
        let mut d = SessionDoc::new("로컬".into());
        d.id = "2026-11-27_140000".into();
        d.utterances = vec![ut(0, "가"), ut(1, "나")];
        write_doc(&dir, &d).unwrap();
        // 화면이 들고 있던 사본 (다시 받아 적기 전)
        let mut screen = d.clone();
        let edits = store
            .update_saved(&d.id, |doc| doc.apply_redo("m", &[(0, "가".into(), "가가".into()), (1, "나".into(), "나나".into())]))
            .unwrap();
        assert_eq!(edits.len(), 2);
        // 그 사이 화면에서 1번만 고친 사본이 늦게 저장됨 (redo 정보는 화면이 모른다)
        screen.utterances[1].text = "나 (고침)".into();
        store.save_doc(screen).unwrap();
        let saved = store.load(&d.id).unwrap();
        assert_eq!(saved.utterances.iter().map(|u| u.text.as_str()).collect::<Vec<_>>(), ["가가", "나 (고침)"]);
        assert!(saved.redo.is_some(), "다시 받아 적기 기록은 앱만 고친다");
        // 다시 받아 적은 글까지 받은 사본에서 사람이 원래 글로 되돌려 고친 문장은 그대로 둔다
        let mut fresh = saved.clone();
        fresh.utterances[0].text = "가".into();
        store.save_doc(fresh).unwrap();
        assert_eq!(store.load(&d.id).unwrap().utterances[0].text, "가");
        // (되돌리기를 보려고 다시 받아 적은 글로)
        store.update_saved(&d.id, |doc| doc.utterances[0].text = "가가".into()).unwrap();
        // 되돌리면 고치지 않은 문장만 원래 글로
        let (back, n) = store.undo_redo(&d.id).unwrap();
        assert_eq!(n, 1);
        assert_eq!(back.utterances.iter().map(|u| u.text.as_str()).collect::<Vec<_>>(), ["가", "나 (고침)"]);
        assert!(store.undo_redo(&d.id).is_err());
        // 녹음 중인 기록은 고치지 않는다
        let mut live = SessionDoc::new("로컬".into());
        live.id = "2026-11-27_150000".into();
        store.begin(live);
        assert!(store.update_saved("2026-11-27_150000", |_| ()).is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn sentences_people_corrected_are_left_alone_by_redo() {
        let dir = std::env::temp_dir().join(format!("bd-redo-edited-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut store = SessionStore::new(dir.clone());
        // 녹음 중에 0번을 고쳤다
        let mut live = SessionDoc::new("로컬".into());
        live.id = "2026-11-27_160000".into();
        live.utterances = vec![ut(0, "가"), ut(1, "나"), ut(2, "다")];
        let mut screen = live.clone();
        store.begin(live);
        screen.utterances[0].text = "가 (회의 중 고침)".into();
        store.save_doc(screen).unwrap();
        assert!(store.current.as_ref().unwrap().utterances[0].edited);
        store.flush().unwrap();
        store.current = None;
        // 녹음이 끝난 뒤 1번을 고쳤다 (화면 사본에는 표시가 없다 — 앱이 정한다)
        let mut after = store.load("2026-11-27_160000").unwrap();
        after.utterances[1].text = "나 (끝나고 고침)".into();
        after.utterances[1].edited = false;
        store.save_doc(after).unwrap();
        let saved = store.load("2026-11-27_160000").unwrap();
        assert_eq!(saved.utterances.iter().map(|u| u.edited).collect::<Vec<_>>(), [true, true, false]);
        // 다시 받아 적기는 고친 두 문장을 건드리지 않는다
        let seen: Vec<_> = saved.utterances.iter().map(|u| (u.id, u.text.clone(), format!("{}!", u.text))).collect();
        let edits = store.update_saved("2026-11-27_160000", |d| d.apply_redo("m", &seen)).unwrap();
        assert_eq!(edits.iter().map(|e| e.id).collect::<Vec<_>>(), [2]);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_stale_copy_from_between_two_redos_keeps_the_latest_text() {
        let dir = std::env::temp_dir().join(format!("bd-redo-abc-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut store = SessionStore::new(dir.clone());
        let mut d = SessionDoc::new("로컬".into());
        d.id = "2026-11-27_170000".into();
        d.utterances = vec![ut(0, "A")];
        write_doc(&dir, &d).unwrap();
        // 한 모델로 A → B, 화면이 B 까지 받은 사본을 들고 있는 사이 다른 모델로 이어서 B → C
        store.update_saved(&d.id, |doc| doc.apply_redo("m1", &[(0, "A".into(), "B".into())])).unwrap();
        let screen = store.load(&d.id).unwrap();
        store.update_saved(&d.id, |doc| doc.apply_redo("m2", &[(0, "B".into(), "C".into())])).unwrap();
        // 사람이 고치지 않은 그 사본이 늦게 저장돼도 C 를 지키고, 고친 문장으로 보지 않는다
        store.save_doc(screen).unwrap();
        let saved = store.load(&d.id).unwrap();
        assert_eq!((saved.utterances[0].text.as_str(), saved.utterances[0].edited), ("C", false));
        assert_eq!(saved.redo.as_ref().unwrap().changed[&0].between, ["B"]);
        // 되돌리면 처음 글로
        let (back, _) = store.undo_redo(&d.id).unwrap();
        assert_eq!(back.utterances[0].text, "A");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn refinement_can_be_undone_back_to_the_live_speakers() {
        let dir = std::env::temp_dir().join(format!("bd-undo-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut store = SessionStore::new(dir.clone());
        let mut d = SessionDoc::new("로컬".into());
        d.id = "2026-11-16_135933".into();
        // 녹음 중: 다섯 명, 넷에 이름 · 4번은 사람이 2번에 합쳐 둠
        d.utterances = vec![u(0, 0, 0), u(1, 5000, 1), u(2, 10000, 2), u(3, 15000, 3), u(4, 20000, 2), u(5, 25000, 0)];
        d.speaker_map.insert(4, 2);
        for (k, n) in [(0, "이낙원 실장님"), (1, "가"), (2, "이도현 매니저"), (3, "나")] {
            d.speakers.insert(k, n.into());
        }
        let screen = d.clone();
        store.begin(d);
        // 다시 정리가 모두 둘로 합쳐 버림
        let labels = [[0, 0, 2], [1, 1, 0], [2, 2, 2], [3, 3, 0], [4, 4, 2], [5, 0, 0]];
        store.current.as_mut().unwrap().apply_refinement(&labels, &[], &BTreeMap::new(), &[]);
        store.flush().unwrap();
        store.current = None;
        let refined = store.load("2026-11-16_135933").unwrap();
        assert_eq!(refined.speakers.len(), 2);
        assert!(refined.before_refine.is_some());
        // 정리 전 화면 사본이 늦게 저장돼도 되돌릴 거리는 남는다
        let mut late = screen.clone();
        late.utterances[1].text = "고친 글자".into();
        store.save_doc(late).unwrap();
        assert!(store.load("2026-11-16_135933").unwrap().before_refine.is_some());

        let back = store.undo_refinement("2026-11-16_135933").unwrap();
        assert_eq!(
            back.utterances.iter().map(|u| u.speaker).collect::<Vec<_>>(),
            vec![Some(0), Some(1), Some(2), Some(3), Some(2), Some(0)]
        );
        assert_eq!(back.speakers, screen.speakers);
        assert_eq!(back.utterances[1].text, "고친 글자");
        assert!(back.before_refine.is_none());
        assert_eq!(back.speaker_rev, refined.speaker_rev + 1);
        // 되돌리기 전에 들고 있던 화면 사본(정리된 것)이 늦게 저장돼도 되돌린 배정을 덮지 않는다
        store.save_doc(refined).unwrap();
        let saved = store.load("2026-11-16_135933").unwrap();
        assert_eq!(saved.speakers, screen.speakers);
        assert_eq!(saved.utterances[3].speaker, Some(3));
        assert!(store.undo_refinement("2026-11-16_135933").is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn nothing_to_undo_when_refinement_changed_nothing() {
        let mut d = SessionDoc::new("로컬".into());
        d.utterances = vec![u(0, 0, 0), u(1, 5000, 1)];
        d.speakers.insert(1, "박 대리".into());
        d.apply_refinement(&[[0, 0, 0], [1, 1, 1]], &[], &BTreeMap::new(), &[]);
        assert!(d.before_refine.is_none());
        assert!(!d.undo_refinement());
    }

    #[test]
    fn voices_follow_utterances_moved_by_hand() {
        // 실시간 0번이었던 문장 둘 중 하나를 사람이 새 화자(100번)로 옮기고 이름을 붙임
        let mut d = SessionDoc::new("로컬".into());
        d.utterances = vec![u(0, 0, 0), u(1, 5000, 100), u(2, 10000, 0)];
        d.speakers.insert(0, "김 팀장".into());
        d.speakers.insert(100, "박 대리".into());
        let voices = [uv(0, [1.0, 0.0, 0.0]), uv(1, [0.0, 1.0, 0.0]), uv(2, [1.0, 0.1, 0.0])];
        let named = d.named_voices(&voices);
        let get = |n: &str| named.iter().find(|x| x.0 == n).unwrap();
        // 박 대리의 목소리는 옮긴 문장에서, 김 팀장 목소리에는 박 대리 문장이 섞이지 않는다
        assert!(get("박 대리").1[1] > 0.99);
        assert!(get("김 팀장").1[1] < 0.1);
        assert!((get("김 팀장").2 - 8.0).abs() < 1e-3);
        // 지운 문장의 목소리는 빠진다
        d.utterances.retain(|u| u.id != 1);
        assert!(d.named_voices(&voices).iter().all(|x| x.0 != "박 대리"));
    }

    /// 묻고 답한 것은 앱만 고친다 — 묻기 전에 만든 화면 사본이 늦게 저장돼도 새 답이 남는다
    #[test]
    fn answers_survive_stale_screen_copies() {
        let dir = std::env::temp_dir().join(format!("bd-qa-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut d = SessionDoc::new("로컬".into());
        d.id = "2026-11-19_100000".into();
        d.utterances = vec![u(0, 0, 0)];
        write_doc(&dir, &d).unwrap();
        let mut store = SessionStore::new(dir.clone());
        let screen = store.load(&d.id).unwrap();
        let item = QaItem { q: "VPN 비용은?".into(), a: "월 12만 원이에요 [00:00]".into(), at: "2026-11-19 10:05".into(), model: "m".into(), partial: true };
        store.update_qa(&d.id, |qa| qa.push(item.clone())).unwrap();
        // 화면 사본(답이 없는)으로 메모를 저장
        let mut late = screen;
        late.notes = "메모".into();
        store.save_doc(late).unwrap();
        let saved = store.load(&d.id).unwrap();
        assert_eq!((saved.notes.as_str(), saved.qa.clone()), ("메모", vec![item.clone()]));
        let md = saved.to_markdown();
        assert!(md.contains("## 묻고 답하기\n\n**Q. VPN 비용은?**\n\n월 12만 원이에요 [00:00]"), "{md}");
        let hit = &store.search("12만")[0];
        assert!(hit.snippet.starts_with("묻기 · "), "{}", hit.snippet);
        // 같은 답을 두 번 지워도(지우기를 빠르게 두 번) 다음 답은 남는다
        let next = QaItem { q: "다음 질문".into(), ..Default::default() };
        store.update_qa(&d.id, |qa| qa.push(next.clone())).unwrap();
        store.update_qa(&d.id, |qa| remove_qa(qa, Some(&item))).unwrap();
        store.update_qa(&d.id, |qa| remove_qa(qa, Some(&item))).unwrap();
        assert_eq!(store.load(&d.id).unwrap().qa, vec![next]);
        store.update_qa(&d.id, |qa| remove_qa(qa, None)).unwrap();
        assert!(store.load(&d.id).unwrap().qa.is_empty());
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// 번역도 앱만 고친다 — 번역 전에 만든 화면 사본이 늦게 저장돼도 번역이 남고, 지우기는 번역만
    #[test]
    fn translation_survives_stale_screen_copies() {
        let dir = std::env::temp_dir().join(format!("bd-tr-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut d = SessionDoc::new("로컬".into());
        d.id = "2026-11-20_100000".into();
        d.utterances = vec![u(0, 0, 0)];
        write_doc(&dir, &d).unwrap();
        let mut store = SessionStore::new(dir.clone());
        let screen = store.load(&d.id).unwrap();
        let src = d.utterances[0].text.trim().to_string();
        let item = crate::translate::TrItem { src, text: "Hello".into() };
        let t = store.update_translation(&d.id, |t| crate::translate::merge(t, "en", vec![(0, item.clone())])).unwrap();
        assert_eq!(t.as_ref().map(|t| t.items.len()), Some(1));
        let mut late = screen;
        late.notes = "메모".into();
        store.save_doc(late).unwrap();
        let saved = store.load(&d.id).unwrap();
        assert_eq!(saved.notes, "메모");
        assert_eq!(saved.translation.as_ref().and_then(|t| t.items.get(&0)), Some(&item));
        store.update_translation(&d.id, |t| *t = None).unwrap();
        let cleared = store.load(&d.id).unwrap();
        assert!(cleared.translation.is_none() && cleared.notes == "메모" && cleared.utterances.len() == 1);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn autosave_slows_down_for_long_meetings() {
        assert_eq!(autosave_every(0), Duration::from_secs(2));
        assert!(autosave_every(400) > Duration::from_secs(3));
        assert_eq!(autosave_every(5000), Duration::from_secs(10));
    }

    #[test]
    fn list_reuses_unchanged_records() {
        let dir = std::env::temp_dir().join(format!("bd-list-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut d = SessionDoc::new("로컬".into());
        d.id = "2026-11-15_090000".into();
        d.utterances = vec![u(0, 0, 0)];
        write_doc(&dir, &d).unwrap();
        let mut store = SessionStore::new(dir.clone());
        assert_eq!(store.list()[0].count, 1);
        d.utterances.push(u(1, 5000, 1));
        write_doc(&dir, &d).unwrap();
        // 크기가 바뀌었으니 다시 읽는다
        assert_eq!(store.list()[0].count, 2);
        store.delete(&d.id).unwrap();
        assert!(store.list().is_empty());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn notes_and_comments_are_saved_while_recording_and_after() {
        let dir = std::env::temp_dir().join(format!("bd-notes-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut store = SessionStore::new(dir.clone());
        let mut d = SessionDoc::new("로컬".into());
        d.id = "2026-11-16_100000".into();
        d.utterances = vec![u(0, 0, 0), u(1, 5000, 1)];
        let mut screen = d.clone();
        store.begin(d);
        // 녹음 중: 화면에서 메모(시각 줄 = 코멘트) · 요약을 고침 (그 사이 새 문장이 들어옴)
        store.current.as_mut().unwrap().upsert(u(2, 10000, 0));
        screen.notes = "결제 일정 다시 확인\n[00:05] 숫자 확인 필요".into();
        screen.summary = Some("직접 쓴 요약".into());
        screen.summary_edited = true;
        store.save_doc(screen.clone()).unwrap();
        let cur = store.current.clone().unwrap();
        assert_eq!(cur.utterances.len(), 3);
        assert_eq!(cur.notes, "결제 일정 다시 확인\n[00:05] 숫자 확인 필요");
        assert_eq!(cur.anchored_comments()[0].1, Some(1));
        assert!(cur.summary_edited);
        // 문장을 지워도 코멘트는 메모에 남아 가장 가까운 문장으로 옮겨 붙는다 (00:05 → 00:00~00:04 문장)
        screen.utterances.retain(|x| x.id != 1);
        screen.deleted = vec![1];
        store.save_doc(screen.clone()).unwrap();
        let cur = store.current.clone().unwrap();
        assert_eq!(cur.anchored_comments()[0].1, Some(0));
        // 녹음이 끝난 뒤(저장된 기록)에도
        store.flush().unwrap();
        store.current = None;
        screen.deleted.clear();
        screen.notes.push_str("\n\n[00:00] 첫 문장\n두 줄\n\n- 다음 회의 때 확인");
        store.save_doc(screen).unwrap();
        let saved = store.load("2026-11-16_100000").unwrap();
        assert!(saved.comments.is_empty());
        let md = saved.to_markdown();
        // 메모 칸에는 시각 없는 줄만, 시각 줄은 녹취록 그 문단 아래에만
        assert!(md.contains("## 메모\n\n결제 일정 다시 확인\n\n- 다음 회의 때 확인\n\n## 녹취록"));
        assert!(md.contains("> 💬 `00:00` 첫 문장  \n> 두 줄\n\n> 💬 `00:05` 숫자 확인 필요"));
        assert_eq!(md.matches("숫자 확인 필요").count(), 1);
        // 요약에 보내는 녹취록에는 메모 · 코멘트가 섞이지 않는다
        assert!(!saved.to_text().contains("첫 문장"));
        // 메모 · 코멘트로도 찾는다
        assert_eq!(store.search("두 줄").len(), 1);
        assert_eq!(store.search("결제 일정").len(), 1);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn memo_lines_with_a_time_are_comments() {
        assert_eq!(parse_stamp("[20:35] 인수인계"), Some((1_235_000, "인수인계")));
        assert_eq!(parse_stamp("  - [1:02:03]  둘"), Some((3_723_000, " 둘")));
        assert_eq!(parse_stamp("* [75:00]"), Some((4_500_000, "")));
        for no in ["- [ ] 할 일", "[20:5] 짧음", "[20:61] 초 넘침", "[1:60:00] 분 넘침", "글 [20:35]", "-[20:35] 붙음", "[ab:cd]"] {
            assert_eq!(parse_stamp(no), None, "{no}");
        }
        let notes = "회의 전체 메모\n[00:07] 결제 모듈\n- 금요일 공유\n[00:35] 인덱스\n\n- 피드백 양식\n[00:40]\n\n[00:50]\n이어서 적음";
        let c = note_comments(notes);
        let got: Vec<(u64, usize, usize, &str)> = c.iter().map(|c| (c.ms, c.from, c.to, c.text.as_str())).collect();
        // 빈 줄 · 다음 시각 줄에서 끝나고, 글이 없는 시각 줄([00:40])은 코멘트가 아니다
        assert_eq!(
            got,
            vec![
                (7000, 1, 3, "결제 모듈\n- 금요일 공유"),
                (35000, 3, 4, "인덱스"),
                (50000, 8, 10, "이어서 적음")
            ]
        );
    }

    #[test]
    fn a_memo_comment_sticks_to_the_sentence_spoken_at_that_time() {
        let mut d = SessionDoc::new("로컬".into());
        // 0: 0~4초 · 1: 5.4~9.4초 · 2: 30~34초
        d.utterances = vec![u(0, 0, 0), u(1, 5400, 1), u(2, 30000, 0)];
        d.notes = "[00:05] 문장에서 단 코멘트(시작 초)\n[00:08] 말하는 중\n[00:12] 빈 곳 · 앞이 가까움\n[00:25] 빈 곳 · 뒤가 가까움\n[01:00] 끝 뒤".into();
        let at: Vec<Option<u64>> = d.anchored_comments().into_iter().map(|x| x.1).collect();
        assert_eq!(at, vec![Some(1), Some(1), Some(1), Some(2), Some(2)]);
        // 문장이 아직 없으면(녹음 직후) 붙을 곳이 없다
        d.utterances.clear();
        assert_eq!(d.anchored_comments()[0].1, None);
    }

    #[test]
    fn speaker_stats_count_time_turns_and_the_longest_turn() {
        let mut d = SessionDoc::new("로컬".into());
        // 화자 0: 0~4 · 5~9 (이어 말함 → 발언 1번, 0~9초) · 40~44 (15초 넘게 쉬고 다시 → 2번째)
        // 화자 1: 20~24 · 화자 2 는 화자 1 에 합쳐짐: 30~34 → 화자 1 의 발언 (24초 끝 → 6초 뒤라 이어 말함)
        // 화자가 없는 문장은 세지 않는다
        d.utterances = vec![u(0, 0, 0), u(1, 5000, 0), u(2, 20000, 1), u(3, 30000, 2), u(4, 40000, 0)];
        d.utterances.push(Utterance { id: 5, start_ms: 50000, end_ms: 60000, speaker: None, text: "?".into(), edited: false });
        d.speaker_map.insert(2, 1);
        d.speakers.insert(1, "이 | 개발".into());
        let s = d.speaker_stats();
        assert_eq!(
            s,
            vec![
                SpeakerStat { speaker: 0, ms: 12000, turns: 2, longest_ms: 9000, longest_at: 0 },
                SpeakerStat { speaker: 1, ms: 8000, turns: 1, longest_ms: 14000, longest_at: 20000 },
            ]
        );
        // Markdown 회의록: 녹취록 앞에 표 (이름의 | 는 표가 깨지지 않게)
        let md = d.to_markdown();
        assert!(md.contains(
            "## 발언 통계\n\n| 화자 | 말한 시간 | 비율 | 발언 수 | 가장 긴 발언 |\n|---|---:|---:|---:|---|\n\
             | 화자 1 | 12초 | 60% | 2번 | 9초 (`00:00`부터) |\n\
             | 이 \\| 개발 | 8초 | 40% | 1번 | 14초 (`00:20`부터) |\n\n## 녹취록"
        ));
        // 화자가 하나뿐이면 표를 넣지 않는다
        d.utterances.retain(|x| x.speaker == Some(0));
        assert!(!d.to_markdown().contains("발언 통계"));
        assert_eq!(fmt_dur(500), "1초");
        assert_eq!(fmt_dur(192_000), "3분 12초");
        assert_eq!(fmt_dur(180_000), "3분");
        assert_eq!(fmt_dur(3_900_000), "1시간 5분");
        assert_eq!(fmt_dur(7_200_000), "2시간");
    }

    #[test]
    fn starred_sentences_are_marked_for_the_summary_and_export() {
        let mut d = SessionDoc::new("로컬".into());
        // 0 · 1 은 같은 화자라 한 문단, 2 는 다른 문단
        d.utterances = vec![u(0, 0, 0), u(1, 5000, 0), u(2, 30000, 1)];
        // ⭐ 만 · ⭐ + 글 · 이모지 변형(⭐️) · 보통 코멘트 · 글 중간의 ⭐ 는 표시가 아니다
        d.notes = "[00:06] ⭐\n[00:31] ⭐️ 가격 다시 확인\n[00:00] 보통 코멘트\n[00:32] 이건 ⭐ 아님".into();
        assert_eq!(star_note("⭐"), Some(""));
        assert_eq!(star_note("⭐️ 가격"), Some("가격"));
        assert_eq!(star_note("이건 ⭐"), None);
        assert_eq!(d.starred_ids(), HashSet::from([1, 2]));
        // 요약에는 표시한 문장 앞에만 ⭐ (메모 글은 보내지 않는다)
        assert_eq!(
            d.to_ai_text(true),
            "[00:00] 화자 1: 문장 0 ⭐ 문장 1\n[00:30] 화자 2: ⭐ 문장 2\n"
        );
        assert!(!d.to_ai_text(true).contains("가격"));
        // 회의에 묻기에는 ⭐ 를 보내지 않는다
        assert_eq!(d.to_ai_text(false), d.to_text());
        // 내보내기 · 텍스트 복사는 그대로
        assert!(!d.to_text().contains('⭐'));
        // Markdown 회의록: 문장 아래에 ⭐ 로 (글이 없으면 "중요 표시")
        let md = d.to_markdown();
        assert!(md.contains("> ⭐ `00:06` 중요 표시"));
        assert!(md.contains("> ⭐ `00:31` 가격 다시 확인"));
        assert!(md.contains("> 💬 `00:00` 보통 코멘트"));
        // 표시가 없으면 to_text 와 같다
        d.notes = "[00:06] 보통".into();
        assert_eq!(d.to_ai_text(true), d.to_text());
    }

    /// 한 사람이 길게 이어 말한 문단은 AI 에 보내는 녹취록에서 문단 중간에도 [시각] 이 붙는다 —
    /// 요약 · 묻기의 근거 시각이 문단 첫 시각(실제 문장보다 수십 초 앞)으로 가지 않게
    #[test]
    fn long_paragraphs_carry_times_inside_for_the_ai() {
        let mut d = SessionDoc::new("로컬".into());
        // 화자 1 이 0~40초 쉬지 않고(앞 문장 끝에서 15초 안) 이어 말한다 → 한 문단. 4 는 빈 문장, 6 은 ⭐
        d.utterances = vec![
            u(0, 0, 0),
            u(1, 3_000, 0),
            u(2, 9_900, 0),   // 첫 시각에서 9.9초 — 아직
            u(3, 12_500, 0),  // 12.5초 → [00:12]
            u(4, 23_000, 0),  // 빈 문장에는 붙이지 않는다
            u(5, 24_000, 0),  // 앞 시각(12.5초)에서 11.5초 → [00:24]
            u(6, 30_000, 0),  // 6초 — 아직
            u(7, 34_500, 0),  // 10.5초 → [00:34]
            u(8, 60_000, 1),  // 다른 화자 — 새 문단
            u(9, 65_000, 0),
        ];
        d.utterances[4].text = " ".into();
        d.notes = "[00:30] ⭐".into();
        assert_eq!(d.starred_ids(), HashSet::from([6]));
        assert_eq!(
            d.to_ai_text(true),
            "[00:00] 화자 1: 문장 0 문장 1 문장 2 [00:12] 문장 3   [00:24] 문장 5 ⭐ 문장 6 [00:34] 문장 7\n\
             [01:00] 화자 2: 문장 8\n\
             [01:05] 화자 1: 문장 9\n"
        );
        assert_eq!(
            d.to_ai_text(false),
            "[00:00] 화자 1: 문장 0 문장 1 문장 2 [00:12] 문장 3   [00:24] 문장 5 문장 6 [00:34] 문장 7\n\
             [01:00] 화자 2: 문장 8\n\
             [01:05] 화자 1: 문장 9\n"
        );
        // 내보내기 · 텍스트 복사는 문단 첫 시각만 그대로
        assert_eq!(
            d.to_text(),
            "[00:00] 화자 1: 문장 0 문장 1 문장 2 문장 3   문장 5 문장 6 문장 7\n[01:00] 화자 2: 문장 8\n[01:05] 화자 1: 문장 9\n"
        );
        // 문단 중간의 시각은 그 문장이 시작한 초 — 화면(app.js anchorOf)과 같은 규칙으로 찾으면 그 문장이 나온다
        // (메모 코멘트를 문장에 붙이는 anchored_comments 가 같은 규칙)
        for (at, id) in [(12_000, 3), (24_000, 5), (34_000, 7)] {
            d.notes = format!("[{}] 확인", fmt_time(at));
            assert_eq!(d.anchored_comments()[0].1, Some(id), "{}", fmt_time(at));
        }
    }

    #[test]
    fn a_new_comment_goes_into_the_memo_in_time_order() {
        // 메모가 비었으면 그대로 · 끝 줄바꿈은 끝에 둔다
        assert_eq!(insert_note_comment("", 7000, "결제"), "[00:07] 결제");
        assert_eq!(insert_note_comment("자유 메모\n", 7000, "결제"), "자유 메모\n[00:07] 결제\n");
        let notes = "자유 메모\n[00:10] 둘째\n이어짐\n\n[00:30] 넷째\n- 목록";
        // 같거나 이른 코멘트 중 마지막 것 뒤 (그 코멘트의 이어진 줄 뒤)
        assert_eq!(
            insert_note_comment(notes, 20_000, "셋째\n\n여러 줄"),
            "자유 메모\n[00:10] 둘째\n이어짐\n[00:20] 셋째\n여러 줄\n\n[00:30] 넷째\n- 목록"
        );
        // 가장 이르면 첫 코멘트 바로 앞 · 가장 늦으면 마지막 코멘트 뒤
        assert_eq!(insert_note_comment(notes, 1000, "첫째"), "자유 메모\n[00:01] 첫째\n[00:10] 둘째\n이어짐\n\n[00:30] 넷째\n- 목록");
        assert_eq!(insert_note_comment(notes, 40_000, "다섯째"), format!("{notes}\n[00:40] 다섯째"));
        // 넣은 코멘트는 다시 읽어도 같은 글
        let back = note_comments(&insert_note_comment(notes, 20_000, "셋째\n여러 줄"));
        assert_eq!(back[1].text, "셋째\n여러 줄");
        // 빈 글은 넣지 않는다
        assert_eq!(insert_note_comment(notes, 20_000, " \n "), notes);
    }

    #[test]
    fn old_sentence_comments_move_into_the_memo() {
        let old = r#"{"version":1,"id":"2026-11-01_090000","title":"t","notes":"[00:07] 메모에 적은 것\n\n- 자유 메모",
            "utterances":[{"id":0,"startMs":1000,"endMs":5000,"speaker":0,"text":"a"},{"id":1,"startMs":65000,"endMs":70000,"speaker":1,"text":"b"}],
            "comments":{"1":"늦은 코멘트","0":"이른 코멘트","9":"지운 문장","2":"  "}}"#;
        let dir = std::env::temp_dir().join(format!("bd-fold-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("2026-11-01_090000.json"), old).unwrap();
        let mut store = SessionStore::new(dir.clone());
        let d = store.load("2026-11-01_090000").unwrap();
        assert!(d.comments.is_empty());
        assert_eq!(d.notes, "[00:01] 이른 코멘트\n[00:07] 메모에 적은 것\n[01:05] 늦은 코멘트\n\n- 자유 메모");
        let at: Vec<Option<u64>> = d.anchored_comments().into_iter().map(|x| x.1).collect();
        assert_eq!(at, vec![Some(0), Some(0), Some(1)]);
        // 저장하면 파일에서도 코멘트 칸이 사라진다
        store.save_doc(d).unwrap();
        let json = std::fs::read_to_string(dir.join("2026-11-01_090000.json")).unwrap();
        assert!(!json.contains("\"comments\""));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn notes_keep_a_meeting_that_has_no_recognized_speech() {
        let dir = std::env::temp_dir().join(format!("bd-notes-only-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut store = SessionStore::new(dir.clone());
        let mut d = SessionDoc::new("로컬".into());
        d.id = "2026-11-16_110000".into();
        let mut screen = d.clone();
        store.begin(d);
        // 받아 적힌 문장이 하나도 없는 녹음은 남기지 않지만
        store.flush().unwrap();
        assert!(store.load("2026-11-16_110000").is_ok()); // 녹음 중에는 메모리에서 읽힘
        assert!(!dir.join("2026-11-16_110000.json").exists());
        // 메모를 쓰면 문장이 없어도 저장된다
        screen.notes = "인식이 안 돼서 손으로 적음".into();
        store.save_doc(screen).unwrap();
        assert!(dir.join("2026-11-16_110000.json").exists());
        store.current = None;
        assert_eq!(store.load("2026-11-16_110000").unwrap().notes, "인식이 안 돼서 손으로 적음");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn old_records_without_notes_still_load_and_stay_clean() {
        let old = r#"{"version":1,"id":"2026-11-01_090000","title":"t","utterances":[{"id":0,"startMs":0,"endMs":10,"speaker":0,"text":"a"}]}"#;
        let d: SessionDoc = serde_json::from_str(old).unwrap();
        assert!(d.notes.is_empty() && d.comments.is_empty() && !d.summary_edited);
        // 비어 있으면 파일에 쓰지 않는다 (예전 버전이 읽어도 그대로)
        let json = serde_json::to_string(&d).unwrap();
        assert!(!json.contains("notes") && !json.contains("comments") && !json.contains("summaryEdited"));
    }
}
