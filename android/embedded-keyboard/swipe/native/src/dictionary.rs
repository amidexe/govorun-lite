// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Dmitrii Kiselev (Говорун / Govorun)

use std::io::{self, Read};

/// The packed lexicon shared by the Russian and English swipe decoders.
pub struct Dictionary {
    pub(crate) unique_prefix_ranks: bool,
    pub(crate) root: usize,
    pub(crate) letters: usize,
    pub(crate) offsets: Vec<u32>,
    pub(crate) targets: Vec<u32>,
    pub(crate) labels: Vec<u32>,
    pub(crate) terminals: Vec<u32>,
    pub(crate) subtree_words: Vec<u32>,
    pub(crate) frequencies: Vec<f64>,
}

impl Dictionary {
    pub fn read(mut input: impl Read, byte_count: u64) -> io::Result<Self> {
        let [magic, version, nodes, edges, words, root, letters, reserved] =
            read_array(&mut input)?;
        if magic != 0x3150_5753
            || version != 1
            || reserved != 0
            || !(1..=1_000_000).contains(&nodes)
            || edges > 5_000_000
            || !(1..=5_000_000).contains(&words)
            || root >= nodes
            || !matches!(letters, 26 | 31)
        {
            return Err(invalid("Invalid dictionary header"));
        }
        let expected =
            32 + 4 * (3 * u64::from(nodes) + 1 + 2 * u64::from(edges)) + 8 * u64::from(words);
        if expected != byte_count {
            return Err(invalid("Dictionary size mismatch"));
        }

        let mut dictionary = Self {
            unique_prefix_ranks: false,
            root: root as usize,
            letters: letters as usize,
            offsets: read_numbers(&mut input, nodes + 1, u32::from_le_bytes)?,
            targets: read_numbers(&mut input, edges, u32::from_le_bytes)?,
            labels: read_numbers(&mut input, edges, u32::from_le_bytes)?,
            terminals: read_numbers(&mut input, nodes, u32::from_le_bytes)?,
            subtree_words: read_numbers(&mut input, nodes, u32::from_le_bytes)?,
            frequencies: read_numbers(&mut input, words, f64::from_le_bytes)?,
        };
        dictionary.validate(edges, words)?;
        // Empty subtrees are legal in older files. Their lexicographic
        // intervals can share a starting rank with the next sibling.
        dictionary.unique_prefix_ranks = !dictionary.subtree_words.contains(&0);
        Ok(dictionary)
    }

    pub fn alphabet_size(&self) -> usize {
        self.letters
    }

    pub fn frequency(&self, id: i32) -> Option<f64> {
        if id == -1 {
            return Some(1.0);
        }
        self.frequencies.get(id as usize).copied()
    }

    /// Lexicographic word ID, using the same subtree ranks as beam decoding.
    pub fn word_id(&self, letters: &[i32]) -> Option<u32> {
        let mut node = self.root;
        let mut rank = 0;
        for &letter in letters {
            let label = u32::try_from(letter).ok()?;
            let start = self.offsets[node] as usize;
            let end = self.offsets[node + 1] as usize;
            let offset = self.labels[start..end].binary_search(&label).ok()?;
            rank += self.terminals[node];
            for &sibling in &self.targets[start..start + offset] {
                rank += self.subtree_words[sibling as usize];
            }
            node = self.targets[start + offset] as usize;
        }
        (self.terminals[node] != 0).then_some(rank)
    }

    /// Inverse of word_id. Skip whole subtrees using the ranks already held
    /// by the beam. No second index or lookup of the surface string is needed.
    #[cfg(feature = "android-jni")]
    pub(crate) fn spelling(&self, id: u32, out: &mut [u8]) -> Option<usize> {
        let mut rank = id;
        let mut node = self.root;
        for depth in 0..=out.len() {
            if rank < self.terminals[node] {
                return Some(depth);
            }
            rank -= self.terminals[node];
            let start = self.offsets[node] as usize;
            let end = self.offsets[node + 1] as usize;
            let edge = (start..end).find(|&edge| {
                let count = self.subtree_words[self.targets[edge] as usize];
                if rank < count {
                    return true;
                }
                rank -= count;
                false
            })?;
            *out.get_mut(depth)? = self.labels[edge].try_into().ok()?;
            node = self.targets[edge] as usize;
        }
        None
    }

    fn validate(&self, edges: u32, words: u32) -> io::Result<()> {
        if self.offsets[0] != 0
            || self.offsets.last() != Some(&edges)
            || self.subtree_words[self.root] != words
            || self.offsets.windows(2).any(|pair| pair[0] > pair[1])
            || self.terminals.iter().any(|&terminal| terminal > 1)
            || self.subtree_words.iter().any(|&count| count > words)
        {
            return Err(invalid("Invalid dictionary counts"));
        }
        for (node, offsets) in self.offsets.windows(2).enumerate() {
            let mut count = u64::from(self.terminals[node]);
            let mut previous_label = None;
            for edge in offsets[0] as usize..offsets[1] as usize {
                let target = self.targets[edge] as usize;
                let label = self.labels[edge];
                if target >= node
                    || label as usize >= self.letters
                    || previous_label.is_some_and(|previous| previous >= label)
                {
                    return Err(invalid("Invalid dictionary graph or edge order"));
                }
                count += u64::from(self.subtree_words[target]);
                previous_label = Some(label);
            }
            if count != u64::from(self.subtree_words[node]) {
                return Err(invalid("Invalid dictionary subtree word count"));
            }
        }
        if self
            .frequencies
            .iter()
            .any(|value| !value.is_finite() || *value < 0.0)
        {
            return Err(invalid("Invalid word frequency"));
        }
        Ok(())
    }
}

fn read_array(input: &mut impl Read) -> io::Result<[u32; 8]> {
    let mut bytes = [0; 32];
    input.read_exact(&mut bytes)?;
    Ok(std::array::from_fn(|index| {
        let start = index * 4;
        u32::from_le_bytes(bytes[start..start + 4].try_into().unwrap())
    }))
}

fn read_numbers<const WIDTH: usize, T>(
    input: &mut impl Read,
    count: u32,
    decode: impl Fn([u8; WIDTH]) -> T,
) -> io::Result<Vec<T>> {
    let mut result = Vec::with_capacity(count as usize);
    let mut buffer = [0; 8192];
    while result.len() < count as usize {
        let block = (count as usize - result.len()).min(buffer.len() / WIDTH) * WIDTH;
        input.read_exact(&mut buffer[..block])?;
        let (numbers, _) = buffer[..block].as_chunks::<WIDTH>();
        result.extend(numbers.iter().copied().map(&decode));
    }
    Ok(result)
}

fn invalid(message: &'static str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message)
}
