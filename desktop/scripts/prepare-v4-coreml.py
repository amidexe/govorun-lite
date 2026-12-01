#!/usr/bin/env python3
"""Export the pinned GigaAM v4 acoustic encoder for Apple GPUs at build time."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import urllib.request

SOURCE = "e9bbf2e773eedd217c6f0d3b89b9728c41332b7d"
WEIGHTS = "9fe3ebf50c9e0cce5eed60d546938632238b6a96"
INPUTS = {
    "config.json": "05bc09964ee47e29c1e926ef01d70978e3d686d102f1ca0324067bead88682ca",
    "model.safetensors": "2c38690c38edbd9dfc2190f1a2dacdcfbea2a692078457fc145a6034c031840a",
}
CPU_ENCODER = "1af20471da2556a18af2438b0729c62a020475f72b2f4fce5e01b6fc8f4357c3"
REQUIREMENTS = ("coremltools==9.0", "numpy==1.26.4", "onnx==1.19.1", "torch==2.15.0",
                "torchaudio==2.11.1", "safetensors==0.8.0", "omegaconf==2.3.1",
                "soundfile==0.14.0", "sentencepiece==0.2.3", "tqdm==4.70.1",
                "hydra-core==1.3.8")


def digest(path):
    result = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def fetch_weights(cache):
    for name, expected in INPUTS.items():
        path = cache / name
        if not path.is_file():
            url = f"https://huggingface.co/ai-sage/GigaAM-v4/resolve/{WEIGHTS}/{name}"
            with tempfile.NamedTemporaryFile(dir=cache) as partial:
                with urllib.request.urlopen(url, timeout=90) as response:
                    shutil.copyfileobj(response, partial)
                partial.flush()
                if digest(Path(partial.name)) != expected:
                    raise ValueError(f"Unexpected downloaded {name}")
                os.link(partial.name, path)
        elif digest(path) != expected:
            raise ValueError(f"Unexpected cached {name}")


def prepare_source(work):
    source = work / "upstream"
    subprocess.run(["git", "init", "-q", str(source)], check=True)
    subprocess.run(["git", "-C", str(source), "fetch", "-q", "--depth=1",
                    "https://github.com/salute-developers/GigaAM.git", SOURCE], check=True)
    subprocess.run(["git", "-C", str(source), "checkout", "-q", "--detach", SOURCE], check=True)
    # Core ML tracing needs explicit tensor operations for dynamic even padding,
    # boolean masks, and float division. Only the temporary export copy changes.
    path = source / "gigaam/encoder.py"
    text = path.read_text()
    replacements = {
        "x = F.pad(x, (0, 0, 0, (-original) % max_ds))":
            "x = torch.cat((x, torch.zeros_like(x[:, :1, :])), dim=1)[:, :((original + 1) // 2) * 2, :]",
        "~allowed[None] | ~valid[:, None]":
            "torch.logical_or(torch.logical_not(allowed[None]), torch.logical_not(valid[:, None]))",
        "context.sum(\n            -1, keepdim=True\n        ).clamp_min(1)":
            "context.sum(dim=-1, keepdim=True).to(accum.dtype).clamp_min(1.0)",
    }
    for old, new in replacements.items():
        if text.count(old) != 1:
            raise ValueError("Pinned convolution or attention export source differs")
        text = text.replace(old, new)
    path.write_text(text)
    sys.path.insert(0, str(source))


def export_features(model, output):
    import onnx
    from onnx import TensorProto, helper

    cpu = onnx.load(model)
    # Keep exactly the ancestors of the packaged log-mel output.
    required = {"audio_signal"}
    nodes = []
    for node in reversed(cpu.graph.node):
        if required.intersection(node.output):
            required.update(node.input)
            nodes.append(node)
    if "pcm" not in required:
        raise ValueError("Packaged graph has no PCM to log-mel path")
    graph = helper.make_graph(list(reversed(nodes)), "govorun_v4_frontend",
                              [cpu.graph.input[0]],
                              [helper.make_tensor_value_info("audio_signal", TensorProto.FLOAT, [1, 64, "frames"])],
                              initializer=[x for x in cpu.graph.initializer if x.name in required])
    frontend = helper.make_model(graph, opset_imports=cpu.opset_import, ir_version=cpu.ir_version)
    onnx.checker.check_model(frontend)
    onnx.save(frontend, output / "frontend.onnx")


def export_encoder(cache, work, output):
    import coremltools as ct
    import numpy as np
    import torch
    from coremltools.optimize.coreml import OpLinearQuantizerConfig, OptimizationConfig, linear_quantize_weights
    from gigaam.encoder import ZapformerEncoder
    from safetensors.torch import load_file

    class AcousticEncoder(torch.nn.Module):
        def __init__(self):
            super().__init__()
            config = json.loads((cache / "config.json").read_text())["cfg"]["encoder"]
            del config["_target_"]
            self.encoder = ZapformerEncoder(**config)
            for layer in self.encoder.modules():
                if hasattr(layer, "torch_sdpa_attn"):
                    layer.torch_sdpa_attn = False
            self.project = torch.nn.Linear(768, 320)
            weights = load_file(cache / "model.safetensors")
            for layer, prefix in ((self.encoder, "model.encoder."), (self.project, "model.heads.e2e.joint.enc.")):
                layer.load_state_dict({key[len(prefix):]: value for key, value in weights.items() if key.startswith(prefix)})

        def forward(self, mel, length):
            encoded, _ = self.encoder(mel, length)
            return self.project(encoded.transpose(1, 2))

    torch.set_num_threads(3)
    widths = [775, 3000]
    with torch.no_grad():
        traced = torch.jit.trace(AcousticEncoder().eval(),
                                 (torch.ones(1, 64, widths[0]), torch.tensor([widths[0] - 14], dtype=torch.int32)),
                                 check_trace=False)
        shapes = ct.EnumeratedShapes(shapes=[(1, 64, width) for width in widths], default=(1, 64, widths[0]))
        model = ct.convert(traced, inputs=[ct.TensorType(name="mel", shape=shapes, dtype=np.float32),
                                          ct.TensorType(name="length", shape=(1,), dtype=np.int32)],
                           outputs=[ct.TensorType(name="projected", dtype=np.float32)],
                           minimum_deployment_target=ct.target.macOS15,
                           skip_model_load=True, compute_precision=ct.precision.FLOAT16)
        config = OpLinearQuantizerConfig(mode="linear_symmetric", dtype="int8",
                                         granularity="per_channel", weight_threshold=8192)
        package = work / "Encoder.mlpackage"
        linear_quantize_weights(model, config=OptimizationConfig(global_config=config)).save(str(package))
    subprocess.run(["xcrun", "coremlcompiler", "compile", str(package), str(output)], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--python", help="Existing Python environment with the pinned export dependencies")
    parser.add_argument("--convert", type=Path, help=argparse.SUPPRESS)
    args = parser.parse_args()
    cache = args.cache.resolve()
    cache.mkdir(parents=True, exist_ok=True)
    if digest(args.model) != CPU_ENCODER:
        raise SystemExit("Pinned CPU encoder does not match the Core ML model")
    if args.convert:
        output = args.convert / "GigaAM-GPU"
        output.mkdir()
        prepare_source(args.convert)
        export_features(args.model, output)
        export_encoder(cache, args.convert, output)
        return
    import fcntl
    with (cache / "prepare.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        target = cache / digest(Path(__file__))[:16] / "GigaAM-GPU"
        receipt = target.parent / "files.json"
        if receipt.is_file():
            files = json.loads(receipt.read_text())
            if files and all((target / p).is_file() and digest(target / p) == value for p, value in files.items()):
                print(target)
                return
            raise SystemExit(f"Damaged generated assets in {target.parent}")
        fetch_weights(cache)
        python = args.python
        if not python:
            python = cache / "venv/bin/python"
            if not python.is_file():
                subprocess.run([shutil.which("python3.11") or sys.executable, "-m", "venv", str(cache / "venv")], check=True)
            subprocess.run([str(python), "-m", "pip", "install", *REQUIREMENTS], stdout=sys.stderr, check=True)
        with tempfile.TemporaryDirectory(dir=cache) as directory:
            work = Path(directory)
            subprocess.run([str(python), __file__, "--model", str(args.model), "--cache", str(cache), "--convert", directory],
                           stdout=sys.stderr, check=True)
            result = work / "GigaAM-GPU"
            files = {str(path.relative_to(result)): digest(path) for path in sorted(result.rglob("*")) if path.is_file()}
            (work / "files.json").write_text(json.dumps(files) + "\n")
            target.parent.mkdir(exist_ok=True)
            result.rename(target)
            (work / "files.json").replace(receipt)
        print(target)


if __name__ == "__main__":
    main()
