# GigaAM-Dev decoder for Govorun Android

`decoder.onnx` is an ONNX Runtime decoder graph derived from the community
fine-tune [alesha-pro/GigaAM-Dev-GGUF](https://huggingface.co/alesha-pro/GigaAM-Dev-GGUF)
(MIT license, base model `ai-sage/GigaAM-v4`).

GigaAM-Dev keeps the GigaAM v4 acoustic encoder, tokenizer and GGUF graph
frozen and differs only in eight RNN-T prediction/joint tensors. The Android
app already bundles the stock `encoder.int8.onnx` and `tokens.txt`; this file
replaces only `decoder.onnx` when the user selects **GigaAM-Dev** in
Settings → Dictation → Recognition model.

Provenance:

- Source GGUF: `GigaAM-Dev-Q8_0.gguf` (255 076 352 bytes),
  SHA-256 `058bf20a7e3ad2184b25178aa4ec00fcaf6f7622d4563641521d0e98f6b7448b`
- Base stock Android decoder (`decoder.onnx`, unpatched):
  SHA-256 `db691eda65d762e8aeab25b58ccbc6d23d535ff584823b25b8de59d4441df26c`
- Output `decoder.onnx` (6 417 310 bytes):
  SHA-256 `646c3bc98d319e1b3df7d04aefe29441c6c108d1b5aa9a5eeeb06a583335a29c`

The binary is generated reproducibly with `derive_decoder.py`:

```bash
python3 -m venv .venv && . .venv/bin/activate
pip install numpy onnx gguf
python derive_decoder.py \
  --stock-decoder /path/to/decoder.onnx \
  --gguf /path/to/GigaAM-Dev-Q8_0.gguf \
  --out decoder.onnx
```

`download-model.sh` copies this file into `android/app/src/main/assets/models/gigaam-v4/decoder.dev.onnx`
and verifies the pinned SHA-256. The stock GigaAM v4 decoder remains the default.
