//! server-rs — a 1:1 Rust port of the Streamify Node relay (`server/`).
//!
//! Layout mirrors the Node vertical slices so a reviewer can diff
//! module-by-module:
//!
//! | Node (`server/src`)                  | Rust (`server-rs/src`)        |
//! |---|---|
//! | `slices/auth/routes.js`              | `auth.rs`                     |
//! | `slices/catalog/*`                   | `catalog/`                    |
//! | `slices/lyrics/*`                    | `lyrics/`                     |
//! | `slices/thumb/*`                     | `thumb.rs`                    |
//! | `slices/stream/*`                    | `stream/`                     |
//! | `slices/room/*`                      | `rooms/`                      |
//! | `platform/bundle-gate.mjs`           | `staticfiles/bundle_gate.rs`  |
//! | `platform/cloudflare-tunnel.mjs`     | `tunnel.rs`                   |
//! | `platform/tier/*`                    | `tier.rs`                     |
//! | `platform/survival.js`               | `survival.rs`                 |
//! | `lib/cache.js` + `single-flight.js`  | `lru.rs`                      |
//! | `lib/range.js`                       | `range.rs`                    |
//! | `app.js`                             | `state.rs` + `routes.rs`      |
//! | `bin/streamify-server.mjs`           | `main.rs`                     |
//! | `scripts/update-bundle.mjs`          | `staticfiles/updater.rs`      |

pub mod attest;
pub mod auth;
pub mod catalog;
pub mod config;
pub mod lru;
pub mod lyrics;
pub mod range;
pub mod rooms;
pub mod routes;
pub mod state;
pub mod staticfiles;
pub mod stream;
pub mod survival;
pub mod thumb;
pub mod tier;
pub mod tunnel;
pub mod util;

pub mod telemetry;

pub const SERVER_NAME: &str = "streamify-relay";
pub const SERVER_VERSION: &str = "3.0.0";
