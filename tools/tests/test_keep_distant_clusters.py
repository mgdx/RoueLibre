"""The configurations that keep the clusters the outlying rule sets aside (§4).

The key is written by hand, and only where the owner decided a network's far
stations are its own: BreizhGo, for its three stations in Ille-et-Vilaine. A key
spelled wrongly is silently ignored, and one typed as a string would read as
true — both are what these tests are for.
"""

from __future__ import annotations

import json
import unittest
from pathlib import Path

from city_config import CityConfig

CITIES = Path(__file__).resolve().parents[2] / "config" / "cities"

KEY = "keepDistantClusters"


class ConfiguredDistantClusters(unittest.TestCase):

    def test_breizhgo_keeps_its_distant_clusters(self) -> None:
        document = json.loads((CITIES / "quimper.json").read_text(encoding="utf-8"))
        self.assertIs(True, document["boundingBox"][KEY])
        self.assertTrue(CityConfig.load(CITIES / "quimper.json").keeps_distant_clusters)

    def test_no_other_city_carries_the_key(self) -> None:
        for path in sorted(CITIES.glob("*.json")):
            if path.name == "quimper.json":
                continue
            document = json.loads(path.read_text(encoding="utf-8"))
            self.assertNotIn(KEY, document["boundingBox"], path.name)

    def test_no_city_carries_a_misspelt_key(self) -> None:
        for path in sorted(CITIES.glob("*.json")):
            document = json.loads(path.read_text(encoding="utf-8"))
            for key in document["boundingBox"]:
                if key.lower().startswith("keepdistant"):
                    self.assertEqual(KEY, key, path.name)


class ReadDistantClusters(unittest.TestCase):

    def config(self, box: dict) -> CityConfig:
        return CityConfig(Path("x.json"), {"boundingBox": box})

    def test_an_absent_key_keeps_nothing(self) -> None:
        self.assertFalse(self.config({}).keeps_distant_clusters)

    def test_an_explicit_false_keeps_nothing(self) -> None:
        self.assertFalse(self.config({KEY: False}).keeps_distant_clusters)

    def test_a_string_is_refused(self) -> None:
        with self.assertRaises(ValueError):
            self.config({KEY: "false"}).keeps_distant_clusters

    def test_a_number_is_refused(self) -> None:
        with self.assertRaises(ValueError):
            self.config({KEY: 1}).keeps_distant_clusters


if __name__ == "__main__":
    unittest.main()
