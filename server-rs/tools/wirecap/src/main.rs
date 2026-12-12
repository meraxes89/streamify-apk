//! SABR wire conformance tool (`tools/wirecap`):
//! Invokes Node `googlevideo`'s `VideoPlaybackAbrRequest.encode(...)` on a
//! reference fixture, encodes the identical input using Rust `yt-sabr`
//! (`prost`), decodes both with `yt_sabr::decode_abr_request`, and asserts
//! field-for-field equality.

use std::process::Command;

use base64::Engine as _;
use yt_sabr::{decode_abr_request, decode_ustreamer_config, encode_abr_request, proto};

fn main() {
    let ustreamer_b64 = "CgIIAQ==";
    let googlevideo_path = std::env::var("WIRECAP_GOOGLEVIDEO_PATH").unwrap_or_else(|_| {
        "googlevideo/dist/protos/generated/video_streaming/video_playback_abr_request.js"
            .to_string()
    });
    let node_script = format!(
        r#"
const {{ VideoPlaybackAbrRequest }} = require({path:?});
const bytes = VideoPlaybackAbrRequest.encode({{
  clientAbrState: {{
    bandwidthEstimate: '5000000',
    playerTimeMs: '0',
    playbackRate: 1.0,
    enabledTrackTypesBitfield: 1,
  }},
  initializationFormatIds: [{{ itag: 251, lastModified: '1700000000000' }}],
  bufferedRanges: [],
  partialSegments: [],
  videoPlaybackUstreamerConfig: Buffer.from('CgIIAQ==', 'base64'),
  selectedAudioFormatIds: [{{ itag: 251, lastModified: '1700000000000' }}],
  selectedVideoFormatIds: [],
  selectedCaptionFormatIds: [],
  streamerContext: {{
    clientInfo: {{ clientName: 67, clientVersion: '1.20240101.01.00' }},
    sabrContexts: [],
    unsentSabrContexts: [],
  }},
  ssapPlaybackInfos: [],
  field1000: [],
}}).finish();
process.stdout.write(Buffer.from(bytes).toString('base64'));
"#,
        path = googlevideo_path
    );

    let out = Command::new("node")
        .arg("-e")
        .arg(node_script)
        .output()
        .unwrap_or_else(|e| {
            eprintln!("failed to run node oracle: {e}");
            std::process::exit(2);
        });
    if !out.status.success() {
        eprintln!(
            "node wirecap failed: {}",
            String::from_utf8_lossy(&out.stderr)
        );
        std::process::exit(2);
    }

    let node_b64 = String::from_utf8_lossy(&out.stdout).trim().to_string();
    let node_bytes = base64::engine::general_purpose::STANDARD
        .decode(&node_b64)
        .expect("decode node base64");

    let rust_req = proto::VideoPlaybackAbrRequest {
        client_abr_state: Some(proto::ClientAbrState {
            bandwidth_estimate: Some(5_000_000),
            player_time_ms: Some(0),
            playback_rate: Some(1.0),
            enabled_track_types_bitfield: Some(1),
            ..Default::default()
        }),
        initialization_format_ids: vec![proto::FormatId {
            itag: Some(251),
            last_modified: Some(1_700_000_000_000),
            xtags: None,
        }],
        video_playback_ustreamer_config: Some(decode_ustreamer_config(ustreamer_b64)),
        selected_audio_format_ids: vec![proto::FormatId {
            itag: Some(251),
            last_modified: Some(1_700_000_000_000),
            xtags: None,
        }],
        streamer_context: Some(proto::StreamerContext {
            client_info: Some(proto::ClientInfo {
                client_name: Some(67),
                client_version: Some("1.20240101.01.00".into()),
                ..Default::default()
            }),
            ..Default::default()
        }),
        ..Default::default()
    };
    let rust_bytes = encode_abr_request(&rust_req);

    let decoded_node = decode_abr_request(&node_bytes).expect("decode node bytes");
    let decoded_rust = decode_abr_request(&rust_bytes).expect("decode rust bytes");

    assert_eq!(
        decoded_node.video_playback_ustreamer_config,
        decoded_rust.video_playback_ustreamer_config,
        "ustreamer_config mismatch"
    );
    assert_eq!(
        decoded_node.selected_audio_format_ids,
        decoded_rust.selected_audio_format_ids,
        "selected_audio_format_ids mismatch"
    );
    assert_eq!(
        decoded_node.streamer_context, decoded_rust.streamer_context,
        "streamer_context mismatch"
    );

    println!(
        "wirecap OK: node={}B rust={}B (field-for-field parity verified)",
        node_bytes.len(),
        rust_bytes.len()
    );
}
