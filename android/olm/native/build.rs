//! Reads the vodozemac version from Cargo.lock, so the app reports what was really compiled in.
fn main() {
    println!("cargo:rerun-if-changed=Cargo.lock");
    let lock = std::fs::read_to_string("Cargo.lock").expect("Cargo.lock is required");
    let block = lock.split("[[package]]").find(|b| b.contains("\nname = \"vodozemac\"\n")).expect("vodozemac is not in Cargo.lock");
    let get = |k: &str| block.lines().find_map(|l| l.strip_prefix(&format!("{k} = \""))).map(|v| v.trim_end_matches('"').to_owned()).unwrap_or_default();
    assert!(get("source").starts_with("registry+https://github.com/rust-lang/crates.io-index"), "vodozemac must come from crates.io");
    println!("cargo:rustc-env=VODOZEMAC={} sha256:{}", get("version"), get("checksum"));
}
