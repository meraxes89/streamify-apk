//! Catalog vertical slice: InnerTube proxy + response mappers + external
//! playlist scraper + SWR caching + suggestion pre-warm.
//! 1:1 ports of `server/src/slices/catalog/{ytm-client,mappers,
//! playlist-scraper,service}.js`.

pub mod mappers;
pub mod playlist_scraper;
pub mod service;
pub mod ytm_client;

pub use service::CatalogService;
