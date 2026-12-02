//! HTTP route handlers for every /api/* endpoint. Each handler is a 1:1
//! port of its Node counterpart (status codes, bodies, and error shapes
//! included).

pub mod auth;
pub mod catalog;
pub mod health;
pub mod lyrics;
pub mod room;
pub mod static_files;
pub mod stream;
pub mod thumb;
