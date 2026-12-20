#!/usr/bin/env python3
"""Evaluate OmniParser V2's full Florence-2 icon captioner on its reference GUI screenshot.

This intentionally uses the complete captioner weights; it is not a tiny-model substitute.
The result is qualitative and does not establish accuracy on AFree.
"""
from __future__ import annotations

import json
from pathlib import Path

import torch
from unittest.mock import patch
from huggingface_hub import hf_hub_download
from PIL import Image
from transformers import AutoModelForCausalLM, AutoProcessor
from transformers.dynamic_module_utils import get_imports
from ultralytics import YOLO

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "build" / "captioner-evaluation"
DEVICE = "cuda" if torch.cuda.is_available() else "cpu"
CAPTIONER_REVISION = "f836618135ee39af31251b0753bd7b2648eba98e"


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)

    detector_path = hf_hub_download(
        repo_id="Salesforce/GPA-GUI-Detector",
        filename="model.pt",
    )
    image_path = hf_hub_download(
        repo_id="Salesforce/GPA-GUI-Detector",
        filename="images/example_input.png",
    )
    image = Image.open(image_path).convert("RGB")

    detector = YOLO(detector_path)
    detection_result = detector.predict(
        source=image_path,
        conf=0.05,
        imgsz=1280,
        verbose=False,
    )[0]
    boxes = detection_result.boxes
    candidates = []
    if boxes is not None:
        for box, score in zip(boxes.xyxy.cpu().tolist(), boxes.conf.cpu().tolist()):
            x1, y1, x2, y2 = [int(round(value)) for value in box]
            x1 = max(0, min(x1, image.width - 1))
            y1 = max(0, min(y1, image.height - 1))
            x2 = max(x1 + 1, min(x2, image.width))
            y2 = max(y1 + 1, min(y2, image.height))
            candidates.append((float(score), (x1, y1, x2, y2)))
    candidates.sort(key=lambda item: item[0], reverse=True)
    candidates = candidates[:12]

    # Full OmniParser V2 fine-tuned Florence-2 captioner (about 1.08 GB).
    processor = AutoProcessor.from_pretrained(
        "microsoft/Florence-2-base",
        trust_remote_code=True,
    )
    # Keep the 1.08 GB weights in the runner's cache, never inside the upload artifact.
    captioner_dir = Path.home() / ".cache" / "omniparser" / "icon_caption"
    captioner_dir.mkdir(parents=True, exist_ok=True)
    for filename in ("config.json", "generation_config.json", "model.safetensors"):
        hf_hub_download(
            repo_id="microsoft/OmniParser-v2.0",
            filename=f"icon_caption/{filename}",
            local_dir=captioner_dir.parent,
            revision=CAPTIONER_REVISION,
        )
    def cpu_compatible_imports(filename):
        imports = get_imports(filename)
        # Florence-2's remote code lists flash_attn unconditionally even when SDPA is selected.
        if str(filename).endswith("modeling_florence2.py") and "flash_attn" in imports:
            imports.remove("flash_attn")
        return imports

    with patch("transformers.dynamic_module_utils.get_imports", cpu_compatible_imports):
        captioner = AutoModelForCausalLM.from_pretrained(
            str(captioner_dir),
            torch_dtype=torch.float16 if DEVICE == "cuda" else torch.float32,
            attn_implementation="sdpa",
            trust_remote_code=True,
        ).to(DEVICE).eval()

    records = []
    for index, (score, bounds) in enumerate(candidates):
        crop = image.crop(bounds).resize((64, 64), Image.Resampling.BICUBIC)
        inputs = processor(
            images=[crop],
            text=["<CAPTION>"],
            return_tensors="pt",
        )
        inputs = {key: value.to(DEVICE) for key, value in inputs.items()}
        if DEVICE == "cuda" and "pixel_values" in inputs:
            inputs["pixel_values"] = inputs["pixel_values"].half()

        with torch.inference_mode():
            generated = captioner.generate(
                input_ids=inputs["input_ids"],
                pixel_values=inputs["pixel_values"],
                max_new_tokens=48,
                num_beams=3,
                do_sample=False,
            )
        caption = processor.batch_decode(
            generated,
            skip_special_tokens=True,
        )[0].strip()
        records.append({
            "index": index,
            "detector_confidence": round(score, 4),
            "bounds": list(bounds),
            "caption": caption,
        })
        print(f"icon[{index}] conf={score:.3f} bounds={bounds} caption={caption}")

    payload = {
        "device": DEVICE,
        "captioner": "microsoft/OmniParser-v2.0/icon_caption",
        "captioner_size_note": "Published checkpoint is approximately 1.08 GB",
        "reference_image": "Salesforce/GPA-GUI-Detector/images/example_input.png",
        "candidate_count": len(candidates),
        "captions": records,
        "limitation": "Reference screenshot only; AFree accuracy and Android deployment are not validated.",
    }
    (OUT / "caption-results.json").write_text(
        json.dumps(payload, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    (OUT / "reference-input.png").write_bytes(Path(image_path).read_bytes())


if __name__ == "__main__":
    main()
