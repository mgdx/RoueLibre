#!/usr/bin/env python3
"""Bring back the published manifest of every city not generated here (SPEC.md §4.4).

``publish_data.py`` brings the index release in line with ``data/out``: the
manifests it holds are the ones found in ``data/out/<network>/manifest.json``,
and one found nowhere there is removed as a withdrawn city's.
Nobody keeps the data of every conurbation on one disk: after regenerating a
handful of them, publishing the index from that ``data/out`` alone would take
every other city's manifest offline, and with it the only way a phone has of
downloading that city. ``build_catalogue.py`` reads the same directory, and a
city missing from it loses its size in the catalogue.

This tool fills the gap from what is online. For each configured city with no
local manifest it downloads the one the application itself reads — the
``dataRelease.manifestUrl`` of its configuration — checks that it is a manifest
of that network, and writes it where the other tools look, with a marker beside
it (``manifest.fetched``) holding the digest of what was written. The heavy
files it describes stay online, where they already are: ``publish_data.py``
sends nothing for such a city and puts its manifest back in the index byte for
byte.

**A local manifest is never overwritten**, unless the marker says it was
fetched and ``--refresh`` asks for it: a generated manifest belongs to a city
regenerated here and is the newer of the two by construction. Nor is anything
written into a directory that holds data files without a manifest — a
generation cut short — since its files and an online manifest would disagree.

The published catalogue is read first. When *latest* serves none — a release
of heavy files made *latest* by hand, or an index whose *latest* mark an
interrupted run never set — the newest release holding a catalogue is found
with ``gh``, read-only, and the manifests are taken from it, unless that index
is older than the repository's catalogue. When no release holds one, the tool
stops unless ``--first-publication`` says there is nothing to find yet:
otherwise every city would look unpublished.

A city answering 404 is reported as never published, unless the catalogue — the one in the repository or the one online — gives it a size, in
which case its manifest has gone missing and that is an error. Any other
failure to reach the host stops the tool, because carrying on would only report
the same outage for every city and leave half a ``data/out`` behind.

Usage:
    python3 tools/fetch_manifests.py [--dry-run] [--refresh] [--network ID]...
                                     [--data-dir PATH] [--cities-dir PATH]
                                     [--catalogue PATH] [--repo OWNER/NAME]
                                     [--first-publication]
"""

from __future__ import annotations

import argparse
import hashlib
import http.client
import json
import re
import subprocess
import sys
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path

from build_manifest import is_generated_file

TOOLS_DIR = Path(__file__).resolve().parent
REPO_ROOT = TOOLS_DIR.parent
DEFAULT_CITIES_DIR = REPO_ROOT / "config" / "cities"
DEFAULT_DATA_DIR = REPO_ROOT / "data" / "out"
DEFAULT_CATALOGUE = REPO_ROOT / "config" / "catalogue.json"
# The repository publish_data.py publishes to by default.
DEFAULT_REPO = "mgdx/RoueLibre-data"
USER_AGENT = "RoueLibre-tools/1.0 (+https://github.com/mgdx/RoueLibre)"
NETWORK_TIMEOUT_SECONDS = 60
MARKER_NAME = "manifest.fetched"

# What build_manifest.py writes, and what the application and publish_data.py
# read: a manifest missing one of these is not worth a place in data/out.
REQUIRED_FIELDS = ("formatVersion", "releaseTag", "generatedAt", "network",
                   "boundingBox", "datasets")
REQUIRED_FILE_FIELDS = ("name", "url", "sizeBytes", "sha256")
SHA256 = re.compile(r"[0-9a-f]{64}")


class FetchError(RuntimeError):
    """The tool cannot go on; the message says why."""


class InvalidManifest(ValueError):
    """What came back is not a manifest of the network asked for."""


@dataclass
class Report:
    """What became of each city, for the summary."""

    downloaded: list[str] = field(default_factory=list)
    refreshed: list[str] = field(default_factory=list)
    present: list[str] = field(default_factory=list)
    unpublished: list[str] = field(default_factory=list)
    errors: list[tuple[str, str]] = field(default_factory=list)


@dataclass(frozen=True)
class City:
    """A configured network and where its published manifest lives."""

    identifier: str
    manifest_url: str


def marker_of(manifest_path: Path) -> Path:
    return manifest_path.with_name(MARKER_NAME)


def is_fetched(manifest_path: Path) -> bool:
    """Whether the manifest at ``manifest_path`` is the one this tool wrote.

    The marker holds the digest of the manifest it came with, so a manifest
    regenerated since — build_manifest.py knows nothing of the marker — no
    longer counts as fetched, and ``--refresh`` never replaces it.
    """
    marker = marker_of(manifest_path)
    if not marker.is_file() or not manifest_path.is_file():
        return False
    digest = hashlib.sha256(manifest_path.read_bytes()).hexdigest()
    return marker.read_text(encoding="utf-8").strip() == digest


def published_ids(*catalogues: dict | None) -> set[str]:
    """The networks some catalogue gives a size to, which only a published
    manifest gives it."""
    return {entry["id"]
            for catalogue in catalogues if catalogue
            for entry in catalogue.get("cities", [])
            if entry.get("dataSizeBytes") is not None}


def read_cities(cities_dir: Path) -> list[City]:
    """Every configured network. A withdrawn one has no configuration left,
    so it is never brought back."""
    cities = []
    for path in sorted(cities_dir.glob("*.json")):
        document = json.loads(path.read_text(encoding="utf-8"))
        identifier = document["network"]["id"]
        url = (document.get("dataRelease") or {}).get("manifestUrl")
        if not url:
            raise FetchError(f"{path.name}: no dataRelease.manifestUrl")
        cities.append(City(identifier, url))
    return cities


def validate(payload: bytes, network: str, repo: str) -> dict:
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
    # Where publish_data.py looks for a file, and where it would have put it.
    prefix = (f"https://github.com/{repo}/releases/download/"
              f"{manifest['releaseTag']}/")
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
            if not str(entry["url"]).startswith(prefix):
                raise InvalidManifest(f"{entry['url']} is not under {prefix}")
            if not SHA256.fullmatch(str(entry["sha256"])):
                raise InvalidManifest(f"{entry['name']}: unusable sha256")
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
    except (urllib.error.URLError, http.client.HTTPException, OSError) as error:
        reason = getattr(error, "reason", error)
        raise FetchError(f"{url} could not be reached: {reason!r}") from None


@dataclass(frozen=True)
class ServedIndex:
    """The catalogue an index release serves, and where its manifests are.

    ``release`` is None when *latest* answers, which is where the application
    looks; otherwise it names the release the index was found in instead.
    """

    catalogue: dict
    release: str | None

    def manifest_url(self, city: City, repo: str) -> str:
        if self.release is None:
            return city.manifest_url
        return release_url(repo, self.release, f"manifest-{city.identifier}.json")


def release_url(repo: str, release: str, name: str) -> str:
    return f"https://github.com/{repo}/releases/download/{release}/{name}"


def catalogue_url_of(catalogue: dict, path: Path) -> str:
    url = catalogue.get("catalogueUrl")
    if not url:
        raise FetchError(f"{path} has no catalogueUrl: run python3 "
                         f"tools/build_catalogue.py")
    return url


def gh_read(arguments: list[str]) -> str:
    """The output of a read-only gh command, FetchError if it fails."""
    try:
        result = subprocess.run(["gh", *arguments], capture_output=True, text=True)
    except OSError as error:
        raise FetchError(f"gh cannot be run: {error}") from None
    if result.returncode != 0:
        raise FetchError(f"gh {' '.join(arguments[:3])} failed: "
                         f"{result.stderr.strip()[:300]}")
    return result.stdout


def newest_index(repo: str) -> tuple[str, bytes] | None:
    """The newest published release of ``repo`` holding a catalogue, with
    that catalogue, or None.

    Read only. Needed when *latest* serves no catalogue: a release of heavy
    files made *latest* by hand, or an index whose *latest* mark a run
    interrupted before setting. Drafts and pre-releases are nobody's index.

    Whether a release is an index is asked of its catalogue's own address: gh
    lists a release's assets unpaginated, and an index holds hundreds.
    """
    listing = json.loads(gh_read([
        "release", "list", "--repo", repo, "--limit", "1000",
        "--json", "tagName,createdAt,isDraft,isPrerelease"]))
    for release in sorted(listing, key=lambda entry: entry["createdAt"],
                          reverse=True):
        if release.get("isDraft") or release.get("isPrerelease"):
            continue
        payload = download(release_url(repo, release["tagName"], "catalogue.json"))
        if payload is not None:
            return release["tagName"], payload
    return None


def parse_catalogue(payload: bytes, url: str) -> dict:
    try:
        return json.loads(payload)
    except (UnicodeDecodeError, json.JSONDecodeError):
        raise FetchError(f"{url} is not JSON") from None


def served_index(catalogue_url: str, repo: str,
                 not_before: str | None) -> ServedIndex | None:
    """The index being served: the one *latest* names, or failing that the
    newest release holding a catalogue. None when there is none anywhere,
    which only a first publication explains.

    An index found that way whose catalogue was generated before
    ``not_before`` — the ``generatedAt`` of the repository's catalogue — is
    refused: it predates what the repository says was published, and judging
    by it would let cities published since vanish unseen.

    Raises:
        FetchError: when the host or gh cannot be reached, which is never
            taken for an absent index, or when the index found is stale.
    """
    payload = download(catalogue_url)
    if payload is not None:
        return ServedIndex(parse_catalogue(payload, catalogue_url), None)
    found = newest_index(repo)
    if found is None:
        return None
    release, payload = found
    catalogue = parse_catalogue(payload, release_url(repo, release, "catalogue.json"))
    generated = catalogue.get("generatedAt", "")
    if not_before and generated < not_before:
        raise FetchError(
            f"latest serves no catalogue, and the newest index, {release}, was "
            f"generated on {generated or 'an unknown date'}, before the "
            f"repository's catalogue ({not_before}): it cannot say what is "
            f"published. Mark the current index latest — gh release edit "
            f"<tag> --latest — and run again")
    return ServedIndex(catalogue, release)


NO_INDEX = ("no release of {repo} holds a catalogue: no index is online. On a "
            "first publication, pass --first-publication; the catalogue in the "
            "repository then guards alone")


def write_fetched(path: Path, payload: bytes, replace: bool) -> None:
    """Write its marker, then ``payload`` at ``path``.

    Through a temporary name, so an interrupted run never leaves half a manifest
    that the next one would then take for a regenerated city's. The marker goes
    first: interrupted between the two, a marker that matches no manifest marks
    nothing, whereas a fetched manifest without its marker would pass for a
    generated one. Without ``replace``, something already at ``path`` raises
    FileExistsError.
    """
    path.parent.mkdir(parents=True, exist_ok=True)
    partial = path.with_name(path.name + ".part")
    partial.write_bytes(payload)
    if path.exists() and not replace:
        partial.unlink()
        raise FileExistsError(path)
    marker_of(path).write_text(hashlib.sha256(payload).hexdigest() + "\n",
                               encoding="utf-8")
    partial.replace(path)


def data_files_in(directory: Path) -> list[str]:
    """What a generation left in ``directory``, the manifest and marker aside,
    and what no generation writes — hidden and partial files — aside too."""
    if not directory.is_dir():
        return []
    return sorted(path.name for path in directory.iterdir()
                  if path.name not in ("manifest.json", MARKER_NAME)
                  and is_generated_file(path))


def fetch(cities: list[City], data_dir: Path, dry_run: bool, published: set[str],
          repo: str, refresh: bool = False,
          index: ServedIndex | None = None) -> Report:
    """Bring back the manifest of every city of ``cities`` with none locally,
    and with ``refresh`` the fetched ones again, from ``index`` when it is not
    the one *latest* serves.

    Raises:
        FetchError: as soon as the host cannot be reached.
    """
    report = Report()
    for city in cities:
        target = data_dir / city.identifier / "manifest.json"
        renewing = refresh and is_fetched(target)
        if target.exists() and not renewing:
            report.present.append(city.identifier)
            continue
        leftovers = data_files_in(target.parent)
        if leftovers:
            report.errors.append((city.identifier, (
                f"{target.parent} holds {', '.join(leftovers[:3])} without a "
                f"manifest of its own: finish its generation, or empty it")))
            continue
        payload = download(index.manifest_url(city, repo) if index
                           else city.manifest_url)
        if payload is None:
            if city.identifier in published:
                report.errors.append((city.identifier,
                                      "the catalogue says published, its manifest "
                                      "answers 404"))
            else:
                report.unpublished.append(city.identifier)
            continue
        try:
            validate(payload, city.identifier, repo)
        except InvalidManifest as error:
            report.errors.append((city.identifier, str(error)))
            continue
        if not dry_run:
            try:
                write_fetched(target, payload, replace=renewing)
            except FileExistsError:
                report.present.append(city.identifier)
                continue
        (report.refreshed if renewing else report.downloaded).append(city.identifier)
    return report


def print_report(report: Report, dry_run: bool) -> None:
    verb = "would be written" if dry_run else "downloaded"
    print(f"  {len(report.downloaded):>4} {verb}")
    if report.refreshed:
        print(f"  {len(report.refreshed):>4} refreshed")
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
    parser.add_argument("--refresh", action="store_true",
                        help="download again the manifests this tool fetched "
                             "before; a generated manifest is still left alone")
    parser.add_argument("--network", action="append", default=[],
                        help="only this network, by identifier; repeatable")
    parser.add_argument("--data-dir", type=Path, default=DEFAULT_DATA_DIR)
    parser.add_argument("--cities-dir", type=Path, default=DEFAULT_CITIES_DIR)
    parser.add_argument("--catalogue", type=Path, default=DEFAULT_CATALOGUE,
                        help="the catalogue in the repository; its catalogueUrl "
                             "names the published one")
    parser.add_argument("--repo", default=DEFAULT_REPO,
                        help="the repository the manifests' files must be in")
    parser.add_argument("--first-publication", action="store_true",
                        help="go on when no release holds an index at all")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    arguments = parse_arguments(argv)
    try:
        cities = read_cities(arguments.cities_dir)
        if arguments.network:
            known = {city.identifier for city in cities}
            unknown = sorted(set(arguments.network) - known)
            if unknown:
                raise FetchError(f"no configuration for {', '.join(unknown)}")
            cities = [city for city in cities
                      if city.identifier in arguments.network]
        local = json.loads(arguments.catalogue.read_text(encoding="utf-8"))
        index = served_index(catalogue_url_of(local, arguments.catalogue),
                             arguments.repo, local.get("generatedAt"))
        if index is None and not arguments.first_publication:
            raise FetchError(NO_INDEX.format(repo=arguments.repo))
        if index is not None and index.release is not None:
            print(f"latest serves no catalogue: reading the index of "
                  f"{index.release}")
        published = published_ids(local, index.catalogue if index else None)
        report = fetch(cities, arguments.data_dir, arguments.dry_run, published,
                       arguments.repo, arguments.refresh, index)
    except FetchError as error:
        print(f"\nError: {error}", file=sys.stderr)
        return 1
    print_report(report, arguments.dry_run)
    return 1 if report.errors else 0


if __name__ == "__main__":
    sys.exit(main())
