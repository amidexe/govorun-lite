fn main() {
    let bundled_gigaam = if std::env::var_os("CARGO_FEATURE_GIGAAM_V4").is_some() {
        "4"
    } else {
        "3"
    };
    println!("cargo:rustc-env=GOVORUN_BUNDLED_GIGAAM={bundled_gigaam}");
}
