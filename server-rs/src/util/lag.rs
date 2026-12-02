//! Lag stats re-export alias so `crate::util::lag` path used by health route
//! exists; implementation lives in `system.rs`.

pub use crate::util::system::{LagStats, TaskLagMonitor};
