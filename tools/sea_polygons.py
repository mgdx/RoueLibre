#!/usr/bin/env python3
"""The sea, for the base map's water layer (SPEC.md §4.2).

OpenStreetMap has no sea polygon. The sea exists there only as the
``natural=coastline`` lines that run along the shore, land on their left, and
a regional extract holds those lines cut wherever the region ends: closing them
into polygons would mean guessing on which side of each loose end the water
lies. Without them the map of a coastal city drew the sea in the colour of the
land, the dotted municipal boundary alone marking the shore.

The water polygons of osmdata.openstreetmap.de are that work done once for the
whole planet, from the same OpenStreetMap data: the coastlines closed and
filled, then split along a grid into some fifty thousand pieces so that a box
reads only the few it touches. The split version in WGS 84 is the one used,
being the projection tippecanoe reads. It is ODbL like everything else on the
map, and its attribution is OpenStreetMap's.

This module only **selects** the pieces a box holds sea from, and hands them to
tippecanoe whole: cutting them to the box is what tippecanoe's
``--clip-bounding-box`` already does for every layer, and a piece reduced to a
line along the box's edge comes out of it with no area and is dropped. The
shapefile is read by hand — the format is a fixed binary layout, and reading
the few records a box needs takes the standard library alone.

The file is a planet-wide download of some nine hundred megabytes, fetched once
by ``generate_all.sh`` and kept in ``data/osm/`` like the Geofabrik extracts.
An inland box gets nothing from it, and its tiles come out as they were.

Usage:
    python3 tools/sea_polygons.py --list-coastal
        the networks whose box reaches the sea: the ones whose base map
        changes when the sea is drawn
    python3 tools/sea_polygons.py --url
        where the water polygons are downloaded from
    python3 tools/sea_polygons.py --data-date
        the date of the OpenStreetMap data they were made from
"""

from __future__ import annotations

import argparse
import json
import re
import struct
import sys
from dataclasses import dataclass
from pathlib import Path

from city_config import BoundingBox, CityConfig

TOOLS_DIR = Path(__file__).resolve().parent
REPO_ROOT = TOOLS_DIR.parent
CITIES_DIR = REPO_ROOT / "config" / "cities"

WATER_POLYGONS_URL = (
    "https://osmdata.openstreetmap.de/download/water-polygons-split-4326.zip"
)
DEFAULT_WATER_POLYGONS = (
    REPO_ROOT / "data" / "osm" / "water-polygons-split-4326" / "water_polygons.shp"
)

# The shapefile layout (ESRI white paper, July 1998): a 100-byte file header;
# in the .shx, one 8-byte big-endian (offset, length) pair per record, both in
# 16-bit words; in the .shp, each record's 8-byte header followed by its shape,
# little-endian. A polygon is type 5: its bounding box, then its rings.
FILE_HEADER_BYTES = 100
RECORD_HEADER_BYTES = 8
POLYGON = 5

# Below this, in square degrees — a few square centimetres — what a box holds
# of a piece is rounding left by clipping along a shared edge, not water.
NO_AREA = 1e-12

Point = tuple[float, float]
Ring = list[Point]


class WaterPolygonsError(RuntimeError):
    """The water polygons cannot be used: missing, or not what they should be."""


class MissingWaterPolygons(WaterPolygonsError):
    """The planet's water polygons have not been downloaded."""


@dataclass(frozen=True)
class Envelope:
    """A record's bounding rectangle, as the shapefile stores it."""

    west: float
    south: float
    east: float
    north: float

    def meets(self, box: BoundingBox) -> bool:
        return (self.west < box.east and self.east > box.west
                and self.south < box.north and self.north > box.south)


def signed_area(ring: Ring) -> float:
    """Shoelace area of a ring, positive when it runs counter-clockwise."""
    total = 0.0
    for (x1, y1), (x2, y2) in zip(ring, ring[1:] + ring[:1]):
        total += x1 * y2 - x2 * y1
    return total / 2.0


def clip_ring(ring: Ring, box: BoundingBox) -> Ring:
    """Sutherland–Hodgman against the box, one side after the other.

    The box being convex, the ring that comes out encloses exactly the part of
    the original inside it — possibly with zero-width spurs where a concave
    ring left and re-entered, which carry no area and so change nothing below.
    """
    sides = (
        (lambda p: p[0] >= box.west, lambda a, b: _at_x(a, b, box.west)),
        (lambda p: p[0] <= box.east, lambda a, b: _at_x(a, b, box.east)),
        (lambda p: p[1] >= box.south, lambda a, b: _at_y(a, b, box.south)),
        (lambda p: p[1] <= box.north, lambda a, b: _at_y(a, b, box.north)),
    )
    output = ring
    for inside, crossing in sides:
        points, output = output, []
        if not points:
            break
        previous = points[-1]
        for point in points:
            if inside(point):
                if not inside(previous):
                    output.append(crossing(previous, point))
                output.append(point)
            elif inside(previous):
                output.append(crossing(previous, point))
            previous = point
    return output


def _at_x(a: Point, b: Point, x: float) -> Point:
    return x, a[1] + (b[1] - a[1]) * (x - a[0]) / (b[0] - a[0])


def _at_y(a: Point, b: Point, y: float) -> Point:
    return a[0] + (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]), y


def area_inside(rings: list[Ring], box: BoundingBox) -> float:
    """The area of a shapefile polygon that lies inside the box.

    Shapefile outer rings run clockwise and holes counter-clockwise, so the
    signed areas of the clipped rings add up to the sea minus its islands,
    negated.
    """
    return -sum(signed_area(clip_ring(ring, box)) for ring in rings)


def as_geojson(rings: list[Ring]) -> dict:
    """A shapefile polygon as a GeoJSON geometry, holes kept.

    Every clockwise ring opens a polygon of its own and each hole goes to the
    outer ring that contains it — the format does not promise the holes follow
    their outer ring. The rings are reversed on the way to the right-hand rule
    of RFC 7946: outer counter-clockwise, holes clockwise.
    """
    outers = [ring for ring in rings if signed_area(ring) < 0]
    holes = [ring for ring in rings if signed_area(ring) > 0]
    polygons: list[list[Ring]] = [[outer[::-1]] for outer in outers]
    for hole in holes:
        owner = next(
            (index for index, outer in enumerate(outers)
             if _contains(outer, hole[0])),
            None,
        )
        if owner is None:
            # Dropped, it would fill an island with sea; kept as an outer
            # ring, it would draw a patch of water on land. Neither is a map.
            raise WaterPolygonsError(
                f"A hole starting at {hole[0]} lies in no outer ring of its "
                "record: the water polygons are damaged."
            )
        polygons[owner].append(hole[::-1])

    def coordinates(polygon: list[Ring]) -> list:
        return [[list(point) for point in ring] for ring in polygon]

    if len(polygons) == 1:
        return {"type": "Polygon", "coordinates": coordinates(polygons[0])}
    return {"type": "MultiPolygon",
            "coordinates": [coordinates(polygon) for polygon in polygons]}


def _contains(ring: Ring, point: Point) -> bool:
    """Even-odd test: does a horizontal ray from the point cross the ring an
    odd number of times?"""
    x, y = point
    inside = False
    for (x1, y1), (x2, y2) in zip(ring, ring[1:] + ring[:1]):
        if (y1 > y) != (y2 > y) and x < x1 + (x2 - x1) * (y - y1) / (y2 - y1):
            inside = not inside
    return inside


class SeaPolygons:
    """The planet's water polygons, their record envelopes read once."""

    def __init__(self, source: Path = DEFAULT_WATER_POLYGONS) -> None:
        index = source.with_suffix(".shx")
        if not source.exists() or not index.exists():
            raise MissingWaterPolygons(
                f"Water polygons not found: {source}\n"
                f"Download {WATER_POLYGONS_URL} and unzip it into "
                f"{source.parent.parent}, or let tools/generate_all.sh do it."
            )
        self._source = source
        self._records = self._read_envelopes(index)

    def _read_envelopes(self, index: Path) -> list[tuple[int, Envelope]]:
        """Each record's offset and bounding rectangle.

        Fifty thousand seeks into the .shp, a fraction of a second, against
        the twelve hundred megabytes of reading every shape whole.
        """
        offsets = index.read_bytes()[FILE_HEADER_BYTES:]
        records = []
        with self._source.open("rb") as shapes:
            # The file header names the one shape type every record holds.
            # Anything but polygons is another file under the expected name,
            # and reading its records as rings would draw nonsense.
            shapes.seek(32)
            (file_type,) = struct.unpack("<i", shapes.read(4))
            if file_type != POLYGON:
                raise WaterPolygonsError(
                    f"{self._source} holds shapes of type {file_type}, "
                    f"not polygons (type {POLYGON})."
                )
            for (offset_words, _) in struct.iter_unpack(">ii", offsets):
                shapes.seek(offset_words * 2 + RECORD_HEADER_BYTES)
                header = shapes.read(36)
                shape_type, west, south, east, north = struct.unpack("<i4d", header)
                # A polygon file may still hold null records, which have no
                # rectangle to read.
                if shape_type == POLYGON:
                    records.append((offset_words * 2, Envelope(west, south, east, north)))
        return records

    def _rings(self, shapes, offset: int) -> list[Ring]:
        shapes.seek(offset + RECORD_HEADER_BYTES + 36)
        part_count, point_count = struct.unpack("<2i", shapes.read(8))
        starts = list(struct.unpack(f"<{part_count}i", shapes.read(4 * part_count)))
        flat = struct.unpack(f"<{2 * point_count}d", shapes.read(16 * point_count))
        points = list(zip(flat[0::2], flat[1::2]))
        ends = starts[1:] + [point_count]
        # A shapefile ring repeats its first point at its end, as GeoJSON
        # wants it to: the rings pass through as they are.
        return [points[start:end] for start, end in zip(starts, ends)]

    def within(self, box: BoundingBox) -> list[dict]:
        """The pieces holding sea inside ``box``, as GeoJSON geometries.

        Whole, not cut to the box: tippecanoe clips them with everything
        else. A piece whose envelope meets the box but whose water does not —
        the grid cells reach inland wherever the coast bends — is left out.
        """
        return [as_geojson(rings) for rings in self._pieces(box)]

    def reaches(self, box: BoundingBox) -> bool:
        """Whether any sea at all lies inside ``box``.

        Stops at the first piece holding some: an ocean city's box may meet
        dozens, and the answer is the same after the first.
        """
        return next(self._pieces(box), None) is not None

    def _pieces(self, box: BoundingBox):
        """The rings of each record holding water inside ``box``, lazily."""
        with self._source.open("rb") as shapes:
            for offset, envelope in self._records:
                if not envelope.meets(box):
                    continue
                rings = self._rings(shapes, offset)
                if area_inside(rings, box) > NO_AREA:
                    yield rings

    def data_date(self) -> str | None:
        """The date of the OpenStreetMap data the polygons were made from.

        Read from the README.txt the archive ships beside the shapefile, in
        the one sentence it states it: "Date of the data used is …".
        """
        readme = self._source.parent / "README.txt"
        if not readme.exists():
            return None
        found = re.search(r"Date of the data used is (\S+)",
                          readme.read_text(encoding="utf-8", errors="replace"))
        return found.group(1) if found else None


def write_sea(output: Path, sea: SeaPolygons, box: BoundingBox) -> int:
    """Write the sea inside ``box`` as a layer file of its own.

    Its own file, not appended to the water osmium exports, because tippecanoe
    must build it apart: see ``build_zoom_group`` in build_tiles.py. The
    records are written the way osmium writes its own — a GeoJSON Text
    Sequence, each record prefixed with the RS character — and carry no
    property: the sea has no name on the map, and the style fills the layer
    without reading any. Returns how many pieces were written.
    """
    pieces = sea.within(box)
    with output.open("w", encoding="utf-8") as sink:
        for geometry in pieces:
            record = {"type": "Feature", "geometry": geometry, "properties": {}}
            sink.write("\x1e" + json.dumps(record) + "\n")
    return len(pieces)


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
    action = parser.add_mutually_exclusive_group(required=True)
    action.add_argument("--list-coastal", action="store_true",
                        help="print the networks whose box reaches the sea")
    action.add_argument("--url", action="store_true",
                        help="print where the water polygons are downloaded from")
    action.add_argument("--data-date", action="store_true",
                        help="print the date of the data they were made from")
    parser.add_argument("--water-polygons", type=Path,
                        default=DEFAULT_WATER_POLYGONS)
    parser.add_argument("--cities-dir", type=Path, default=CITIES_DIR)
    arguments = parser.parse_args()
    if arguments.url:
        print(WATER_POLYGONS_URL)
        return 0
    try:
        sea = SeaPolygons(arguments.water_polygons)
    except WaterPolygonsError as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    if arguments.data_date:
        print(sea.data_date() or "unknown")
        return 0
    for network in coastal_networks(sea, arguments.cities_dir):
        print(network)
    return 0


if __name__ == "__main__":
    sys.exit(main())
