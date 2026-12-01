#!/usr/bin/env python3
"""Bring back the published manifest of every city not generated here (SPEC.md §4.4).

``publish_data.py`` deletes and re-creates the index release, and the manifests
it puts there are the ones it finds in ``data/out/<network>/manifest.json``.
Nobody keeps the data of some 365 conurbations on one disk: after regenerating
a handful of them, publishing the index from that ``data/out`` alone would take
every other city's manifest offline, and with it the only way a phone has of
downloading that city. ``build_catalogue.py`` reads the same directory, and a
city missing from it loses its size in the catalogue.

This tool fills the gap from what is online. For each configured city with no
local manifest it downloads the one the application itself reads — the
``dataRelease.manifestUrl`` of its configuration — checks that it is a manifest
of that network, and writes it where the other tools look. The heavy files it
describes stay online, where they already are: ``publish_data.py`` recognises a
manifest without its files and neither restamps it nor sends anything for it.

**A local manifest is never overwritten.** It belongs to a city regenerated
here, and is the newer of the two by construction.

A city never published answers 404; it is reported and the others carry on. Any
other failure to reach the host stops the tool, because carrying on would only
report the same outage 365 times and leave half a ``data/out`` behind.

Usage:
    python3 tools/fetch_manifests.py [--dry-run] [--network ID]...
                                     [--data-dir PATH] [--cities-dir PATH]
"""

from __future__ import annotations

import argparse
import json
import sys
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent
REPO_ROOT = TOOLS_DIR.parent
DEFAULT_CITIES_DIR = REPO_ROOT / "config" / "cities"
DEFAULT_DATA_DIR = REPO_ROOT / "data" / "out"
USER_AGENT = "RoueLibre-tools/1.0 (+https://github.com/mgdx/RoueLibre)"
NETWORK_TIMEOUT_SECONDS = 60

# Used only when a configuration names no manifest URL. It is the rule
# add_city.py writes into every configuration and the one publish_data.py
# verifies against: the index release is the newest, so "latest" reaches it.
FALLBACK_MANIFEST_URL = (
    "https://github.com/mgdx/RoueLibre-data/releases/latest/download/manifest-{id}.json"
)

# What build_manifest.py writes, and what the application and publish_data.py
# read: a manifest missing one of these is not worth a place in data/out.
REQUIRED_FIELDS = ("formatVersion", "releaseTag", "generatedAt", "network",
                   "boundingBox", "datasets")
REQUIRED_FILE_FIELDS = ("name", "url", "sizeBytes", "sha256")


class FetchError(RuntimeError):
    """The host could not be reached; the message says where and why."""


class InvalidManifest(ValueError):
    """What came back is not a manifest of the network asked for."""


@dataclass
class Report:
    """What became of each city, for the summary."""

    downloaded: list[str] = field(default_factory=list)
    present: list[str] = field(default_factory=list)
    unpublished: list[str] = field(default_factory=list)
    errors: list[tuple[str, str]] = field(default_factory=list)


@dataclass(frozen=True)
class City:
    """A configured network and where its published manifest lives."""

    identifier: str
    manifest_url: str


def read_cities(cities_dir: Path) -> list[City]:
    """Every configured network. A withdrawn one has no configuration left,
    so it is never brought back."""
    cities = []
    for path in sorted(cities_dir.glob("*.json")):
        document = json.loads(path.read_text(encoding="utf-8"))
        identifier = document["network"]["id"]
        url = (document.get("dataRelease") or {}).get("manifestUrl") \
            or FALLBACK_MANIFEST_URL.format(id=identifier)
        cities.append(City(identifier, url))
    return cities


def validate(payload: bytes, network: str) -> dict:
    """The manifest in ``payload``, or InvalidManifest saying what is wrong."""
    try:
        manifest = json.loads(payload)
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        raise InvalidManifest(f"not JSON ({error})") from None
    if not isinstance(manifest, dict):
        raise InvalidManifest("not a JSON object")
    missing = [name for name in REQUIRED_FIELDS if name not in manifest]
    if missing:
        raise InvalidManifest(f"missing {', '.join(missing)}")
    if manifest["network"] != network:
        raise InvalidManifest(f"describes network {manifest['network']!r}")
    datasets = manifest["datasets"]
    if not isinstance(datasets, list) or not datasets:
        raise InvalidManifest("no dataset")
    for dataset in datasets:
        if not isinstance(dataset, dict) or "id" not in dataset \
                or not isinstance(dataset.get("files"), list) or not dataset["files"]:
            raise InvalidManifest("a dataset without its id or its files")
        for entry in dataset["files"]:
            if not isinstance(entry, dict) or any(
                    name not in entry for name in REQUIRED_FILE_FIELDS):
                raise InvalidManifest(
                    f"a file of {dataset['id']} lacks one of "
                    f"{', '.join(REQUIRED_FILE_FIELDS)}")
    return manifest


def download(url: str) -> bytes | None:
    """The body at ``url``, None on a 404, FetchError on anything else."""
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    try:
        with urllib.request.urlopen(request, timeout=NETWORK_TIMEOUT_SECONDS) as answer:
            return answer.read()
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return None
        raise FetchError(f"{url} answered HTTP {error.code}") from None
    except (urllib.error.URLError, TimeoutError, OSError) as error:
        reason = getattr(error, "reason", error)
        raise FetchError(f"{url} could not be reached: {reason}") from None


def write_new(path: Path, payload: bytes) -> None:
    """Write ``payload`` at ``path`` unless something is already there.

    Through a temporary name, so an interrupted run never leaves half a manifest
    that the next one would then take for a regenerated city's.
    """
    path.parent.mkdir(parents=True, exist_ok=True)
    partial = path.with_name(path.name + ".part")
    partial.write_bytes(payload)
    if path.exists():
        partial.unlink()
        raise FileExistsError(path)
    partial.replace(path)


def fetch(cities: list[City], data_dir: Path, dry_run: bool) -> Report:
    """Bring back the manifest of every city of ``cities`` with none locally.

    Raises:
        FetchError: as soon as the host cannot be reached.
    """
    report = Report()
    for city in cities:
        target = data_dir / city.identifier / "manifest.json"
        if target.exists():
            report.present.append(city.identifier)
            continue
        payload = download(city.manifest_url)
        if payload is None:
            report.unpublished.append(city.identifier)
            continue
        try:
            validate(payload, city.identifier)
        except InvalidManifest as error:
            report.errors.append((city.identifier, str(error)))
            continue
        if not dry_run:
            try:
                write_new(target, payload)
            except FileExistsError:
                report.present.append(city.identifier)
                continue
        report.downloaded.append(city.identifier)
    return report


def print_report(report: Report, dry_run: bool) -> None:
    verb = "would be written" if dry_run else "downloaded"
    print(f"  {len(report.downloaded):>4} {verb}")
    print(f"  {len(report.present):>4} already present, left alone")
    print(f"  {len(report.unpublished):>4} never published")
    for identifier in report.unpublished:
        print(f"         {identifier}")
    print(f"  {len(report.errors):>4} errors")
    for identifier, reason in report.errors:
        print(f"         {identifier}: {reason}")


def parse_arguments(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--dry-run", action="store_true",
                        help="download and check, write nothing")
    parser.add_argument("--network", action="append", default=[],
                        help="only this network, by identifier; repeatable")
    parser.add_argument("--data-dir", type=Path, default=DEFAULT_DATA_DIR)
    parser.add_argument("--cities-dir", type=Path, default=DEFAULT_CITIES_DIR)
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    arguments = parse_arguments(argv)
    cities = read_cities(arguments.cities_dir)
    if arguments.network:
        known = {city.identifier for city in cities}
        unknown = sorted(set(arguments.network) - known)
        if unknown:
            print(f"Error: no configuration for {', '.join(unknown)}", file=sys.stderr)
            return 1
        cities = [city for city in cities if city.identifier in arguments.network]
    try:
        report = fetch(cities, arguments.data_dir, arguments.dry_run)
    except FetchError as error:
        print(f"\nError: {error}\nNothing past this city was fetched; "
              f"run the command again once the host answers.", file=sys.stderr)
        return 1
    print_report(report, arguments.dry_run)
    return 1 if report.errors else 0


if __name__ == "__main__":
    sys.exit(main())
