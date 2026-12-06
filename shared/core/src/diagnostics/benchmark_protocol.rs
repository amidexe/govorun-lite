//! Versioned recorded-audio workload shared by Android and desktop benchmarks.

pub const AUDIO_SET: &str = "gigaam-samples-v1";
pub const PROTOCOL: &str = "gigaam-throughput-v2";
pub const PASSES: usize = 3;

pub struct Fixture {
    pub name: &'static str,
    pub sha256: &'static str,
    pub segments: &'static [usize],
}

pub const SHORT: Fixture = Fixture {
    name: "benchmark.wav",
    sha256: "d8aaaa18a5098d7c6de0595ae7ac1e64cacd0d4022af3595213bdaf23be77e69",
    segments: &[180_640],
};
pub const LONG: Fixture = Fixture {
    name: "benchmark_long.wav",
    sha256: "1868ece0195dfa9fc2394be24865d1133c8452a8292a397db45ba8c3ed9e01e3",
    segments: &[479_200, 476_640, 184_160],
};

impl Fixture {
    pub fn audio_ms(&self) -> f64 {
        self.segments.iter().sum::<usize>() as f64 / 16.0
    }

    pub fn split<'a>(&self, samples: &'a [f32]) -> Option<Vec<&'a [f32]>> {
        if samples.len() != self.segments.iter().sum::<usize>() {
            return None;
        }
        let mut remaining = samples;
        Some(
            self.segments
                .iter()
                .map(|&length| {
                    let (part, rest) = remaining.split_at(length);
                    remaining = rest;
                    part
                })
                .collect(),
        )
    }
}

pub fn median_ms(mut passes: [f64; PASSES]) -> Option<f64> {
    if passes.iter().any(|time| !time.is_finite() || *time <= 0.0) {
        return None;
    }
    passes.sort_by(f64::total_cmp);
    Some(passes[PASSES / 2])
}

pub fn speed(short_ms: f64, long_ms: f64) -> f64 {
    (SHORT.audio_ms() + LONG.audio_ms()) / (short_ms + long_ms)
}
