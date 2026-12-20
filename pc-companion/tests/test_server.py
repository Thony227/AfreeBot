import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from server import _extract_json, _validate_observation


class ObservationParsingTests(unittest.TestCase):
    def test_extracts_json_from_model_prose(self):
        parsed = _extract_json('Result: {"scene":"shorts_feed","elements":[]} done')
        self.assertEqual(parsed["scene"], "shorts_feed")

    def test_extracts_json_from_markdown_fence(self):
        parsed = _extract_json(' ```json\n{"scene":"unknown","elements":[]}\n``` ')
        self.assertEqual(parsed["scene"], "unknown")

    def test_rejects_missing_json(self):
        with self.assertRaises(ValueError):
            _extract_json("I cannot identify the screen")

    def test_clamps_normalized_bounds_and_confidence(self):
        result = _validate_observation({
            "scene": "shorts_feed",
            "elements": [{
                "role": "like_button",
                "state": "unliked",
                "bbox": [-20, 50, 1200, 900],
                "confidence": 1.4,
            }],
        })
        self.assertEqual(result["elements"][0]["bbox"], [0, 50, 1000, 900])
        self.assertEqual(result["elements"][0]["confidence"], 1.0)

    def test_drops_invalid_role_and_degenerate_box(self):
        result = _validate_observation({
            "scene": "invalid_scene",
            "elements": [
                {"role": "tap_everything", "state": "unknown", "bbox": [1, 1, 5, 5]},
                {"role": "like_button", "state": "liked", "bbox": [4, 4, 4, 9]},
            ],
        })
        self.assertEqual(result["scene"], "unknown")
        self.assertEqual(result["elements"], [])

    def test_string_false_does_not_mark_feed_as_ended(self):
        result = _validate_observation({
            "scene": "shorts_feed",
            "feed_end": "false",
            "elements": [],
        })
        self.assertFalse(result["feed_end"])

    def test_non_finite_confidence_is_dropped(self):
        result = _validate_observation({
            "scene": "shorts_feed",
            "elements": [{
                "role": "like_button",
                "state": "unliked",
                "bbox": [1, 1, 5, 5],
                "confidence": float("nan"),
            }],
        })
        self.assertEqual(result["elements"], [])

    def test_caps_number_of_elements(self):
        result = _validate_observation({
            "scene": "other",
            "elements": [
                {"role": "other", "state": "unknown", "bbox": [i, 0, i + 1, 1]}
                for i in range(40)
            ],
        })
        self.assertEqual(len(result["elements"]), 30)


if __name__ == "__main__":
    unittest.main()
