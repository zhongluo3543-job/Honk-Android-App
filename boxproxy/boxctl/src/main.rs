use std::env;
use std::process;

fn main() {
    let args: Vec<String> = env::args().skip(1).collect();
    if let Err(err) = boxctl::run_args(args) {
        boxctl::logger::console_error(err);
        process::exit(1);
    }
}
