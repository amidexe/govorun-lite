#!/usr/bin/env python3
"""Derive an Android-compatible GigaAM-Dev decoder.onnx from the official GGUF.

GigaAM-Dev (MIT, alesha-pro/GigaAM-Dev-GGUF) is distributed only as GGUF. The
Android app uses ONNX Runtime with a stock GigaAM v4 encoder.int8.onnx and a
decoder.onnx graph. The encoder, tokenizer and graph are frozen in GigaAM-Dev;
only eight prediction/joint tensors differ. This script copies the stock
decoder graph and replaces exactly those eight tensors with the Q8_0 values
from the GGUF. Result: a ~6.4 MB decoder that keeps the stock Android runtime,
input/output names and blank-tail behaviour.
"""
import argparse, hashlib
from pathlib import Path
import numpy as np
import onnx
from onnx import numpy_helper
from gguf import GGUFReader, GGMLQuantizationType
from gguf.quants import dequantize

DEV_GGUF_SHA = "058bf20a7e3ad2184b25178aa4ec00fcaf6f7622d4563641521d0e98f6b7448b"
STOCK_DECODER_SHA = "db691eda65d762e8aeab25b58ccbc6d23d535ff584823b25b8de59d4441df26c"
DEV_10K_GGUF_SHA = "357dd506d0b4420600d8167e0beccdfceadc522a018622a406a3a03d9d22cc85"

def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(4 << 20), b""):
            h.update(block)
    return h.hexdigest()

def tensor(reader, name, shape):
    t = next(x for x in reader.tensors if x.name == name)
    if t.tensor_type == GGMLQuantizationType.F32:
        return np.asarray(t.data, dtype=np.float32).reshape(-1).reshape(shape)
    return dequantize(t.data, t.tensor_type).reshape(-1).reshape(shape)

def replace(model, name, value):
    for i, init in enumerate(model.graph.initializer):
        if init.name == name:
            model.graph.initializer[i].CopyFrom(numpy_helper.from_array(np.ascontiguousarray(value, dtype=np.float32), name=name))
            return
    raise SystemExit(f"missing initializer {name}")

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--gguf", required=True, type=Path)
    ap.add_argument("--stock-decoder", required=True, type=Path)
    ap.add_argument("--out", required=True, type=Path)
    args = ap.parse_args()

    got = sha256(args.stock_decoder)
    if got != STOCK_DECODER_SHA:
        raise SystemExit(f"unexpected stock decoder SHA-256: {got}")
    got = sha256(args.gguf)
    if got not in (DEV_GGUF_SHA, DEV_10K_GGUF_SHA):
        raise SystemExit(f"unexpected GigaAM-Dev GGUF SHA-256: {got}")

    reader = GGUFReader(str(args.gguf))
    # GGUF stores linear weights as [out, in] except pred.embed, which is an
    # embedding table [vocab, hidden]. The ONNX graph stores 940/941/942 as
    # [in, out] (transposed); LSTM weights stay [4*hidden, hidden].
    emb = tensor(reader, "pred.embed.weight", (1025, 320))
    jp = tensor(reader, "joint.pred.weight", (320, 320))
    jo = tensor(reader, "joint.out.weight", (1025, 320))
    wx = tensor(reader, "pred.lstm.0.Wx", (1280, 320))
    wh = tensor(reader, "pred.lstm.0.Wh", (1280, 320))
    bias = tensor(reader, "pred.lstm.0.bias", (1280,))
    jpb = tensor(reader, "joint.pred.bias", (320,))
    job = tensor(reader, "joint.out.bias", (1025,))

    model = onnx.load(str(args.stock_decoder))
    replace(model, "940", emb.T)
    replace(model, "941", jp.T)
    replace(model, "942", jo.T)
    replace(model, "step.heads.e2e.decoder.lstm.weight_ih_l0", wx)
    replace(model, "step.heads.e2e.decoder.lstm.weight_hh_l0", wh)
    # GGUF folds bias_ih + bias_hh into one vector; the graph adds both.
    replace(model, "step.heads.e2e.decoder.lstm.bias_ih_l0", bias)
    replace(model, "step.heads.e2e.decoder.lstm.bias_hh_l0", np.zeros(1280, dtype=np.float32))
    replace(model, "step.heads.e2e.joint.pred.bias", jpb)
    replace(model, "step.heads.e2e.joint.joint_net.1.bias", job)

    model.graph.name = "govorun_v4_dev_decoder"
    onnx.checker.check_model(model)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    onnx.save(model, str(args.out))
    print(f"wrote {args.out} ({args.out.stat().st_size} bytes)")
    print(f"sha256 {sha256(args.out)}")

if __name__ == "__main__":
    main()
