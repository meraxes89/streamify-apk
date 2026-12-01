fn main() {
    let proto_root = "../../third_party/protos";
    let proto_file = "../../third_party/protos/youtube/api/sabr.proto";
    println!("cargo:rerun-if-changed={proto_file}");
    prost_build::compile_protos(&[proto_file], &[proto_root])
        .expect("compile youtube/api/sabr.proto");
}
