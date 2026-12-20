#!/usr/bin/env python3
"""Evaluate the complete MIT-licensed OmniParser V2 detector + Florence-2 captioner."""
from __future__ import annotations

import json
from pathlib import Path
from unittest.mock import patch

import numpy as np
import torch
from huggingface_hub import hf_hub_download
from PIL import Image, ImageDraw, ImageOps
from torchvision.ops import nms
from transformers import AutoModelForCausalLM, AutoProcessor
from transformers.dynamic_module_utils import get_imports

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "build" / "captioner-evaluation"
DEVICE = "cuda" if torch.cuda.is_available() else "cpu"
CAPTIONER_REVISION = "f836618135ee39af31251b0753bd7b2648eba98e"
IMAGE_SIZE = 1280
STRIDES = (8, 16, 32)
CONF_THRESHOLD = 0.05
IOU_THRESHOLD = 0.45


def detect_regions(image: Image.Image, detector: torch.jit.ScriptModule):
    width, height = image.size
    scale = min(IMAGE_SIZE / width, IMAGE_SIZE / height)
    resized = image.resize(
        (round(width * scale), round(height * scale)),
        Image.Resampling.BILINEAR,
    )
    # Official OmniParser v2 preprocessing is top-left anchored, not centered.
    canvas = Image.new("RGB", (IMAGE_SIZE, IMAGE_SIZE), (114, 114, 114))
    canvas.paste(resized, (0, 0))
    tensor = (
        torch.from_numpy(np.array(canvas))
        .permute(2, 0, 1)
        .float()[None]
        .to(DEVICE)
        / 255.0
    )

    with torch.inference_mode():
        outputs = detector(tensor)

    all_boxes, all_scores = [], []
    for index, stride in enumerate(STRIDES):
        class_scores = outputs[2 * index].sigmoid()[0, 0]
        ltrb = outputs[2 * index + 1][0]
        grid = class_scores.shape[-1]
        gy, gx = torch.meshgrid(
            torch.arange(grid, dtype=torch.float32, device=class_scores.device),
            torch.arange(grid, dtype=torch.float32, device=class_scores.device),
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
    candidates = []
    for box, score in zip(boxes.cpu().tolist(), scores.cpu().tolist()):
        x1, y1, x2, y2 = [int(round(value)) for value in box]
        if x2 > x1 and y2 > y1:
            candidates.append((float(score), (x1, y1, x2, y2)))
    candidates.sort(key=lambda item: item[0], reverse=True)
    return candidates


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    detector_path = hf_hub_download(
        repo_id="microsoft/OmniParser-v2.0",
        filename="icon_detect_v3/model.pt",
        revision="refs/pr/37",
    )
    reference_path = hf_hub_download(
        repo_id="Salesforce/GPA-GUI-Detector",
        filename="images/example_input.png",
    )
    image = Image.open(reference_path).convert("RGB")

    detector = torch.jit.load(detector_path, map_location=DEVICE).eval()
    all_candidates = detect_regions(image, detector)
    detected_region_count = len(all_candidates)
    candidates = all_candidates[:12]

    processor = AutoProcessor.from_pretrained(
        "microsoft/Florence-2-base",
        trust_remote_code=True,
    )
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
        # Preserve the detected region's aspect ratio inside a square canvas.
        # Florence-2 requires square feature maps; padding avoids stretching the crop.
        crop = image.crop(bounds)
        crop = ImageOps.pad(
            crop,
            (64, 64),
            method=Image.Resampling.BICUBIC,
            color=(114, 114, 114),
            centering=(0.5, 0.5),
        )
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
        caption = processor.batch_decode(generated, skip_special_tokens=True)[0].strip()
        records.append({
            "index": index,
            "detector_confidence": round(score, 4),
            "bounds": list(bounds),
            "caption": caption,
        })
        print(f"icon[{index}] conf={score:.3f} bounds={bounds} caption={caption}")

    annotated = image.copy()
    draw = ImageDraw.Draw(annotated)
    for index, (score, bounds) in enumerate(candidates):
        draw.rectangle(bounds, outline=(0, 220, 255), width=3)
        draw.text((bounds[0], max(0, bounds[1] - 16)), f"{index}:{score:.2f}", fill=(0, 220, 255))
    annotated.save(OUT / "reference-detections.png")

    payload = {
        "device": DEVICE,
        "detector": "microsoft/OmniParser-v2.0/icon_detect_v3",
        "detector_revision": "refs/pr/37",
        "captioner": "microsoft/OmniParser-v2.0/icon_caption",
        "captioner_revision": CAPTIONER_REVISION,
        "captioner_size_note": "Published checkpoint is approximately 1.08 GB",
        "reference_image": "Salesforce/GPA-GUI-Detector/images/example_input.png",
        "detected_region_count": detected_region_count,
        "captioned_region_count": len(records),
        "captions": records,
        "limitation": "Reference screenshot only; AFree accuracy and Android deployment are not validated.",
    }
    (OUT / "caption-results.json").write_text(
        json.dumps(payload, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    (OUT / "reference-input.png").write_bytes(Path(reference_path).read_bytes())


if __name__ == "__main__":
    main()
