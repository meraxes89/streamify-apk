//! Coherent YouTube client identity, persona registry, and per-attempt `Session`.
//!
//! Coherence invariant: every player request is constructed from a single
//! `Session` so `context.client.{clientName,clientVersion,visitorData}` cannot
//! diverge from `x-youtube-client-*`, `x-goog-visitor-id`, or `User-Agent`.

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use yt_transport::TransportProfile;

#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub struct VisitorData(pub String);

impl VisitorData {
    pub fn new(raw: impl Into<String>) -> Result<Self, String> {
        let s = raw.into();
        if s.trim().is_empty() {
            return Err("visitorData cannot be empty".to_string());
        }
        Ok(Self(s))
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

/// Persisted identity warmth state governing hedging concurrency.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum Warmth {
    /// No persisted visitorData or prior proof: sequential, single persona, no hedge.
    Cold,
    /// Valid persona-scoped visitorData acquired: hedge up to 2 personas @ 300ms.
    Provisioned,
    /// Persona has recent live successes: full ladder hedge @ 150ms.
    Proven,
    /// Persona hit bot-check / starvation: quarantined from fast-lane hedging.
    Flagged,
}

impl Warmth {
    pub fn as_str(self) -> &'static str {
        match self {
            Warmth::Cold => "cold",
            Warmth::Provisioned => "provisioned",
            Warmth::Proven => "proven",
            Warmth::Flagged => "flagged",
        }
    }

    /// Returns `(max_in_flight, hedge_delay_ms)`.
    /// `None` delay means sequential execution (no speculative hedge).
    pub fn concurrency_policy(self) -> (usize, Option<u64>) {
        match self {
            Warmth::Cold => (1, None),
            Warmth::Provisioned => (2, Some(300)),
            Warmth::Proven => (usize::MAX, Some(150)),
            Warmth::Flagged => (0, None),
        }
    }
}

/// First-class, persona-scoped identity aggregate.
/// Non-constructible without a non-empty `VisitorData`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Identity {
    pub persona: PersonaId,
    pub visitor_data: VisitorData,
    pub warmth: Warmth,
}

impl Identity {
    pub fn new(
        persona: PersonaId,
        visitor_data: VisitorData,
        warmth: Warmth,
    ) -> Result<Self, String> {
        if visitor_data.as_str().trim().is_empty() {
            return Err("Identity requires non-empty visitorData".to_string());
        }
        Ok(Self {
            persona,
            visitor_data,
            warmth,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum PersonaId {
    VisionOs,
    Android,
    Ios,
    AndroidVr,
    WebRemix,
    Custom(String),
}

impl PersonaId {
    pub fn as_str(&self) -> &str {
        match self {
            PersonaId::VisionOs => "VISIONOS",
            PersonaId::Android => "ANDROID",
            PersonaId::Ios => "IOS",
            PersonaId::AndroidVr => "ANDROID_VR",
            PersonaId::WebRemix => "WEB_REMIX",
            PersonaId::Custom(s) => s.as_str(),
        }
    }

    pub fn from_name(name: &str) -> Self {
        match name {
            "VISIONOS" => PersonaId::VisionOs,
            "ANDROID" => PersonaId::Android,
            "IOS" => PersonaId::Ios,
            "ANDROID_VR" => PersonaId::AndroidVr,
            "WEB_REMIX" => PersonaId::WebRemix,
            other => PersonaId::Custom(other.to_string()),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PersonaSpec {
    pub name: String,
    pub number: String,
    pub version: String,
    pub ua: String,
    pub extra: Value,
    pub plane: String,
}

impl PersonaSpec {
    pub fn id(&self) -> PersonaId {
        PersonaId::from_name(&self.name)
    }

    pub fn client_number_i32(&self) -> i32 {
        self.number.parse::<i32>().unwrap_or(1)
    }
}

/// Default fast-plane ladder with `VISIONOS` promoted first (empirically
/// succeeds on protected tracks without BotGuard).
pub fn default_fast_ladder() -> Vec<PersonaSpec> {
    vec![
        PersonaSpec {
            name: "VISIONOS".into(),
            number: "101".into(),
            version: "1.02".into(),
            ua: "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15".into(),
            extra: json!({
                "deviceMake": "Apple",
                "deviceModel": "RealityDevice17,1",
                "osName": "visionOS",
                "osVersion": "26.5.23O471"
            }),
            plane: "fast".into(),
        },
        PersonaSpec {
            name: "ANDROID".into(),
            number: "3".into(),
            version: "21.26.364".into(),
            ua: "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip".into(),
            extra: json!({
                "androidSdkVersion": 30,
                "osName": "Android",
                "osVersion": "11"
            }),
            plane: "fast".into(),
        },
        PersonaSpec {
            name: "IOS".into(),
            number: "5".into(),
            version: "21.26.4".into(),
            ua: "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)".into(),
            extra: json!({
                "deviceMake": "Apple",
                "deviceModel": "iPhone16,2",
                "osName": "iPhone",
                "osVersion": "18.3.2.22D82"
            }),
            plane: "fast".into(),
        },
        PersonaSpec {
            name: "ANDROID_VR".into(),
            number: "28".into(),
            version: "1.65.10".into(),
            ua: "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip".into(),
            extra: json!({
                "deviceMake": "Oculus",
                "deviceModel": "Quest 2",
                "osName": "Android",
                "osVersion": "12L"
            }),
            plane: "fast".into(),
        },
    ]
}

/// Return the canonical `User-Agent` for a named persona, or a desktop
/// browser fallback if unknown.
pub fn ua_for_client(client_name: &str) -> &'static str {
    match client_name {
        "VISIONOS" => "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
        "ANDROID" => "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip",
        "IOS" => "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        "ANDROID_VR" => "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        "WEB_REMIX" => "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:134.0) Gecko/20100101 Firefox/134.0",
        _ => "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36",
    }
}

/// Coherent per-attempt identity session.
///
/// One `Session` per resolution attempt; never mutated or reused across personas.
#[derive(Debug, Clone)]
pub struct Session {
    pub persona: PersonaSpec,
    pub visitor_data: Option<VisitorData>,
    pub transport: TransportProfile,
    pub gl: &'static str,
    pub hl: &'static str,
}

impl Session {
    pub fn new(
        persona: PersonaSpec,
        visitor_data: Option<VisitorData>,
        transport: TransportProfile,
    ) -> Self {
        Self {
            persona,
            visitor_data,
            transport,
            gl: "IN",
            hl: "en",
        }
    }

    /// Assert that an outgoing request's body & headers match this `Session`.
    #[allow(clippy::too_many_arguments)]
    pub fn check_coherence(
        &self,
        body_client_name: &str,
        body_client_version: &str,
        header_client_number: &str,
        header_client_version: &str,
        header_ua: &str,
        body_visitor: Option<&str>,
        header_visitor: Option<&str>,
    ) -> Result<(), String> {
        if body_client_name != self.persona.name {
            return Err(format!(
                "incoherent clientName: body={} session={}",
                body_client_name, self.persona.name
            ));
        }
        if body_client_version != self.persona.version
            || header_client_version != self.persona.version
        {
            return Err(format!(
                "incoherent clientVersion: body={} hdr={} session={}",
                body_client_version, header_client_version, self.persona.version
            ));
        }
        if header_client_number != self.persona.number {
            return Err(format!(
                "incoherent x-youtube-client-name: hdr={} session={}",
                header_client_number, self.persona.number
            ));
        }
        if header_ua != self.persona.ua {
            return Err("incoherent User-Agent vs persona spec".to_string());
        }
        let expected_vd = self.visitor_data.as_ref().map(|v| v.as_str());
        if body_visitor != expected_vd || header_visitor != expected_vd {
            return Err("incoherent visitorData between body, header, and session".to_string());
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn visionos_is_first_in_default_ladder() {
        let ladder = default_fast_ladder();
        assert_eq!(ladder[0].name, "VISIONOS");
        assert_eq!(ladder.len(), 4);
    }

    #[test]
    fn session_coherence_detects_mismatch() {
        let persona = default_fast_ladder().into_iter().next().unwrap();
        let sess = Session::new(
            persona.clone(),
            Some(VisitorData("Cgtest123".into())),
            TransportProfile::undici_parity(),
        );
        assert!(sess
            .check_coherence(
                &persona.name,
                &persona.version,
                &persona.number,
                &persona.version,
                &persona.ua,
                Some("Cgtest123"),
                Some("Cgtest123"),
            )
            .is_ok());

        assert!(sess
            .check_coherence(
                "ANDROID",
                &persona.version,
                &persona.number,
                &persona.version,
                &persona.ua,
                Some("Cgtest123"),
                Some("Cgtest123"),
            )
            .is_err());
    }
}
