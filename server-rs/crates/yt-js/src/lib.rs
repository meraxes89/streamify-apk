//! Unified JS sandbox (`QuickJsSandbox`) and non-blocking `CapabilityRegistry`.
//!
//! Capabilities are platform-invariant: `attest`, `cipher`, and `js` are
//! backed by QuickJS on both `x86_64` and `aarch64-linux-android` (never
//! `#[cfg]`-compiled away). The QuickJS VM is lazy-spawned on first use so
//! cold startup and idle RSS stay untouched.

use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

use arc_swap::ArcSwap;
use async_trait::async_trait;
use rquickjs::{Context, Runtime};
use serde::{Deserialize, Serialize};
use tokio::sync::{mpsc, oneshot};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "state", content = "reason")]
pub enum Capability {
    Ready,
    Warming,
    Unavailable(String),
}

impl Capability {
    pub fn is_ready(&self) -> bool {
        matches!(self, Capability::Ready)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Capabilities {
    pub js: Capability,
    pub attest: Capability,
    pub cipher: Capability,
    pub sabr: Capability,
}

impl Default for Capabilities {
    fn default() -> Self {
        Self {
            js: Capability::Ready,
            attest: Capability::Ready,
            cipher: Capability::Ready,
            sabr: Capability::Ready,
        }
    }
}

/// Lock-free, hot-path-safe capability registry (`ArcSwap`).
/// Hot path calls `.snapshot()` and never awaits background initializers.
pub struct CapabilityRegistry {
    inner: ArcSwap<Capabilities>,
}

impl CapabilityRegistry {
    pub fn new(initial: Capabilities) -> Arc<Self> {
        Arc::new(Self {
            inner: ArcSwap::from_pointee(initial),
        })
    }

    pub fn snapshot(&self) -> Arc<Capabilities> {
        self.inner.load_full()
    }

    pub fn update(&self, next: Capabilities) {
        self.inner.store(Arc::new(next));
    }
}

#[derive(Debug, Clone)]
pub struct JsJob {
    pub script: String,
    pub timeout_ms: u64,
}

#[derive(Debug, Clone)]
pub struct JsError {
    pub message: String,
}

impl std::fmt::Display for JsError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}", self.message)
    }
}

impl std::error::Error for JsError {}

#[async_trait]
pub trait JsSandbox: Send + Sync {
    async fn eval(&self, job: JsJob) -> Result<String, JsError>;
}

struct WorkerCmd {
    job: JsJob,
    reply: oneshot::Sender<Result<String, JsError>>,
}

/// Lazy-spawned QuickJS sandbox running on a dedicated OS thread with a
/// 128 MiB memory limit and per-job interrupt timeout. Zero ambient network IO.
pub struct QuickJsSandbox {
    tx: OnceLock<mpsc::Sender<WorkerCmd>>,
    memory_limit_bytes: usize,
}

impl Default for QuickJsSandbox {
    fn default() -> Self {
        Self::new(128 * 1024 * 1024)
    }
}

impl QuickJsSandbox {
    pub fn new(memory_limit_bytes: usize) -> Self {
        Self {
            tx: OnceLock::new(),
            memory_limit_bytes,
        }
    }

    pub fn is_spawned(&self) -> bool {
        self.tx.get().is_some()
    }

    fn sender(&self) -> &mpsc::Sender<WorkerCmd> {
        self.tx.get_or_init(|| {
            let (tx, mut rx) = mpsc::channel::<WorkerCmd>(32);
            let mem_limit = self.memory_limit_bytes;
            std::thread::Builder::new()
                .name("streamify-yt-js".to_string())
                .spawn(move || {
                    let rt = Runtime::new().expect("quickjs runtime");
                    rt.set_memory_limit(mem_limit);
                    while let Some(cmd) = rx.blocking_recv() {
                        let res = run_quickjs_job(&rt, &cmd.job);
                        let _ = cmd.reply.send(res);
                    }
                })
                .expect("spawn yt-js worker thread");
            tx
        })
    }
}

fn run_quickjs_job(rt: &Runtime, job: &JsJob) -> Result<String, JsError> {
    let deadline = Instant::now() + Duration::from_millis(job.timeout_ms.max(100));
    rt.set_interrupt_handler(Some(Box::new(move || Instant::now() >= deadline)));

    let ctx = Context::full(rt).map_err(|e| JsError {
        message: format!("quickjs context init: {e}"),
    })?;

    let out = ctx.with(|ctx| -> Result<String, JsError> {
        let val: rquickjs::Value = ctx.eval(job.script.as_bytes()).map_err(|e| JsError {
            message: format!("quickjs eval: {e}"),
        })?;
        if val.is_undefined() || val.is_null() {
            return Ok(String::new());
        }
        if let Some(s) = val.as_string() {
            return s.to_string().map_err(|e| JsError {
                message: format!("quickjs string conv: {e}"),
            });
        }
        if let Some(n) = val.as_int() {
            return Ok(n.to_string());
        }
        if let Some(b) = val.as_bool() {
            return Ok(b.to_string());
        }
        Ok(format!("{val:?}"))
    });

    rt.set_interrupt_handler(None);
    out
}

#[async_trait]
impl JsSandbox for QuickJsSandbox {
    async fn eval(&self, job: JsJob) -> Result<String, JsError> {
        let (tx, rx) = oneshot::channel();
        self.sender()
            .send(WorkerCmd { job, reply: tx })
            .await
            .map_err(|_| JsError {
                message: "yt-js worker channel closed".to_string(),
            })?;
        rx.await.map_err(|_| JsError {
            message: "yt-js worker dropped reply".to_string(),
        })?
    }
}

/// Generate a persona-derived minimal browser shim for QuickJS so BotGuard and
/// player scripts never observe a mismatched `navigator` fingerprint.
pub fn persona_env_shim(user_agent: &str, platform: &str, lang: &str) -> String {
    let ua_esc = user_agent.replace('\\', "\\\\").replace('"', "\\\"");
    let plat_esc = platform.replace('\\', "\\\\").replace('"', "\\\"");
    let lang_esc = lang.replace('\\', "\\\\").replace('"', "\\\"");
    format!(
        r#"
        var globalThis = this;
        var window = globalThis;
        var self = globalThis;
        var navigator = {{
            userAgent: "{ua_esc}",
            platform: "{plat_esc}",
            language: "{lang_esc}",
            languages: ["{lang_esc}"],
            hardwareConcurrency: 4
        }};
        var location = {{
            href: "https://www.youtube.com/",
            origin: "https://www.youtube.com",
            hostname: "www.youtube.com",
            protocol: "https:"
        }};
        var document = {{
            cookie: "",
            location: location,
            createElement: function() {{ return {{ style: {{}}, setAttribute: function(){{}} }}; }}
        }};
        "#
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn sandbox_is_lazy_and_evaluates_js() {
        let sb = QuickJsSandbox::default();
        assert!(!sb.is_spawned());
        let res = sb
            .eval(JsJob {
                script: "(function(a){ return a.split('').reverse().join(''); })('abc')".into(),
                timeout_ms: 1000,
            })
            .await
            .expect("eval");
        assert_eq!(res, "cba");
        assert!(sb.is_spawned());
    }

    #[test]
    fn capability_registry_is_non_blocking() {
        let reg = CapabilityRegistry::new(Capabilities::default());
        assert!(reg.snapshot().attest.is_ready());
        reg.update(Capabilities {
            attest: Capability::Unavailable("offline".into()),
            ..Capabilities::default()
        });
        assert!(!reg.snapshot().attest.is_ready());
    }
}
