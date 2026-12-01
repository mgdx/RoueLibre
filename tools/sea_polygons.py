#!/usr/bin/env python3
"""The sea, cut to a city's box, for the base map's water layer (SPEC.md §4.2).

OpenStreetMap has no sea polygon. The sea exists there only as the
``natural=coastline`` lines that run along the shore, land on their left, and
a regional extract holds those lines cut wherever the region ends: closing them
into polygons would mean guessing on which side of each loose end the water
lies. Without them the map of a coastal city drew the sea in the colour of the
land, the dotted municipal boundary alone marking the shore.

The water polygons of osmdata.openstreetmap.de are that work done once for the
whole planet, from the same OpenStreetMap data, every day: the coastlines
closed and filled, then split into small polygons so that a box reads only the
few it touches. The split version in WGS 84 is the one used, being the
projection tippecanoe reads. It is ODbL like everything else on the map, and
its attribution is OpenStreetMap's.

The file is a planet-wide download of some nine hundred megabytes, fetched once
by ``generate_all.sh`` and kept in ``data/osm/`` like the Geofabrik extracts.
What reaches a city's tiles is only what lies inside its box: an inland box
gets nothing, and its tiles come out as they were.

Usage:
    python3 tools/sea_polygons.py --list-coastal
        names the networks whose box reaches the sea, which are the ones whose
        base map changes when the sea is drawn
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

from osgeo import gdal, ogr

from city_config import BoundingBox, CityConfig

gdal.UseExceptions()

TOOLS_DIR = Path(__file__).resolve().parent
REPO_ROOT = TOOLS_DIR.parent
CITIES_DIR = REPO_ROOT / "config" / "cities"

WATER_POLYGONS_URL = (
    "https://osmdata.openstreetmap.de/download/water-polygons-split-4326.zip"
)
DEFAULT_WATER_POLYGONS = (
    REPO_ROOT / "data" / "osm" / "water-polygons-split-4326" / "water_polygons.shp"
)

POLYGONAL_TYPES = (ogr.wkbPolygon, ogr.wkbMultiPolygon)


class MissingWaterPolygons(RuntimeError):
    """The planet's water polygons have not been downloaded."""


def box_geometry(box: BoundingBox) -> ogr.Geometry:
    ring = ogr.Geometry(ogr.wkbLinearRing)
    for longitude, latitude in (
        (box.west, box.south), (box.east, box.south), (box.east, box.north),
        (box.west, box.north), (box.west, box.south),
    ):
        ring.AddPoint_2D(longitude, latitude)
    polygon = ogr.Geometry(ogr.wkbPolygon)
    polygon.AddGeometry(ring)
    return polygon


def polygonal_parts(geometry: ogr.Geometry | None) -> list[ogr.Geometry]:
    """The pieces of a clipped geometry that have an area.

    A sea polygon that only touches the box along its edge, or at a corner,
    clips to a line or a point. Drawn as a fill, that is nothing at all, and
    kept it would still cost a feature in every tile along that edge.
    """
    if geometry is None or geometry.IsEmpty():
        return []
    kind = ogr.GT_Flatten(geometry.GetGeometryType())
    if kind in POLYGONAL_TYPES:
        return [geometry] if geometry.GetArea() > 0 else []
    if kind == ogr.wkbGeometryCollection:
        parts: list[ogr.Geometry] = []
        for index in range(geometry.GetGeometryCount()):
            parts += polygonal_parts(geometry.GetGeometryRef(index).Clone())
        return parts
    return []


class SeaPolygons:
    """The planet's water polygons, opened once and asked box by box."""

    def __init__(self, source: Path = DEFAULT_WATER_POLYGONS) -> None:
        if not source.exists():
            raise MissingWaterPolygons(
                f"Water polygons not found: {source}\n"
                f"Download {WATER_POLYGONS_URL} and unzip it into "
                f"{source.parent.parent}, or let tools/generate_all.sh do it."
            )
        self._source = source
        self._ensure_spatial_index()
        self._dataset = ogr.Open(str(source))
        self._layer = self._dataset.GetLayer(0)

    def _ensure_spatial_index(self) -> None:
        """Give the shapefile the index that makes a box a few reads.

        Without it every question scans the planet's 1.2 GB of shapes, which
        is half a minute for each of the 365 cities of the catalogue.
        """
        if self._source.with_suffix(".qix").exists():
            return
        dataset = ogr.Open(str(self._source), update=1)
        layer_name = dataset.GetLayer(0).GetName()
        dataset.ExecuteSQL(f'CREATE SPATIAL INDEX ON "{layer_name}"')
        dataset = None

    def within(self, box: BoundingBox) -> list[ogr.Geometry]:
        """The sea inside ``box``, clipped to it."""
        self._layer.SetSpatialFilterRect(box.west, box.south, box.east, box.north)
        frame = box_geometry(box)
        parts: list[ogr.Geometry] = []
        try:
            for feature in self._layer:
                geometry = feature.GetGeometryRef()
                if geometry is not None:
                    parts += polygonal_parts(geometry.Intersection(frame))
        finally:
            self._layer.SetSpatialFilter(None)
        return parts

    def reaches(self, box: BoundingBox) -> bool:
        return bool(self.within(box))


def append_sea(exported: Path, sea: SeaPolygons, box: BoundingBox) -> int:
    """Add the sea inside ``box`` to a layer exported by osmium.

    The records are written the way osmium writes its own — a GeoJSON Text
    Sequence, each record prefixed with the RS character — and carry no
    property: the sea has no name on the map, and the style fills the layer
    without reading any.
    """
    parts = sea.within(box)
    with exported.open("a", encoding="utf-8") as sink:
        for geometry in parts:
            record = {
                "type": "Feature",
                "geometry": json.loads(geometry.ExportToJson()),
                "properties": {},
            }
            sink.write("\x1e" + json.dumps(record) + "\n")
    return len(parts)


def coastal_networks(sea: SeaPolygons, cities_dir: Path = CITIES_DIR) -> list[str]:
    """The networks whose reference box reaches the sea."""
    coastal = []
    for path in sorted(cities_dir.glob("*.json")):
        config = CityConfig.load(path)
        if sea.reaches(config.bounding_box):
            coastal.append(config.network_id)
    return coastal


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawTextHelpFormatter)
    parser.add_argument("--list-coastal", action="store_true", required=True,
                        help="print the networks whose box reaches the sea")
    parser.add_argument("--water-polygons", type=Path,
                        default=DEFAULT_WATER_POLYGONS)
    parser.add_argument("--cities-dir", type=Path, default=CITIES_DIR)
    arguments = parser.parse_args()
    try:
        sea = SeaPolygons(arguments.water_polygons)
    except MissingWaterPolygons as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    for network in coastal_networks(sea, arguments.cities_dir):
        print(network)
    return 0


if __name__ == "__main__":
    sys.exit(main())
