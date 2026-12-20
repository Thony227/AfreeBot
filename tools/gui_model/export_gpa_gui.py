#!/usr/bin/env python3
"""Fetch and export the unquantized GPA-GUI-Detector checkpoint for evaluation.

This deliberately does not choose a smaller checkpoint or quantize weights.
The resulting ONNX file is an evaluation artifact, not yet an Android app asset.
"""
from __future__ import annotations

import hashlib
import json
from pathlib import Path

import onnx
import onnxruntime as ort
import numpy as np
from huggingface_hub import hf_hub_download
from ultralytics import YOLO

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "build" / "gui-model"
CHECKPOINT_SHA256 = "dd404f25b7f329998c7ed97a67827a174dd626dc2683f6844ab33a5219c05f71"
REPO_ID = "Salesforce/GPA-GUI-Detector"
MODEL_FILE = "model.pt"
IMAGE_SIZE = 1280


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    checkpoint = Path(hf_hub_download(repo_id=REPO_ID, filename=MODEL_FILE))
    actual_hash = sha256(checkpoint)
    if actual_hash != CHECKPOINT_SHA256:
        raise RuntimeError(
            f"Checkpoint SHA256 mismatch: expected {CHECKPOINT_SHA256}, got {actual_hash}"
        )

    model = YOLO(str(checkpoint))
    names = model.names
    if isinstance(names, list):
        names = {str(index): name for index, name in enumerate(names)}
    else:
        names = {str(key): value for key, value in names.items()}

    # Run a qualitative reference inference on the example screenshot published
    # with this checkpoint. This validates the model path, not AFree-specific accuracy.
    reference_image = hf_hub_download(
        repo_id=REPO_ID,
        filename="images/example_input.png",
    )
    reference_result = model.predict(
        source=reference_image,
        conf=0.05,
        imgsz=IMAGE_SIZE,
        save=True,
        project=str(OUT),
        name="reference-example",
        exist_ok=True,
        verbose=False,
    )[0]
    reference_boxes = reference_result.boxes
    reference_detections = []
    if reference_boxes is not None:
        xyxy = reference_boxes.xyxy.cpu().tolist()
        scores = reference_boxes.conf.cpu().tolist()
        classes = reference_boxes.cls.cpu().tolist()
        for box, score, class_id in zip(xyxy, scores, classes):
            reference_detections.append({
                "box": [round(value, 2) for value in box],
                "confidence": round(float(score), 4),
                "class_id": int(class_id),
                "class_name": names.get(str(int(class_id)), "unknown"),
            })
    (OUT / "reference-detections.json").write_text(
        json.dumps(reference_detections, indent=2, ensure_ascii=False) + "\\n",
        encoding="utf-8",
    )

    exported = Path(
        model.export(
            format="onnx",
            imgsz=IMAGE_SIZE,
            opset=12,
            simplify=True,
            dynamic=False,
            nms=True,
            half=False,
            int8=False,
        )
    )
    destination = OUT / "gpa-gui-detector.onnx"
    if exported.resolve() != destination.resolve():
        destination.write_bytes(exported.read_bytes())

    graph = onnx.load(str(destination))
    onnx.checker.check_model(graph, full_check=True)

    # Execute a real CPU inference pass, not just a graph parse.
    session = ort.InferenceSession(
        str(destination),
        providers=["CPUExecutionProvider"],
    )
    model_input = session.get_inputs()[0]
    input_shape = [
        int(dimension) if isinstance(dimension, int) else 1
        for dimension in model_input.shape
    ]
    sample = np.zeros(input_shape, dtype=np.float32)
    outputs = session.run(None, {model_input.name: sample})
    if not outputs or any(not np.isfinite(output).all() for output in outputs):
        raise RuntimeError("ONNX Runtime smoke test returned empty or non-finite outputs")

    metadata = {
        "repository": REPO_ID,
        "checkpoint": MODEL_FILE,
        "checkpoint_sha256": actual_hash,
        "license": "MIT",
        "export_format": "ONNX",
        "opset": 12,
        "image_size": IMAGE_SIZE,
        "nms_in_graph": True,
        "precision": "FP32",
        "quantized": False,
        "class_names": names,
        "reference_image": "Salesforce/GPA-GUI-Detector/images/example_input.png",
        "reference_detection_count": len(reference_detections),
        "checkpoint_bytes": checkpoint.stat().st_size,
        "onnx_bytes": destination.stat().st_size,
        "onnx_sha256": sha256(destination),
        "input_name": model_input.name,
        "input_shape": input_shape,
        "output_shapes": [list(output.shape) for output in outputs],
        "validation": "ONNX checker and ONNX Runtime CPU smoke test passed; app-device latency and AFree accuracy not yet measured",
    }
    (OUT / "model-metadata.json").write_text(
        json.dumps(metadata, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    print(json.dumps(metadata, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
