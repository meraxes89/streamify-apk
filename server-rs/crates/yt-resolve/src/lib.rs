//! Orchestrator: hedged fast-lane, `PlayerOutcome` routing, `Range` probe
//! validation, `Terminal` fast-fail, and structured `ResolveTrace`.

use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use futures::stream::{FuturesUnordered, StreamExt};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use yt_identity::{PersonaSpec, Session, VisitorData};
use yt_innertube::{
    classify_player_response, extract_expire_ms, AudioFormat, DirectPlayerData, PlayerOutcome,
    PlayerRequest, SabrPlayerData, TerminalReason,
};
use yt_transport::{
    is_allowed_media_url, OpenedMediaStream, ProbeOutcome, TransportClient, TransportProfile,
};

fn now_epoch_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

#[derive(Debug, Clone)]
pub struct ResolvePolicy {
    pub hedge_delay_ms: u64,
    pub budget_ms: u64,
    pub probe_range: bool,
}

impl Default for ResolvePolicy {
    fn default() -> Self {
        Self {
            hedge_delay_ms: 150,
            budget_ms: 8_000,
            probe_range: true,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AttemptTrace {
    pub persona: String,
    pub transport: String,
    pub http_status: Option<u16>,
    pub outcome_class: String,
    pub probe_ok: Option<bool>,
    pub probe_status: Option<u16>,
    pub detail: Option<String>,
    pub elapsed_ms: u64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct ResolveTrace {
    pub video_id: String,
    pub cache_hit: bool,
    pub warmth: String,
    pub network_calls: u32,
    pub transport_profile: String,
    pub final_outcome: String,
    pub selected_persona: Option<String>,
    pub selected_itag: Option<u64>,
    pub total_ms: u64,
    pub attempts: Vec<AttemptTrace>,
}

fn push_attempt(trace: &mut ResolveTrace, attempt: AttemptTrace) {
    trace.network_calls += 1 + u32::from(attempt.probe_status.is_some());
    trace.attempts.push(attempt);
}

/// Cloneable, single-consumer wrapper around a live `OpenedMediaStream`
/// so the validation response and the first serve stream share one HTTP GET.
#[derive(Clone)]
pub struct SharedOpenedStream(pub Arc<std::sync::Mutex<Option<OpenedMediaStream>>>);

impl SharedOpenedStream {
    pub fn new(stream: OpenedMediaStream) -> Self {
        Self(Arc::new(std::sync::Mutex::new(Some(stream))))
    }

    pub fn take(&self) -> Option<OpenedMediaStream> {
        self.0.lock().unwrap_or_else(|e| e.into_inner()).take()
    }
}

impl std::fmt::Debug for SharedOpenedStream {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let has_stream = self
            .0
            .lock()
            .map(|g| g.is_some())
            .unwrap_or(false);
        f.debug_tuple("SharedOpenedStream").field(&has_stream).finish()
    }
}

#[derive(Debug, Clone)]
#[allow(clippy::large_enum_variant)]
pub enum ResolvedLaneOutput {
    Direct {
        data: DirectPlayerData,
        probe: Option<ProbeOutcome>,
        opened_stream: Option<SharedOpenedStream>,
        expires_at_ms: u64,
        timing_ms: u64,
        trace: ResolveTrace,
    },
    SabrOnly {
        data: SabrPlayerData,
        timing_ms: u64,
        trace: ResolveTrace,
    },
    SabrStarved {
        data: SabrPlayerData,
        timing_ms: u64,
        trace: ResolveTrace,
    },
    Cipher {
        formats: Vec<AudioFormat>,
        persona: String,
        title: String,
        artist: String,
        duration_ms: Option<i64>,
        server_abr_streaming_url: Option<String>,
        video_playback_ustreamer_config: Option<String>,
        timing_ms: u64,
        trace: ResolveTrace,
    },
}

#[derive(Debug, Clone)]
pub enum TypedResolveError {
    Terminal {
        reason: TerminalReason,
        message: String,
        trace: ResolveTrace,
    },
    BotBlocked {
        message: String,
        trace: ResolveTrace,
    },
    BudgetExceeded {
        trace: ResolveTrace,
    },
    NoPlayableStream {
        message: String,
        trace: ResolveTrace,
    },
}

impl TypedResolveError {
    pub fn message(&self) -> String {
        match self {
            TypedResolveError::Terminal { message, .. } => message.clone(),
            TypedResolveError::BotBlocked { message, .. } => message.clone(),
            TypedResolveError::BudgetExceeded { .. } => "Resolve budget exceeded".to_string(),
            TypedResolveError::NoPlayableStream { message, .. } => message.clone(),
        }
    }

    pub fn trace(&self) -> &ResolveTrace {
        match self {
            TypedResolveError::Terminal { trace, .. }
            | TypedResolveError::BotBlocked { trace, .. }
            | TypedResolveError::BudgetExceeded { trace }
            | TypedResolveError::NoPlayableStream { trace, .. } => trace,
        }
    }

    pub fn is_terminal(&self) -> bool {
        matches!(self, TypedResolveError::Terminal { .. })
    }
}

enum SingleAttemptResult {
    Direct {
        data: DirectPlayerData,
        probe: Option<ProbeOutcome>,
        opened_stream: Option<SharedOpenedStream>,
        expires_at_ms: u64,
        visitor_data: Option<String>,
        attempt: AttemptTrace,
    },
    SabrOnly {
        data: SabrPlayerData,
        visitor_data: Option<String>,
        attempt: AttemptTrace,
    },
    SabrStarved {
        data: SabrPlayerData,
        visitor_data: Option<String>,
        attempt: AttemptTrace,
    },
    Cipher {
        data: yt_innertube::CipherPlayerData,
        visitor_data: Option<String>,
        attempt: AttemptTrace,
    },
    BotCheck {
        visitor_data: Option<String>,
        attempt: AttemptTrace,
    },
    Terminal {
        reason: TerminalReason,
        message: String,
        attempt: AttemptTrace,
    },
    HttpError {
        #[allow(dead_code)]
        status: u16,
        message: String,
        attempt: AttemptTrace,
    },
}

/// Hedged fast-lane resolver using `undici_parity` (HTTP/1.1) for player calls
/// and `media_fast` for `Range: bytes=0-65535` probe validation.
pub struct FastLaneResolver {
    player_transport: Arc<TransportClient>,
    media_transport: Arc<TransportClient>,
    policy: ResolvePolicy,
}

impl FastLaneResolver {
    pub fn new(policy: ResolvePolicy) -> Result<Self, String> {
        let player_transport =
            Arc::new(TransportClient::new(TransportProfile::undici_parity())?);
        let media_transport = Arc::new(TransportClient::new(TransportProfile::media_fast())?);
        Ok(Self {
            player_transport,
            media_transport,
            policy,
        })
    }

    pub fn media_transport(&self) -> Arc<TransportClient> {
        self.media_transport.clone()
    }

    /// Acquire a fresh persona-scoped `visitorData` via Route 3 (watch-page HTML)
    /// or Route 4 (`/youtubei/v1/visitor_id`), bounded at ~800ms.
    pub async fn acquire_visitor_data(&self, spec: &PersonaSpec) -> Option<String> {
        if let Ok((status, html)) = self
            .player_transport
            .get_text(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                &[("User-Agent", &spec.ua)],
                Duration::from_millis(800),
            )
            .await
        {
            if (200..400).contains(&status) {
                if let Some(vd) = extract_visitor_from_html(&html) {
                    return Some(vd);
                }
            }
        }

        let client_ctx = serde_json::json!({
            "clientName": spec.name,
            "clientVersion": spec.version,
            "gl": "IN",
            "hl": "en",
            "userAgent": spec.ua,
        });
        let body = serde_json::to_vec(&serde_json::json!({
            "context": { "client": client_ctx }
        }))
        .ok()?;
        let headers = [
            ("Content-Type", "application/json"),
            ("User-Agent", spec.ua.as_str()),
            ("x-youtube-client-name", spec.number.as_str()),
            ("x-youtube-client-version", spec.version.as_str()),
        ];
        if let Ok((status, text)) = tokio::time::timeout(
            Duration::from_millis(800),
            self.player_transport.post_json(
                "https://youtubei.googleapis.com/youtubei/v1/visitor_id?prettyPrint=false",
                &headers,
                body,
            ),
        )
        .await
        .ok()?
        {
            if (200..300).contains(&status) {
                if let Ok(v) = serde_json::from_str::<Value>(&text) {
                    if let Some(vd) = v
                        .pointer("/responseContext/visitorData")
                        .and_then(|x| x.as_str())
                        .filter(|s| !s.is_empty())
                    {
                        return Some(vd.to_string());
                    }
                }
            }
        }
        None
    }

    #[allow(clippy::result_large_err)]
    pub async fn resolve_fast_lane<F>(
        &self,
        video_id: &str,
        personas: Vec<PersonaSpec>,
        visitor_data: Option<String>,
        on_visitor: F,
    ) -> Result<ResolvedLaneOutput, TypedResolveError>
    where
        F: Fn(&str) + Send + Sync,
    {
        let warmth = if visitor_data.as_deref().is_some_and(|v| !v.is_empty()) {
            yt_identity::Warmth::Proven
        } else {
            yt_identity::Warmth::Cold
        };
        self.resolve_fast_lane_with_warmth(video_id, personas, visitor_data, warmth, on_visitor)
            .await
    }

    #[allow(clippy::result_large_err)]
    pub async fn resolve_fast_lane_with_warmth<F>(
        &self,
        video_id: &str,
        personas: Vec<PersonaSpec>,
        visitor_data: Option<String>,
        warmth: yt_identity::Warmth,
        on_visitor: F,
    ) -> Result<ResolvedLaneOutput, TypedResolveError>
    where
        F: Fn(&str) + Send + Sync,
    {
        let start = Instant::now();
        let budget = Duration::from_millis(self.policy.budget_ms);
        let (max_in_flight, hedge_delay_ms) = warmth.concurrency_policy();

        let mut trace = ResolveTrace {
            video_id: video_id.to_string(),
            cache_hit: false,
            warmth: warmth.as_str().to_string(),
            network_calls: 0,
            transport_profile: self.player_transport.profile().name.to_string(),
            ..Default::default()
        };

        if personas.is_empty() || max_in_flight == 0 {
            trace.final_outcome = if max_in_flight == 0 {
                "flagged_quarantined".to_string()
            } else {
                "no_personas".to_string()
            };
            return Err(TypedResolveError::BotBlocked {
                message: "No unflagged fast personas available".to_string(),
                trace,
            });
        }

        let mut sabr_candidate: Option<(SabrPlayerData, u64)> = None;
        let mut sabr_starved_candidate: Option<(SabrPlayerData, u64)> = None;
        let mut cipher_candidate: Option<(yt_innertube::CipherPlayerData, u64)> = None;
        let mut last_bot_msg: Option<String> = None;

        // Warmth-gated hedging: Cold runs sequentially; Provisioned caps at 2 @ 300ms;
        // Proven runs the full ladder @ 150ms.
        let mut idx = 1usize;
        let mut in_flight = FuturesUnordered::new();

        let launch = |spec: PersonaSpec, vd: Option<String>| {
            let pt = self.player_transport.clone();
            let mt = self.media_transport.clone();
            let vid = video_id.to_string();
            let probe = self.policy.probe_range;
            async move { run_single_attempt(pt, mt, spec, vid, vd, probe).await }
        };

        in_flight.push(launch(personas[0].clone(), visitor_data.clone()));

        loop {
            let elapsed = start.elapsed();
            if elapsed >= budget {
                trace.total_ms = elapsed.as_millis() as u64;
                trace.final_outcome = "budget_exceeded".to_string();
                return Err(TypedResolveError::BudgetExceeded { trace });
            }
            let remaining = budget - elapsed;

            let can_hedge = idx < personas.len()
                && in_flight.len() < max_in_flight
                && hedge_delay_ms.is_some();

            let next_res = if can_hedge {
                let wait_dur = Duration::from_millis(hedge_delay_ms.unwrap()).min(remaining);
                match tokio::time::timeout(wait_dur, in_flight.next()).await {
                    Ok(Some(res)) => Some(res),
                    Ok(None) => None,
                    Err(_) => {
                        in_flight.push(launch(personas[idx].clone(), visitor_data.clone()));
                        idx += 1;
                        continue;
                    }
                }
            } else {
                match tokio::time::timeout(remaining, in_flight.next()).await {
                    Ok(res) => res,
                    Err(_) => {
                        trace.total_ms = start.elapsed().as_millis() as u64;
                        trace.final_outcome = "budget_exceeded".to_string();
                        return Err(TypedResolveError::BudgetExceeded { trace });
                    }
                }
            };

            let Some(res) = next_res else {
                if idx < personas.len() {
                    in_flight.push(launch(personas[idx].clone(), visitor_data.clone()));
                    idx += 1;
                    continue;
                }
                break;
            };

            match res {
                SingleAttemptResult::Direct {
                    data,
                    probe,
                    opened_stream,
                    expires_at_ms,
                    visitor_data: new_vd,
                    attempt,
                } => {
                    if let Some(vd) = new_vd {
                        on_visitor(&vd);
                    }
                    let timing_ms = start.elapsed().as_millis() as u64;
                    trace.selected_persona = Some(data.persona.clone());
                    trace.selected_itag = Some(data.selected.itag);
                    trace.final_outcome = "direct".to_string();
                    trace.total_ms = timing_ms;
                    push_attempt(&mut trace, attempt);
                    return Ok(ResolvedLaneOutput::Direct {
                        data,
                        probe,
                        opened_stream,
                        expires_at_ms,
                        timing_ms,
                        trace,
                    });
                }
                SingleAttemptResult::Terminal {
                    reason,
                    message,
                    attempt,
                } => {
                    let timing_ms = start.elapsed().as_millis() as u64;
                    trace.final_outcome = format!("terminal:{}", reason.as_str());
                    trace.total_ms = timing_ms;
                    push_attempt(&mut trace, attempt);
                    return Err(TypedResolveError::Terminal {
                        reason,
                        message,
                        trace,
                    });
                }
                SingleAttemptResult::SabrOnly {
                    data,
                    visitor_data: new_vd,
                    attempt,
                } => {
                    if let Some(vd) = new_vd {
                        on_visitor(&vd);
                    }
                    let t = attempt.elapsed_ms;
                    push_attempt(&mut trace, attempt);
                    if sabr_candidate.is_none() {
                        sabr_candidate = Some((data, t));
                    }
                }
                SingleAttemptResult::SabrStarved {
                    data,
                    visitor_data: new_vd,
                    attempt,
                } => {
                    if let Some(vd) = new_vd {
                        on_visitor(&vd);
                    }
                    let t = attempt.elapsed_ms;
                    push_attempt(&mut trace, attempt);
                    if sabr_starved_candidate.is_none() {
                        sabr_starved_candidate = Some((data, t));
                    }
                }
                SingleAttemptResult::Cipher {
                    data,
                    visitor_data: new_vd,
                    attempt,
                } => {
                    if let Some(vd) = new_vd {
                        on_visitor(&vd);
                    }
                    let t = attempt.elapsed_ms;
                    push_attempt(&mut trace, attempt);
                    if cipher_candidate.is_none() {
                        cipher_candidate = Some((data, t));
                    }
                }
                SingleAttemptResult::BotCheck {
                    visitor_data: new_vd,
                    attempt,
                } => {
                    if let Some(vd) = new_vd {
                        on_visitor(&vd);
                    }
                    last_bot_msg = attempt.detail.clone();
                    push_attempt(&mut trace, attempt);
                }
                SingleAttemptResult::HttpError {
                    message, attempt, ..
                } => {
                    last_bot_msg = Some(message);
                    push_attempt(&mut trace, attempt);
                }
            }
        }

        let timing_ms = start.elapsed().as_millis() as u64;
        if let Some((data, _)) = cipher_candidate {
            trace.selected_persona = Some(data.persona.clone());
            trace.selected_itag = Some(data.selected.itag);
            trace.final_outcome = "cipher".to_string();
            trace.total_ms = timing_ms;
            return Ok(ResolvedLaneOutput::Cipher {
                formats: data.all_audio,
                persona: data.persona,
                title: data.meta.title,
                artist: data.meta.artist,
                duration_ms: data.meta.duration_ms,
                server_abr_streaming_url: data.server_abr_streaming_url,
                video_playback_ustreamer_config: data.video_playback_ustreamer_config,
                timing_ms,
                trace,
            });
        }

        if let Some((data, _)) = sabr_candidate {
            trace.selected_persona = Some(data.persona.clone());
            trace.final_outcome = "sabr_only".to_string();
            trace.total_ms = timing_ms;
            return Ok(ResolvedLaneOutput::SabrOnly {
                data,
                timing_ms,
                trace,
            });
        }

        if let Some((data, _)) = sabr_starved_candidate {
            trace.selected_persona = Some(data.persona.clone());
            trace.final_outcome = "sabr_starved".to_string();
            trace.total_ms = timing_ms;
            return Ok(ResolvedLaneOutput::SabrStarved {
                data,
                timing_ms,
                trace,
            });
        }

        trace.total_ms = timing_ms;
        trace.final_outcome = "bot_blocked".to_string();
        Err(TypedResolveError::BotBlocked {
            message: last_bot_msg
                .unwrap_or_else(|| format!("No playable stream found for {video_id}")),
            trace,
        })
    }
}

async fn run_single_attempt(
    player_transport: Arc<TransportClient>,
    media_transport: Arc<TransportClient>,
    spec: PersonaSpec,
    video_id: String,
    visitor_data: Option<String>,
    probe_range: bool,
) -> SingleAttemptResult {
    let t0 = Instant::now();
    let persona_name = spec.name.clone();
    let transport_name = player_transport.profile().name.to_string();
    let session = Session::new(
        spec,
        visitor_data.map(VisitorData),
        player_transport.profile().clone(),
    );

    let mut built = match PlayerRequest::build(&session, &video_id, None) {
        Ok(b) => b,
        Err(e) => {
            return SingleAttemptResult::HttpError {
                status: 0,
                message: e.clone(),
                attempt: AttemptTrace {
                    persona: persona_name,
                    transport: transport_name,
                    http_status: None,
                    outcome_class: "build_error".into(),
                    probe_ok: None,
                    probe_status: None,
                    detail: Some(e),
                    elapsed_ms: t0.elapsed().as_millis() as u64,
                },
            };
        }
    };

    let body_bytes = std::mem::take(&mut built.body_bytes);
    let (status, text) = match player_transport
        .post_json(built.url, &built.header_pairs(), body_bytes)
        .await
    {
        Ok(r) => r,
        Err(e) => {
            return SingleAttemptResult::HttpError {
                status: 500,
                message: e.clone(),
                attempt: AttemptTrace {
                    persona: persona_name,
                    transport: transport_name,
                    http_status: None,
                    outcome_class: "network_error".into(),
                    probe_ok: None,
                    probe_status: None,
                    detail: Some(e),
                    elapsed_ms: t0.elapsed().as_millis() as u64,
                },
            };
        }
    };

    if !(200..300).contains(&status) {
        let msg = format!("upstream player HTTP {status}");
        return SingleAttemptResult::HttpError {
            status,
            message: msg.clone(),
            attempt: AttemptTrace {
                persona: persona_name,
                transport: transport_name,
                http_status: Some(status),
                outcome_class: "http_error".into(),
                probe_ok: None,
                probe_status: None,
                detail: Some(msg),
                elapsed_ms: t0.elapsed().as_millis() as u64,
            },
        };
    }

    let raw: Value = match serde_json::from_str(&text) {
        Ok(v) => v,
        Err(e) => {
            let msg = format!("player JSON parse error: {e}");
            return SingleAttemptResult::HttpError {
                status: 502,
                message: msg.clone(),
                attempt: AttemptTrace {
                    persona: persona_name,
                    transport: transport_name,
                    http_status: Some(status),
                    outcome_class: "json_error".into(),
                    probe_ok: None,
                    probe_status: None,
                    detail: Some(msg),
                    elapsed_ms: t0.elapsed().as_millis() as u64,
                },
            };
        }
    };

    match classify_player_response(&raw, &persona_name) {
        PlayerOutcome::Direct(mut data) => {
            let vd = data.meta.visitor_data.clone();
            let target_url = data.selected.url.clone().unwrap_or_default();
            // Never issue the range probe before the CDN host is validated.
            // MediaHandle::from_resolved rejects the URL later, but the probe
            // itself must not be able to reach an arbitrary internal host.
            let (probe, opened_stream) = if probe_range && is_allowed_media_url(&target_url) {
                match media_transport
                    .open_stream(&target_url, Some(&session.persona.ua), 0)
                    .await
                {
                    Ok(opened) => {
                        let first_bytes = opened.first_bytes().map(|b| b.to_vec());
                        let p = ProbeOutcome {
                            status: opened.status,
                            content_type: opened.content_type.clone(),
                            content_length: opened.content_length,
                            bytes_read: first_bytes.as_ref().map(|b| b.len()).unwrap_or(0),
                            initial_bytes: first_bytes,
                            ok: true,
                            reason: None,
                        };
                        if data.selected.content_length.is_none() {
                            data.selected.content_length = p.content_length;
                        }
                        (Some(p), Some(SharedOpenedStream::new(opened)))
                    }
                    Err(p) => {
                        return SingleAttemptResult::BotCheck {
                            visitor_data: vd,
                            attempt: AttemptTrace {
                                persona: persona_name,
                                transport: transport_name,
                                http_status: Some(status),
                                outcome_class: "probe_failed".into(),
                                probe_ok: Some(false),
                                probe_status: Some(p.status),
                                detail: p.reason,
                                elapsed_ms: t0.elapsed().as_millis() as u64,
                            },
                        };
                    }
                }
            } else {
                (None, None)
            };

            let expires_at_ms = extract_expire_ms(&target_url, now_epoch_ms());
            SingleAttemptResult::Direct {
                data,
                probe: probe.clone(),
                opened_stream,
                expires_at_ms,
                visitor_data: vd,
                attempt: AttemptTrace {
                    persona: persona_name,
                    transport: transport_name,
                    http_status: Some(status),
                    outcome_class: "direct".into(),
                    probe_ok: probe.as_ref().map(|p| p.ok),
                    probe_status: probe.as_ref().map(|p| p.status),
                    detail: None,
                    elapsed_ms: t0.elapsed().as_millis() as u64,
                },
            }
        }
        PlayerOutcome::SabrOnly(data) => {
            let vd = data.meta.visitor_data.clone();
            let has_config = !data.video_playback_ustreamer_config.is_empty();
            if has_config {
                SingleAttemptResult::SabrOnly {
                    data,
                    visitor_data: vd,
                    attempt: AttemptTrace {
                        persona: persona_name,
                        transport: transport_name,
                        http_status: Some(status),
                        outcome_class: "sabr_only".into(),
                        probe_ok: None,
                        probe_status: None,
                        detail: None,
                        elapsed_ms: t0.elapsed().as_millis() as u64,
                    },
                }
            } else {
                SingleAttemptResult::SabrStarved {
                    data,
                    visitor_data: vd,
                    attempt: AttemptTrace {
                        persona: persona_name,
                        transport: transport_name,
                        http_status: Some(status),
                        outcome_class: "sabr_starved".into(),
                        probe_ok: None,
                        probe_status: None,
                        detail: Some("empty videoPlaybackUstreamerConfig".to_string()),
                        elapsed_ms: t0.elapsed().as_millis() as u64,
                    },
                }
            }
        }
        PlayerOutcome::Cipher(data) => {
            let vd = data.meta.visitor_data.clone();
            SingleAttemptResult::Cipher {
                data,
                visitor_data: vd,
                attempt: AttemptTrace {
                    persona: persona_name,
                    transport: transport_name,
                    http_status: Some(status),
                    outcome_class: "cipher".into(),
                    probe_ok: None,
                    probe_status: None,
                    detail: None,
                    elapsed_ms: t0.elapsed().as_millis() as u64,
                },
            }
        }
        PlayerOutcome::BotCheck { reason, .. } => SingleAttemptResult::BotCheck {
            visitor_data: None,
            attempt: AttemptTrace {
                persona: persona_name,
                transport: transport_name,
                http_status: Some(status),
                outcome_class: "bot_check".into(),
                probe_ok: None,
                probe_status: None,
                detail: Some(reason),
                elapsed_ms: t0.elapsed().as_millis() as u64,
            },
        },
        PlayerOutcome::Terminal { reason, message } => SingleAttemptResult::Terminal {
            reason: reason.clone(),
            message: message.clone(),
            attempt: AttemptTrace {
                persona: persona_name,
                transport: transport_name,
                http_status: Some(status),
                outcome_class: format!("terminal:{}", reason.as_str()),
                probe_ok: None,
                probe_status: None,
                detail: Some(message),
                elapsed_ms: t0.elapsed().as_millis() as u64,
            },
        },
    }
}

fn extract_visitor_from_html(html: &str) -> Option<String> {
    for needle in ["\"VISITOR_DATA\":\"", "\"visitorData\":\""] {
        if let Some(pos) = html.find(needle) {
            let rest = &html[pos + needle.len()..];
            if let Some(end) = rest.find('"') {
                let val = &rest[..end];
                if !val.is_empty() && val.len() < 256 {
                    return Some(val.to_string());
                }
            }
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn default_policy_matches_phase1_contract() {
        let p = ResolvePolicy::default();
        assert_eq!(p.hedge_delay_ms, 150);
        assert_eq!(p.budget_ms, 8_000);
        assert!(p.probe_range);
    }

    #[test]
    fn extracts_visitor_from_watch_html() {
        let html = r#"<html><script>ytcfg.set({"VISITOR_DATA":"Cgt12345abc"});</script></html>"#;
        assert_eq!(extract_visitor_from_html(html).as_deref(), Some("Cgt12345abc"));
    }
}
