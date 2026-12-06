//! Test-only native process harness. Do not deploy on the delivery server.
use std::io::{self, BufRead, Write};
fn main() {
    for line in io::stdin().lock().lines() {
        let Ok(line) = line else { break };
        println!("{}", mango_e2ee::transition(&line));
        io::stdout().flush().unwrap();
    }
}
