#!/usr/bin/env python3
"""Export the official OmniParser V2 YOLOv9-E TorchScript detector to ONNX FP32."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import torch
from huggingface_hub import hf_hub_download
from PIL import Image
from torchvision.ops import nms

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "build" / "gui-model"
REPO_ID = "microsoft/OmniParser-v2.0"
REVISION = "refs/pr/37"
MODEL_FILE = "icon_detect_v3/model.pt"
IMAGE_SIZE = 1280
STRIDES = (8, 16, 32)
CONF_THRESHOLD = 0.05
IOU_THRESHOLD = 0.45
OUTPUT_NAMES = [
    "class_s8", "ltrb_s8",
    "class_s16", "ltrb_s16",
    "class_s32", "ltrb_s32",
]


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def preprocess(image: Image.Image):
    width, height = image.size
    scale = min(IMAGE_SIZE / width, IMAGE_SIZE / height)
    resized = image.resize(
        (round(width * scale), round(height * scale)),
        Image.Resampling.BILINEAR,
    )
    canvas = Image.new("RGB", (IMAGE_SIZE, IMAGE_SIZE), (114, 114, 114))
    canvas.paste(resized, (0, 0))
    tensor = (
        torch.from_numpy(np.array(canvas))
        .permute(2, 0, 1)
        .float()[None]
        / 255.0
    )
    return tensor, scale, width, height


def decode(outputs, scale, width, height):
    all_boxes, all_scores = [], []
    for index, stride in enumerate(STRIDES):
        class_scores = outputs[2 * index].sigmoid()[0, 0]
        ltrb = outputs[2 * index + 1][0]
        grid = class_scores.shape[-1]
        gy, gx = torch.meshgrid(
            torch.arange(grid, dtype=torch.float32),
            torch.arange(grid, dtype=torch.float32),
            indexing="ij",
        )
        center_x, center_y = gx + 0.5, gy + 0.5
        left, top, right, bottom = ltrb
        boxes = torch.stack(
            [
                (center_x - left) * stride,
                (center_y - top) * stride,
                (center_x + right) * stride,
                (center_y + bottom) * stride,
            ],
            dim=-1,
        ).reshape(-1, 4)
        all_boxes.append(boxes)
        all_scores.append(class_scores.reshape(-1))

    boxes = torch.cat(all_boxes)
    scores = torch.cat(all_scores)
    keep = scores > CONF_THRESHOLD
    boxes, scores = boxes[keep], scores[keep]
    keep = nms(boxes, scores, IOU_THRESHOLD)
    boxes, scores = boxes[keep], scores[keep]
    boxes = boxes / scale
    boxes[:, 0::2] = boxes[:, 0::2].clamp(0, width)
    boxes[:, 1::2] = boxes[:, 1::2].clamp(0, height)
    return boxes, scores


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    checkpoint = Path(
        hf_hub_download(
            repo_id=REPO_ID,
            filename=MODEL_FILE,
            revision=REVISION,
        )
    )
    detector = torch.jit.load(str(checkpoint), map_location="cpu").eval()
    dummy = torch.zeros((1, 3, IMAGE_SIZE, IMAGE_SIZE), dtype=torch.float32)
    onnx_path = OUT / "omniparser-icon-detect-v3.onnx"

    torch.onnx.export(
        detector,
        dummy,
        str(onnx_path),
        input_names=["images"],
        output_names=OUTPUT_NAMES,
        opset_version=17,
        do_constant_folding=True,
        dynamic_axes=None,
        dynamo=False,
    )

    graph = onnx.load(str(onnx_path))
    onnx.checker.check_model(graph, full_check=True)
    session = ort.InferenceSession(
        str(onnx_path),
        providers=["CPUExecutionProvider"],
    )
    input_name = session.get_inputs()[0].name
    dummy_outputs = session.run(None, {input_name: np.zeros(
        (1, 3, IMAGE_SIZE, IMAGE_SIZE), dtype=np.float32
    )})
    if len(dummy_outputs) != 6 or any(
        not np.isfinite(output).all() for output in dummy_outputs
    ):
        raise RuntimeError("ONNX Runtime smoke test failed")

    reference_path = hf_hub_download(
        repo_id="Salesforce/GPA-GUI-Detector",
        filename="images/example_input.png",
    )
    image = Image.open(reference_path).convert("RGB")
    tensor, scale, width, height = preprocess(image)
    with torch.inference_mode():
        torch_outputs = detector(tensor)
    ort_outputs = session.run(None, {input_name: tensor.numpy()})

    max_abs_diffs = []
    for torch_output, onnx_output in zip(torch_outputs, ort_outputs):
        max_abs_diffs.append(float(np.max(np.abs(
            torch_output.detach().cpu().numpy() - onnx_output
        ))))
    if max(max_abs_diffs) > 0.02:
        raise RuntimeError(f"TorchScript/ONNX output mismatch: {max_abs_diffs}")

    boxes, scores = decode(torch_outputs, scale, width, height)
    metadata = {
        "repository": REPO_ID,
        "revision": REVISION,
        "checkpoint": MODEL_FILE,
        "license": "MIT",
        "architecture": "YOLOv9-E TorchScript interactable-region detector",
        "export_format": "ONNX",
        "opset": 17,
        "image_size": IMAGE_SIZE,
        "precision": "FP32",
        "quantized": False,
        "class_names": ["interactable_region"],
        "checkpoint_bytes": checkpoint.stat().st_size,
        "onnx_bytes": onnx_path.stat().st_size,
        "onnx_sha256": sha256(onnx_path),
        "input_shape": [1, 3, IMAGE_SIZE, IMAGE_SIZE],
        "output_shapes": [list(output.shape) for output in ort_outputs],
        "reference_detection_count": int(boxes.shape[0]),
        "reference_top_scores": [round(float(value), 4) for value in scores[:20]],
        "torchscript_onnx_max_abs_diffs": max_abs_diffs,
        "validation": "ONNX checker, ONNX Runtime CPU inference, and TorchScript/ONNX parity passed; AFree accuracy and Android latency not yet measured",
    }
    (OUT / "model-metadata.json").write_text(
        json.dumps(metadata, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    print(json.dumps(metadata, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
