"""The sea reaches a city's tiles from the pieces its box holds water from.

The planet's water polygons are a download of nine hundred megabytes, which no
test may need. Each test therefore writes a shapefile of its own — a handful of
squares standing for the sea, in the very layout osmdata.openstreetmap.de
publishes — and asks of it what the tiles builder asks of the real one.
"""

from __future__ import annotations

import json
import struct
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

import build_tiles
import sea_polygons
from build_tiles import GenerationError, build_zoom_group, join_groups, open_sea
from city_config import BoundingBox
from sea_polygons import (
    MissingWaterPolygons,
    SeaPolygons,
    WaterPolygonsError,
    as_geojson,
    coastal_networks,
    signed_area,
    write_sea,
)

Ring = list[tuple[float, float]]


def clockwise(west: float, south: float, east: float, north: float) -> Ring:
    """A rectangle as a shapefile outer ring: clockwise, closed."""
    return [(west, south), (west, north), (east, north), (east, south), (west, south)]


def counter_clockwise(west: float, south: float, east: float, north: float) -> Ring:
    """A rectangle as a shapefile hole: counter-clockwise, closed."""
    return clockwise(west, south, east, north)[::-1]


def write_shapefile(path: Path, records: list[list[Ring]], file_type: int = 5) -> Path:
    """Write polygon records as an ESRI shapefile, .shp and .shx.

    The layout of the ESRI white paper of July 1998, which the reader under
    test decodes: big-endian file and record headers, little-endian shapes.
    """
    shapes = b""
    index = b""
    offset_words = 50
    for number, rings in enumerate(records, start=1):
        points = [point for ring in rings for point in ring]
        starts, start = [], 0
        for ring in rings:
            starts.append(start)
            start += len(ring)
        xs = [x for x, _ in points]
        ys = [y for _, y in points]
        content = struct.pack("<i4d2i", 5, min(xs), min(ys), max(xs), max(ys),
                              len(rings), len(points))
        content += struct.pack(f"<{len(starts)}i", *starts)
        content += b"".join(struct.pack("<2d", x, y) for x, y in points)
        shapes += struct.pack(">2i", number, len(content) // 2) + content
        index += struct.pack(">2i", offset_words, len(content) // 2)
        offset_words += (8 + len(content)) // 2

    def header(length_bytes: int) -> bytes:
        return (struct.pack(">7i", 9994, 0, 0, 0, 0, 0, length_bytes // 2)
                + struct.pack("<2i", 1000, file_type)
                + struct.pack("<8d", *([0.0] * 8)))

    path.write_bytes(header(100 + len(shapes)) + shapes)
    path.with_suffix(".shx").write_bytes(header(100 + len(index)) + index)
    return path


# A sea east of longitude 0, from 10°S to 10°N, split in two the way the real
# file is split: two squares sharing an edge along the equator.
SOUTH_PIECE = [clockwise(0.0, -10.0, 10.0, 0.0)]
NORTH_PIECE = [clockwise(0.0, 0.0, 10.0, 10.0)]

INLAND = BoundingBox(south=1.0, west=-3.0, north=2.0, east=-1.0)
COAST = BoundingBox(south=1.0, west=-1.0, north=2.0, east=1.0)


class SeaTestCase(unittest.TestCase):

    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)

    def sea(self, *records: list[Ring]) -> SeaPolygons:
        return SeaPolygons(write_shapefile(self.directory / "water_polygons.shp",
                                           list(records)))


class SelectionTest(SeaTestCase):

    def test_an_inland_box_gets_no_sea(self) -> None:
        sea = self.sea(SOUTH_PIECE, NORTH_PIECE)
        self.assertEqual([], sea.within(INLAND))
        self.assertFalse(sea.reaches(INLAND))

    def test_a_coastal_box_gets_the_piece_whole(self) -> None:
        # Whole: tippecanoe's --clip-bounding-box cuts it with everything else.
        sea = self.sea(SOUTH_PIECE, NORTH_PIECE)
        pieces = sea.within(COAST)
        self.assertTrue(sea.reaches(COAST))
        self.assertEqual(1, len(pieces))
        self.assertEqual(
            [[[0.0, 0.0], [10.0, 0.0], [10.0, 10.0], [0.0, 10.0], [0.0, 0.0]]],
            pieces[0]["coordinates"],
        )

    def test_a_box_across_two_pieces_takes_both(self) -> None:
        sea = self.sea(SOUTH_PIECE, NORTH_PIECE)
        offshore = BoundingBox(south=-1.0, west=2.0, north=1.0, east=3.0)
        self.assertEqual(2, len(sea.within(offshore)))

    def test_pieces_overlapping_slightly_are_both_kept(self) -> None:
        # The real grid overlaps its cells a little, so that no seam shows.
        sea = self.sea([clockwise(0.0, -10.0, 10.0, 0.01)],
                       [clockwise(0.0, -0.01, 10.0, 10.0)])
        across = BoundingBox(south=-1.0, west=2.0, north=1.0, east=3.0)
        self.assertEqual(2, len(sea.within(across)))

    def test_reaching_the_sea_stops_at_the_first_piece(self) -> None:
        sea = self.sea(SOUTH_PIECE, NORTH_PIECE)
        offshore = BoundingBox(south=-1.0, west=2.0, north=1.0, east=3.0)
        with mock.patch.object(sea_polygons, "area_inside",
                               wraps=sea_polygons.area_inside) as measured:
            self.assertTrue(sea.reaches(offshore))
        self.assertEqual(1, measured.call_count)

    def test_a_box_only_touching_the_shore_gets_no_sea(self) -> None:
        # Sharing the coastline as an edge leaves a line, which has no area to
        # fill: it is land.
        sea = self.sea(SOUTH_PIECE, NORTH_PIECE)
        along = BoundingBox(south=1.0, west=-2.0, north=2.0, east=0.0)
        self.assertEqual([], sea.within(along))
        corner = BoundingBox(south=10.0, west=-1.0, north=11.0, east=0.0)
        self.assertEqual([], sea.within(corner))

    def test_a_piece_whose_rectangle_alone_meets_the_box_is_left_out(self) -> None:
        # An L of water around a square of land: its bounding rectangle covers
        # the land, its water does not.
        bay = [[(0.0, 0.0), (0.0, 10.0), (10.0, 10.0), (10.0, 5.0),
                (5.0, 5.0), (5.0, 0.0), (0.0, 0.0)]]
        sea = self.sea(bay)
        land = BoundingBox(south=1.0, west=6.0, north=4.0, east=9.0)
        self.assertEqual([], sea.within(land))
        self.assertTrue(sea.reaches(BoundingBox(south=1.0, west=1.0, north=4.0,
                                                east=4.0)))


class IslandTest(SeaTestCase):

    ISLAND_SEA = [clockwise(0.0, 0.0, 10.0, 10.0), counter_clockwise(4.0, 4.0, 6.0, 6.0)]

    def test_an_island_survives_as_a_hole(self) -> None:
        sea = self.sea(self.ISLAND_SEA)
        [piece] = sea.within(BoundingBox(south=3.0, west=3.0, north=7.0, east=7.0))
        self.assertEqual("Polygon", piece["type"])
        outer, hole = piece["coordinates"]
        self.assertEqual([4.0, 4.0], sorted(hole)[0])
        # The right-hand rule of RFC 7946: outer counter-clockwise, holes
        # clockwise — the reverse of the shapefile's.
        self.assertGreater(signed_area([tuple(point) for point in outer]), 0)
        self.assertLess(signed_area([tuple(point) for point in hole]), 0)

    def test_a_box_standing_on_the_island_gets_no_sea(self) -> None:
        sea = self.sea(self.ISLAND_SEA)
        self.assertEqual([], sea.within(BoundingBox(south=4.5, west=4.5,
                                                    north=5.5, east=5.5)))

    def test_holes_go_to_the_outer_ring_holding_them(self) -> None:
        # A record of two polygons whose hole is written first: the format does
        # not promise a hole follows its own outer ring.
        rings = [counter_clockwise(14.0, 4.0, 16.0, 6.0),
                 clockwise(0.0, 0.0, 10.0, 10.0),
                 clockwise(10.0, 0.0, 20.0, 10.0)]
        geometry = as_geojson(rings)
        self.assertEqual("MultiPolygon", geometry["type"])
        first, second = geometry["coordinates"]
        self.assertEqual(1, len(first))
        self.assertEqual(2, len(second))


    def test_a_hole_in_no_outer_ring_is_an_error(self) -> None:
        # Ignored, it would fill an island with sea.
        rings = [clockwise(0.0, 0.0, 10.0, 10.0), counter_clockwise(20.0, 0.0, 22.0, 2.0)]
        with self.assertRaises(WaterPolygonsError):
            as_geojson(rings)


class OutputTest(SeaTestCase):

    def test_the_sea_is_written_as_osmium_writes_a_layer(self) -> None:
        output = self.directory / "water.sea.geojsonseq"
        output.write_text("left over from an earlier run\n", encoding="utf-8")

        count = write_sea(output, self.sea(SOUTH_PIECE, NORTH_PIECE), COAST)

        # Not splitlines(): it takes the RS character for a line break too.
        lines = output.read_text(encoding="utf-8").rstrip("\n").split("\n")
        self.assertEqual(1, count)
        self.assertEqual(1, len(lines))
        self.assertTrue(lines[0].startswith("\x1e"))
        record = json.loads(lines[0].lstrip("\x1e"))
        self.assertEqual({}, record["properties"])
        self.assertEqual("Polygon", record["geometry"]["type"])

    def test_an_inland_box_writes_nothing(self) -> None:
        output = self.directory / "water.sea.geojsonseq"
        self.assertEqual(0, write_sea(output, self.sea(SOUTH_PIECE), INLAND))
        self.assertEqual("", output.read_text(encoding="utf-8"))

    def test_the_date_of_the_data_is_read_from_the_archive_readme(self) -> None:
        sea = self.sea(SOUTH_PIECE)
        self.assertIsNone(sea.data_date())
        (self.directory / "README.txt").write_text(
            "Date of the data used is 2026-11-29T10:00:00Z\n", encoding="utf-8")
        self.assertEqual("2026-11-29T10:00:00Z", sea.data_date())

    def test_a_file_of_another_shape_type_is_refused(self) -> None:
        # Type 3 is polylines: the coastlines file, say, under the wrong name.
        path = write_shapefile(self.directory / "water_polygons.shp",
                               [SOUTH_PIECE], file_type=3)
        with self.assertRaises(WaterPolygonsError):
            SeaPolygons(path)

    def test_a_missing_download_says_where_to_get_it(self) -> None:
        with self.assertRaises(MissingWaterPolygons) as raised:
            SeaPolygons(self.directory / "absent" / "water_polygons.shp")
        self.assertIn("osmdata.openstreetmap.de", str(raised.exception))


class CoastalNetworksTest(SeaTestCase):
    """The list of the cities to regenerate is read off their own boxes."""

    def write_city(self, network: str, box: BoundingBox) -> None:
        cities = self.directory / "cities"
        cities.mkdir(exist_ok=True)
        (cities / f"{network}.json").write_text(json.dumps({
            "network": {"id": network},
            "boundingBox": {"south": box.south, "west": box.west,
                            "north": box.north, "east": box.east},
        }), encoding="utf-8")

    def test_only_the_networks_whose_box_reaches_the_sea_are_named(self) -> None:
        self.write_city("harbour", COAST)
        self.write_city("hills", INLAND)
        sea = self.sea(SOUTH_PIECE, NORTH_PIECE)
        self.assertEqual(["harbour"], coastal_networks(sea, self.directory / "cities"))


class BuildTilesTest(SeaTestCase):
    """What build_tiles.py does with the sea before it cuts anything."""

    def test_a_missing_download_stops_the_run_as_a_generation_error(self) -> None:
        layers = {"water": {"includeSea": True}, "road": {}}
        with self.assertRaises(GenerationError):
            open_sea(layers, self.directory / "absent" / "water_polygons.shp")

    def test_the_sea_is_not_opened_when_no_layer_draws_it(self) -> None:
        # The path does not exist: opening it would raise.
        layers = {"road": {}, "water": {"includeSea": False}}
        self.assertIsNone(open_sea(layers, self.directory / "absent" / "x.shp"))

    def tippecanoe_command(self, thin: bool) -> list[str]:
        with mock.patch.object(build_tiles, "run") as run:
            build_zoom_group(10, [("water", Path("water.sea.geojsonseq"))], 16,
                             {"water": {"minZoom": 10}}, COAST, self.directory,
                             thin=thin)
        return run.call_args.args[0]

    def test_the_sea_pass_is_never_thinned(self) -> None:
        command = self.tippecanoe_command(thin=False)
        self.assertNotIn("--drop-densest-as-needed", command)
        self.assertNotIn("--extend-zooms-if-still-dropping", command)
        self.assertIn("water:water.sea.geojsonseq", command)
        self.assertIn("--clip-bounding-box", command)

    def test_the_other_groups_still_are(self) -> None:
        self.assertIn("--drop-densest-as-needed", self.tippecanoe_command(thin=True))


class JoinTest(unittest.TestCase):
    """tile-join exits successfully having left a tile out: that is a failure."""

    def join(self, stderr: str) -> None:
        with tempfile.TemporaryDirectory() as directory, \
                mock.patch.object(build_tiles, "run",
                                  return_value=SimpleNamespace(stderr=stderr)):
            join_groups([Path("group-z10.mbtiles")], Path(directory) / "tiles.mbtiles")

    def test_a_skipped_tile_fails_the_run(self) -> None:
        with self.assertRaises(GenerationError) as raised:
            self.join("Tile 10/504/399 size is 612345, >500000. Skipping this tile.\n")
        self.assertIn("10/504/399", str(raised.exception))

    def test_a_clean_join_passes(self) -> None:
        self.join("")


if __name__ == "__main__":
    unittest.main()
