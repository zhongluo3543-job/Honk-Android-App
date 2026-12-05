use std::env;
use std::path::PathBuf;
use std::process;

fn main() {
    let args: Vec<String> = env::args().skip(1).collect();
    if args.is_empty() || args.iter().any(|a| a == "-h" || a == "--help") {
        println!(
            "boxbpf (pure Rust)\n\
             Usage:\n  \
             boxbpf --probe [--ipv6 0|1]\n  \
             boxbpf --init|--apply|--update --config FILE\n  \
             boxbpf --clear"
        );
        return;
    }

    let mut mode = "";
    let mut ipv6 = false;
    let mut config_path: Option<PathBuf> = None;

    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--probe" => mode = "probe",
            "--init" | "--apply" | "--update" => mode = "apply",
            "--clear" => mode = "clear",
            "--ipv6" => {
                if let Some(v) = args.get(i + 1) {
                    ipv6 = matches!(v.as_str(), "1" | "true" | "yes");
                    i += 1;
                } else {
                    ipv6 = true;
                }
            }
            "--config" => {
                if let Some(v) = args.get(i + 1) {
                    config_path = Some(PathBuf::from(v));
                    i += 1;
                }
            }
            _ => {}
        }
        i += 1;
    }

    let res = match mode {
        "probe" => boxbpf_rs::probe(ipv6),
        "apply" => match config_path {
            Some(p) => boxbpf_rs::apply_config(&p),
            None => Err("missing --config FILE".to_string()),
        },
        "clear" => boxbpf_rs::clear_pins(),
        _ => Err(format!("unknown arguments: {}", args.join(" "))),
    };

    if let Err(e) = res {
        eprintln!("boxbpf error: {e}");
        process::exit(1);
    }
}
