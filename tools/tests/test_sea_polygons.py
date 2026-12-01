"""The sea reaches a city's tiles cut to its box, and an inland box gets none.

The planet's water polygons are a download of nine hundred megabytes, which no
test may need. Each test therefore writes a shapefile of its own, a handful of
squares standing for the sea, and asks of it what the tiles builder asks of
the real one.
"""

from __future__ import annotations

import json
import shutil
import tempfile
import unittest
from pathlib import Path

from osgeo import ogr, osr

from city_config import BoundingBox
from sea_polygons import (
    MissingWaterPolygons,
    SeaPolygons,
    append_sea,
    coastal_networks,
)

CITIES_DIR = Path(__file__).resolve().parents[2] / "config" / "cities"

# A sea east of longitude 0, from 10°S to 10°N, split in two the way the real
# file is split: two squares sharing an edge along the equator.
SEA_SQUARES = [
    (0.0, -10.0, 10.0, 0.0),
    (0.0, 0.0, 10.0, 10.0),
]


def square(west: float, south: float, east: float, north: float) -> ogr.Geometry:
    return ogr.CreateGeometryFromWkt(
        f"POLYGON(({west} {south},{east} {south},{east} {north},"
        f"{west} {north},{west} {south}))"
    )


def write_sea(directory: Path, squares: list[tuple]) -> Path:
    path = directory / "water_polygons.shp"
    driver = ogr.GetDriverByName("ESRI Shapefile")
    dataset = driver.CreateDataSource(str(path))
    wgs84 = osr.SpatialReference()
    wgs84.ImportFromEPSG(4326)
    layer = dataset.CreateLayer("water_polygons", wgs84, ogr.wkbPolygon)
    layer.CreateField(ogr.FieldDefn("x", ogr.OFTInteger))
    for bounds in squares:
        feature = ogr.Feature(layer.GetLayerDefn())
        feature.SetGeometry(square(*bounds))
        layer.CreateFeature(feature)
    dataset = None
    return path


def area(geometries: list[ogr.Geometry]) -> float:
    return sum(geometry.GetArea() for geometry in geometries)


class SeaPolygonsTest(unittest.TestCase):

    def setUp(self) -> None:
        self.directory = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.directory)
        self.sea = SeaPolygons(write_sea(self.directory, SEA_SQUARES))

    def test_an_inland_box_gets_no_sea(self) -> None:
        inland = BoundingBox(south=1.0, west=-3.0, north=2.0, east=-1.0)
        self.assertEqual([], self.sea.within(inland))
        self.assertFalse(self.sea.reaches(inland))

    def test_a_coastal_box_gets_the_sea_cut_to_it(self) -> None:
        coast = BoundingBox(south=1.0, west=-1.0, north=2.0, east=1.0)
        parts = self.sea.within(coast)
        self.assertTrue(self.sea.reaches(coast))
        self.assertAlmostEqual(1.0, area(parts))
        for part in parts:
            west, east, south, north = part.GetEnvelope()
            self.assertGreaterEqual(west, coast.west)
            self.assertLessEqual(east, coast.east)
            self.assertGreaterEqual(south, coast.south)
            self.assertLessEqual(north, coast.north)

    def test_a_box_across_two_pieces_takes_both(self) -> None:
        offshore = BoundingBox(south=-1.0, west=2.0, north=1.0, east=3.0)
        self.assertAlmostEqual(2.0, area(self.sea.within(offshore)))

    def test_a_box_only_touching_the_shore_gets_no_sea(self) -> None:
        # Sharing the coastline as an edge clips to a line, which has no area
        # to fill: it is land.
        along = BoundingBox(south=1.0, west=-2.0, north=2.0, east=0.0)
        self.assertEqual([], self.sea.within(along))
        corner = BoundingBox(south=10.0, west=-1.0, north=11.0, east=0.0)
        self.assertEqual([], self.sea.within(corner))

    def test_a_question_leaves_no_filter_behind(self) -> None:
        self.sea.within(BoundingBox(south=1.0, west=-3.0, north=2.0, east=-1.0))
        coast = BoundingBox(south=1.0, west=-1.0, north=2.0, east=1.0)
        self.assertAlmostEqual(1.0, area(self.sea.within(coast)))

    def test_the_sea_is_appended_to_the_layer_as_osmium_writes_it(self) -> None:
        exported = self.directory / "water.geojsonseq"
        lake = '\x1e{"type":"Feature","geometry":null,"properties":{"name":"Lac"}}\n'
        exported.write_text(lake, encoding="utf-8")
        coast = BoundingBox(south=1.0, west=-1.0, north=2.0, east=1.0)

        count = append_sea(exported, self.sea, coast)

        # Not splitlines(): it takes the RS character for a line break too.
        lines = exported.read_text(encoding="utf-8").rstrip("\n").split("\n")
        self.assertEqual(1, count)
        self.assertEqual(lake.rstrip("\n"), lines[0])
        self.assertEqual(2, len(lines))
        self.assertTrue(lines[1].startswith("\x1e"))
        record = json.loads(lines[1].lstrip("\x1e"))
        self.assertEqual({}, record["properties"])
        self.assertEqual("Polygon", record["geometry"]["type"])

    def test_an_inland_layer_is_left_byte_for_byte_as_it_was(self) -> None:
        exported = self.directory / "water.geojsonseq"
        exported.write_text('\x1e{"type":"Feature"}\n', encoding="utf-8")
        before = exported.read_bytes()
        inland = BoundingBox(south=1.0, west=-3.0, north=2.0, east=-1.0)

        self.assertEqual(0, append_sea(exported, self.sea, inland))
        self.assertEqual(before, exported.read_bytes())

    def test_a_missing_download_says_where_to_get_it(self) -> None:
        with self.assertRaises(MissingWaterPolygons) as raised:
            SeaPolygons(self.directory / "absent" / "water_polygons.shp")
        self.assertIn("osmdata.openstreetmap.de", str(raised.exception))


class CoastalNetworksTest(unittest.TestCase):
    """The list of the cities to regenerate is read off their own boxes."""

    def test_only_the_networks_whose_box_reaches_the_sea_are_named(self) -> None:
        directory = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, directory)
        cities = directory / "cities"
        cities.mkdir()
        for name in ("roquetas-de-mar.json", "sevilla.json"):
            shutil.copy(CITIES_DIR / name, cities / name)
        # A sea south of 36.75°N between 3°W and 2°W: Roquetas's box dips into
        # it, Seville's lies two hundred kilometres away.
        sea = SeaPolygons(write_sea(directory, [(-3.0, 36.0, -2.0, 36.75)]))

        self.assertEqual(["roquebike"], coastal_networks(sea, cities))


if __name__ == "__main__":
    unittest.main()
