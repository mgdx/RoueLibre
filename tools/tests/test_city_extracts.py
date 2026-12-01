"""Every city served must name the extracts its whole box is cut from (§4).

This is the guard rail Washington went through. Its configuration named
Maryland and Virginia, and its box holds a third extract, the District of
Columbia — where four of its eight sampled stations stand. The tiles, the
routing graph and the addresses are all cut from the same merge of extracts,
so the district came out of the three of them at once: an empty map, no route
and no address over the centre of the city, on a build where nothing had
failed.

What lets that happen is that the two are computed apart. A box is recomputed
from the live feed on every regeneration; the extracts were derived once, from
the box a survey held days earlier. The test asks of the file what nothing else
asks: are these extracts the ones THIS box reaches?

It needs Geofabrik's index of extracts, which is a download, and the tests go
out on no network. So it runs when the index is already in `data/cache` — on
the machine that generates the data, which is the one where a configuration is
written — and is skipped elsewhere. Running it is a matter of:

    python3 -c "import sys; sys.path.insert(0, 'tools'); \
                from discover_networks import Extracts; Extracts.download()"
"""

from __future__ import annotations

import json
import unittest
from pathlib import Path

from discover_networks import CACHE_DIR, Extracts

CITIES_DIRECTORY = Path(__file__).resolve().parent.parent.parent / "config" / "cities"
INDEX_CACHE = CACHE_DIR / "geofabrik-index.json"


@unittest.skipUnless(
    INDEX_CACHE.is_file(), f"Geofabrik's index of extracts is not in {CACHE_DIR}"
)
class CityExtractsTest(unittest.TestCase):
    """The OpenStreetMap extracts the shipped configurations are cut from."""

    @classmethod
    def setUpClass(cls) -> None:
        index = json.loads(INDEX_CACHE.read_text(encoding="utf-8"))
        cls.extracts = Extracts(index["features"])

    def test_every_extract_the_box_reaches_is_named(self) -> None:
        """An extract left out is a hole of its own shape in all three datasets."""
        for path in sorted(CITIES_DIRECTORY.glob("*.json")):
            document = json.loads(path.read_text(encoding="utf-8"))
            box = document.get("boundingBox") or {}
            if box.get("south") is None:
                continue
            with self.subTest(city=path.stem):
                # Compared by identity, not by spelling: a configuration
                # written before Geofabrik gave every extract a directory of
                # its own names the same file under its former path.
                named = {
                    Extracts.identity(region)
                    for region in document.get("dataSources", {}).get("osmRegions", [])
                }
                reached = {Extracts.identity(region) for region in self.extracts.for_box(box)}
                # Named and not reached is waste, not a hole: a box that has
                # shrunk leaves its old extracts behind, and they cost a
                # download rather than a blank map. Only the missing ones fail.
                self.assertFalse(
                    reached - named,
                    f"the box reaches {sorted(reached - named)}, which "
                    f"{path.name} does not name — re-run "
                    f"python3 tools/add_city.py --refresh-sources",
                )


def square_extract(path: str, west: float, south: float, side: float) -> dict:
    """One feature of Geofabrik's index, as the index writes it."""
    ring = [
        [west, south], [west + side, south], [west + side, south + side],
        [west, south + side], [west, south],
    ]
    return {
        "properties": {
            "name": path.rsplit("/", 1)[-1],
            "urls": {"pbf": f"https://download.geofabrik.de/{path}-latest.osm.pbf"},
        },
        "geometry": {"type": "Polygon", "coordinates": [ring]},
    }


class GeofabrikLayoutTest(unittest.TestCase):
    """Geofabrik gave every extract a directory of its own, in late 2026.

    `europe/france/bretagne-latest.osm.pbf` became
    `europe/france/bretagne/bretagne-latest.osm.pbf`, the old address
    redirecting to the new. The configurations named the old form, the index
    began answering with the new one, and the guard rail above took every
    city for one missing all its extracts — 362 of them at once.
    """

    # A country, and one region of it small enough not to make it a bundle.
    COUNTRY = (0.0, 0.0, 10.0)
    REGION = (0.0, 0.0, 1.0)
    # Straddling the region's eastern edge: half of it in the region, half in
    # the country alone.
    BOX = {"south": 0.25, "west": 0.5, "north": 0.75, "east": 1.5}

    def extracts(self, country: str, region: str) -> Extracts:
        return Extracts([
            square_extract(country, *self.COUNTRY),
            square_extract(region, *self.REGION),
        ])

    def test_both_layouts_name_the_same_extract(self) -> None:
        self.assertEqual(
            Extracts.identity("europe/france/bretagne"),
            Extracts.identity("europe/france/bretagne/bretagne"),
        )
        self.assertEqual(
            Extracts.identity("europe/germany/baden-wuerttemberg/freiburg-regbez"),
            Extracts.identity(
                "europe/germany/baden-wuerttemberg/freiburg-regbez/freiburg-regbez"
            ),
        )
        self.assertEqual(Extracts.identity("europe"), Extracts.identity("europe/europe"))

    def test_distinct_extracts_keep_distinct_identities(self) -> None:
        self.assertNotEqual(
            Extracts.identity("europe/france/france"),
            Extracts.identity("europe/france/bretagne/bretagne"),
        )
        self.assertNotEqual(
            Extracts.identity("north-america/us/illinois/illinois"),
            Extracts.identity("north-america/us/indiana/indiana"),
        )

    def test_a_configuration_in_the_old_layout_names_what_the_new_index_reaches(self) -> None:
        reached = self.extracts("europe/neverland/neverland", "europe/neverland/north/north")
        named = {"europe/neverland/north"}
        self.assertEqual(
            set(),
            {Extracts.identity(path) for path in reached.for_box(self.BOX)}
            - {Extracts.identity(path) for path in named},
        )

    def test_the_ancestor_of_a_chosen_extract_is_left_out_in_either_layout(self) -> None:
        """The United States beside Illinois: ten gigabytes for Chicago."""
        for country, region in (
            ("europe/neverland", "europe/neverland/north"),
            ("europe/neverland/neverland", "europe/neverland/north/north"),
        ):
            with self.subTest(layout=region):
                self.assertEqual(
                    [region], self.extracts(country, region).for_box(self.BOX)
                )


if __name__ == "__main__":
    unittest.main()
