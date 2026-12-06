use super::{clean, Info};
use std::{fs, thread};

fn field<'a>(contents: &'a str, separator: char, key: &str) -> Option<&'a str> {
    contents.lines().find_map(|line| {
        let (name, value) = line.split_once(separator)?;
        (name.trim() == key).then(|| value.trim().trim_matches('"'))
    })
}

pub(super) fn read() -> Info {
    let release = fs::read_to_string("/etc/os-release").unwrap_or_default();
    let cpuinfo = fs::read_to_string("/proc/cpuinfo").unwrap_or_default();
    let meminfo = fs::read_to_string("/proc/meminfo").unwrap_or_default();
    let machine = fs::read_to_string("/sys/class/dmi/id/product_name").unwrap_or_default();
    let memory_mib = field(&meminfo, ':', "MemTotal")
        .and_then(|value| value.strip_suffix(" kB"))
        .and_then(|value| value.trim().parse::<u64>().ok())
        .map(|kib| kib / 1024);
    Info {
        os_version: clean(field(&release, '=', "PRETTY_NAME").unwrap_or("Linux")),
        architecture: std::env::consts::ARCH.into(),
        machine: clean(machine.trim()),
        cpu: clean(field(&cpuinfo, ':', "model name").unwrap_or("")),
        cpu_threads: thread::available_parallelism().map_or(0, |count| count.get() as u32),
        memory_mib,
        adapters: Vec::new(),
    }
}
