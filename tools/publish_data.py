#!/usr/bin/env python3
"""Publish the generated datasets to the RoueLibre-data releases (SPEC.md §4.4).

GitHub allows **1,000 assets per release**, and the conurbations served come to
more than a thousand files. The sets are therefore spread over one release per
country — ``data-<tag>-fr``, ``data-<tag>-de`` — and a last one, ``data-<tag>``,
holding only the catalogue and one manifest per city.

That last one exists for a precise reason: the application asks for
``releases/latest/download/manifest-<network>.json``, and *latest* names one
release of the repository, the newest unless told otherwise. Every manifest
must therefore sit in one release, and that release must be *latest* — so it is
updated after the others, never deleted, and marked *latest* at the end of every
run, every release being created ``--latest=false``. A manifest it
holds for a city with no configuration left is removed. The heavy
files it points to live wherever their manifest says, at a fixed tag that no
later release can steal.

A country is where the network is, as its configuration declares it. Nothing
else has to be recorded: the tag of a city's files is derived, never looked up,
which is what keeps a partial upload from turning into a registry to maintain.

**The index is made to match data/out, so data/out must hold every city.**
After regenerating some cities only, the others are brought back by
``fetch_manifests.py``: their manifest without their files. Such a city is
neither restamped nor sent — its files are online already — and goes back into
the index as it was. Publishing refuses to update the index while a city the
catalogue in the repository or the one online calls published has no manifest
in data/out, since that city would vanish from every phone. ``--no-index`` is
exempt.

Usage:
    python3 tools/publish_data.py --tag data-YYYY-MM [--dry-run]
                                  [--repo mgdx/RoueLibre-data]
                                  [--network ID]... [--no-index]
                                  [--first-publication]

Re-runnable: an asset already online under the digest its manifest announces is
left alone, so an interrupted upload is finished by running the command again.
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import urllib.request
from collections import defaultdict
from pathlib import Path

from build_manifest import is_generated_file, sha256_of
from fetch_manifests import (DEFAULT_REPO, NO_INDEX, FetchError, catalogue_url_of,
                             is_fetched, published_ids, served_index)

TOOLS_DIR = Path(__file__).resolve().parent
REPO_ROOT = TOOLS_DIR.parent
CITIES_DIR = REPO_ROOT / "config" / "cities"
DATA_DIR = REPO_ROOT / "data" / "out"
CATALOGUE = REPO_ROOT / "config" / "catalogue.json"
BATCH = 20


class PublishError(RuntimeError):
    """Something the operator must fix; the message says what."""


def run(command: list[str], dry_run: bool = False) -> str:
    if dry_run:
        print(f"    would run: {' '.join(command[:6])}…")
        return ""
    result = subprocess.run(command, capture_output=True, text=True)
    if result.returncode != 0:
        raise PublishError(f"{' '.join(command[:4])}… → {result.stderr.strip()[:300]}")
    return result.stdout


def online_digests(tag: str, repo: str) -> dict[str, str] | None:
    """The names already online and their SHA-256, or None when there is no
    such release.

    **The digest, and never the size.** The size answers "is there a file of
    that name weighing about that much", which is not the question the phone
    asks: it recomputes the digest its manifest announces and throws away
    anything else. A regeneration that leaves the weight untouched is ordinary
    — keeping the house-number mark as its own country writes it changed the
    content of 245 address indexes and the size of not one of them — and while
    the comparison was made on sizes, every one of those stayed online beneath
    a manifest rewritten to describe the new file. 253 conurbations then
    downloaded an index their application refused, address search and routing
    graph alike.

    An asset GitHub gives no digest for is reported as unknown, which sends it
    up again: re-sending a file that was already right costs bandwidth, leaving
    a stale one costs a city its address search.

    Only a 404 means there is no such release. Any other failure — no network,
    a rate limit, an expired login — raises: read as "absent", it would make
    every guard that asks what is online pass without a word.
    """
    identifier = subprocess.run(
        ["gh", "api", f"repos/{repo}/releases/tags/{tag}", "--jq", ".id"],
        capture_output=True, text=True,
    )
    if identifier.returncode != 0:
        if "HTTP 404" in identifier.stderr:
            return None
        raise PublishError(f"cannot list release {tag} of {repo}: "
                           f"{identifier.stderr.strip()[:300]}")
    # The assets embedded in the release answer are not a paginated list; the
    # endpoint devoted to them is, and a country release may hold a thousand.
    listing = run(["gh", "api", "--paginate",
                   f"repos/{repo}/releases/{identifier.stdout.strip()}"
                   f"/assets?per_page=100",
                   "--jq", ".[] | [.name, .digest] | @tsv"])
    digests = {}
    for line in listing.splitlines():
        name, _, digest = line.partition("\t")
        digests[name] = digest.removeprefix("sha256:")
    return digests


def read_cities() -> list[dict]:
    """Every configured city with a manifest in data/out, and whether its files
    are there beside it.

    A manifest without its files is one ``fetch_manifests.py`` brought back
    from the index release: the city was not regenerated here, its files are
    online already, and the manifest is only there to go back out unchanged.
    """
    cities = []
    for path in sorted(CITIES_DIR.glob("*.json")):
        config = json.loads(path.read_text(encoding="utf-8"))
        network = config["network"]["id"]
        manifest_path = DATA_DIR / network / "manifest.json"
        if not manifest_path.is_file():
            continue
        city = {
            "id": network,
            "country": (config.get("country") or "zz").lower(),
            "config": path,
            "directory": DATA_DIR / network,
            "manifest_path": manifest_path,
            "manifest": json.loads(manifest_path.read_text(encoding="utf-8")),
            "fetched": is_fetched(manifest_path),
        }
        city["local"] = holds_its_files(city)
        cities.append(city)
    return cities


def holds_its_files(city: dict) -> bool:
    """Whether every file the city's manifest names is on this disk.

    None of them is a fetched manifest, and that is fine. Some of them is a
    generation cut short, and it is refused: sending half a city beneath a
    manifest describing all of it is the one outcome worse than either.
    """
    present = [source.exists() for source, _ in heavy_files(city)]
    if all(present):
        return True
    if not any(present):
        return False
    raise PublishError(
        f"{city['id']}: {present.count(False)} of the {len(present)} files its "
        f"manifest names are missing from {city['directory']} — regenerate it, "
        f"or delete that directory and run python3 tools/fetch_manifests.py")


def configured_ids() -> set[str]:
    """The identifier of every network with a configuration."""
    return {json.loads(path.read_text(encoding="utf-8"))["network"]["id"]
            for path in CITIES_DIR.glob("*.json")}


def check_index_complete(cities: list[dict], repo: str,
                         first_publication: bool) -> None:
    """Refuse to update an index that would leave a published city out.

    The index release is brought in line with the manifests in data/out, and a
    city whose manifest is not there has it removed from the index: every phone
    asking for that city's manifest then gets a 404, and the city can no longer
    be downloaded. Nobody keeps all the cities on one disk, so after a partial
    regeneration that is the default outcome, not an accident.

    A city counts as published when the catalogue in the repository gives it a
    size, or when the catalogue online does. The second is the index really
    being served — the one *latest* names, whatever this run's tag — and it
    catches a catalogue rebuilt from that same incomplete data/out, which then
    says the missing cities were never generated. It must answer: a guard that
    passes when the index cannot be read guards nothing. A withdrawn city has
    no configuration and is let go.

    When *latest* serves no catalogue — a release of heavy files made *latest*
    by hand, or an index whose mark an interrupted run never set — the newest
    release holding one stands in for it, unless it is older than the
    repository's catalogue. When none does anywhere, only ``first_publication``
    lets the run go on, guarded by the repository's catalogue alone.
    """
    catalogue = json.loads(CATALOGUE.read_text(encoding="utf-8"))
    try:
        index = served_index(catalogue_url_of(catalogue, CATALOGUE), repo,
                             catalogue.get("generatedAt"))
    except FetchError as error:
        raise PublishError(f"the published index cannot be read: {error}") from None
    if index is None and not first_publication:
        raise PublishError(NO_INDEX.format(repo=repo))
    if index is not None and index.release is not None:
        print(f"  latest serves no catalogue: comparing with the index of "
              f"{index.release}")
    published = published_ids(catalogue, index.catalogue if index else None) \
        & configured_ids()
    missing = sorted(published - {city["id"] for city in cities})
    if not missing:
        print(f"  every published city has its manifest in {DATA_DIR}")
        return
    shown = ", ".join(missing[:10])
    more = f" and {len(missing) - 10} more" if len(missing) > 10 else ""
    raise PublishError(
        f"{len(missing)} cities a catalogue calls published have no manifest in "
        f"{DATA_DIR} and would vanish from the index: {shown}{more}. Either "
        f"their data was not generated here — run python3 "
        f"tools/fetch_manifests.py, then python3 tools/build_catalogue.py — or "
        f"their manifest was lost after a run with --no-index, which never put "
        f"it in an index to fetch it from — regenerate those cities")


def describes_its_files(city: dict) -> bool:
    """Whether the manifest names exactly the files on disk, digest for digest.

    Compared on content and never on dates: a manifest fetched over files left
    by a generation cut short is newer than they are and describes others.
    """
    for dataset in city["manifest"]["datasets"]:
        described = {entry["name"]: entry for entry in dataset["files"]}
        routing = dataset["id"] == "routing"
        folder = city["directory"] / "routing" if routing else city["directory"]
        # build_manifest.py describes every file of the routing folder: a
        # segment added since is a change the manifest does not know of.
        if routing and {path.name for path in folder.iterdir()
                        if path.is_file() and is_generated_file(path)} \
                != set(described):
            return False
        for name, entry in described.items():
            source = folder / name
            if source.stat().st_size != entry["sizeBytes"] \
                    or sha256_of(source) != entry["sha256"]:
                return False
    return True


def heavy_files(city: dict) -> list[tuple[Path, str]]:
    """The files a manifest points at, beside the name they take once online."""
    files = []
    for dataset in city["manifest"]["datasets"]:
        for entry in dataset["files"]:
            source = (city["directory"] / "routing" / entry["name"]
                      if dataset["id"] == "routing"
                      else city["directory"] / entry["name"])
            files.append((source, entry["url"].rsplit("/", 1)[-1]))
    return files


def stamp_manifests(cities: list[dict], tag: str, dry_run: bool) -> set[str]:
    """Rewrite every manifest so its URLs name the release its files are in.

    Also whenever the files on disk are not the ones it describes: a manifest
    is a list of digests, and one describing other files would send the
    application after a file it then refuses — or, uploaded beneath it, would
    replace online the file it does describe.

    A manifest without its files is left as it was published: there is nothing
    here to describe again, and its URLs already name the release its files
    are in, whatever the tag of this run.

    Returns the cities rewritten, which the catalogue then has to be re-derived
    from: this step is itself one of the ways it goes stale.
    """
    stamped = set()
    for city in cities:
        if not city["local"]:
            continue
        country_tag = f"{tag}-{city['country']}"
        if city["manifest"].get("releaseTag") == country_tag \
                and describes_its_files(city):
            continue
        print(f"  {city['id']} → {country_tag}")
        stamped.add(city["id"])
        if dry_run:
            continue
        run(["/usr/bin/python3", str(TOOLS_DIR / "build_manifest.py"),
             "--config", str(city["config"]),
             "--data-dir", str(city["directory"]),
             "--output", str(city["manifest_path"]),
             "--release-tag", country_tag])
        city["manifest"] = json.loads(city["manifest_path"].read_text())
    return stamped


def manifest_size(manifest: dict) -> int:
    """What a manifest says the whole of a city's data weighs."""
    return sum(entry["sizeBytes"]
               for dataset in manifest.get("datasets", [])
               for entry in dataset["files"])


def check_catalogue(cities: list[dict], stamped: set[str], dry_run: bool) -> None:
    """Refuse to publish a catalogue that contradicts the manifests beside it.

    The catalogue and the manifests leave in the same release and describe the
    same files, but they are produced by two commands run at two moments. The
    catalogue is the one the list of cities reads, so a catalogue older than the
    manifests makes the application announce a city as unpublished on one screen
    and offer its download on the next.

    Nothing here repairs the catalogue: it is derived from the configurations
    and the manifests, and re-deriving it silently at publishing time would hide
    a change to a file the repository tracks. Refusing before a single byte goes
    out, and naming the command that fixes it, is what stops the drift from
    reaching a phone.
    """
    catalogue = json.loads(CATALOGUE.read_text(encoding="utf-8"))
    entries = {entry["id"]: entry for entry in catalogue["cities"]}
    disagreements = []
    for city in cities:
        entry = entries.get(city["id"])
        if entry is None:
            disagreements.append(f"{city['id']}: absent from the catalogue")
            continue
        # A dry run leaves the manifests as they were, so a city it would have
        # stamped cannot be compared against what will actually be published.
        if dry_run and city["id"] in stamped:
            continue
        expected = manifest_size(city["manifest"])
        if entry["dataSizeBytes"] != expected:
            disagreements.append(
                f"{city['id']}: catalogue says {entry['dataSizeBytes']}, "
                f"manifest says {expected} bytes")
        elif entry["releaseTag"] != city["manifest"].get("releaseTag"):
            disagreements.append(
                f"{city['id']}: catalogue says release {entry['releaseTag']}, "
                f"manifest says {city['manifest'].get('releaseTag')}")

    if dry_run and stamped:
        print(f"  {len(stamped)} manifests would be rewritten; the catalogue "
              f"has to be rebuilt after that, and is not compared here")
    if not disagreements:
        print(f"  {len(cities)} entries agree with their manifest")
        return
    for line in disagreements[:10]:
        print(f"    {line}")
    if len(disagreements) > 10:
        print(f"    … and {len(disagreements) - 10} more")
    raise PublishError(
        f"the catalogue disagrees with {len(disagreements)} of the manifests "
        f"it would be published with: run python3 tools/build_catalogue.py, "
        f"then publish again")


def upload(tag: str, repo: str, title: str, notes: str,
           files: list[tuple[Path, str]], staging: Path, dry_run: bool,
           *, latest: bool) -> int:
    """Create the release if needed and upload what is not already there.

    ``latest`` is said out loud either way. gh marks a new release *latest* by
    default, and a release of heavy files holding that place leaves
    ``latest/download/manifest-<network>.json`` answering 404 to every phone:
    only the index may take it.
    """
    online = online_digests(tag, repo)
    if online is None:
        print(f"  creating release {tag}")
        run(["gh", "release", "create", tag, "--repo", repo,
             "--latest" if latest else "--latest=false",
             "--title", title, "--notes", notes], dry_run)
        online = {}

    # gh names an asset after the file it is given, so the staging directory
    # holds hard links under the published names — 5.6 GB copied to be renamed
    # would be 5.6 GB of nothing.
    staging.mkdir(parents=True, exist_ok=True)
    for stale in staging.iterdir():
        stale.unlink()
    pending = []
    for source, name in files:
        # Hashed only where there is something to compare it with: a file whose
        # name is not online yet goes up whatever its content.
        if name in online and online[name] == sha256_of(source):
            continue
        link = staging / name
        link.hardlink_to(source)
        pending.append(link)
    if not pending:
        print(f"  {tag}: nothing to add")
        return 0
    print(f"  {tag}: {len(pending)} assets to upload")
    for start in range(0, len(pending), BATCH):
        batch = pending[start:start + BATCH]
        run(["gh", "release", "upload", tag, "--repo", repo, "--clobber"]
            + [str(path) for path in batch], dry_run)
        print(f"    {min(start + BATCH, len(pending))}/{len(pending)}")
    return len(pending)


def update_index(cities: list[dict], tag: str, repo: str, staging: Path,
                 dry_run: bool) -> None:
    """Bring the index release in line with data/out, then mark it *latest*.

    Updated in place, never deleted: a run interrupted while the index was gone
    left every phone without a manifest, and the next run without an index to
    judge it by. Every manifest whose digest differs goes up, the catalogue
    last. A manifest online that names no city of data/out is removed only if
    its city has no configuration left — a withdrawn city's; any other is
    refused before the index is touched, whatever the guard concluded.

    A release created here is created without the *latest* mark, which it
    must not hold while incomplete; the mark is set at the end, created or
    not: it is what ``releases/latest/download/`` follows.
    """
    index = [(city["manifest_path"], f"manifest-{city['id']}.json")
             for city in cities]
    index.append((CATALOGUE, "catalogue.json"))
    kept = {name for _, name in index}
    configured = configured_ids()
    stale = sorted(name for name in online_digests(tag, repo) or {}
                   if name.startswith("manifest-") and name not in kept)
    unexplained = [name for name in stale
                   if name.removeprefix("manifest-").removesuffix(".json")
                   in configured]
    if unexplained:
        raise PublishError(
            f"{tag} holds {', '.join(unexplained[:10])} for configured cities "
            f"with no manifest in {DATA_DIR}: refusing to remove them")

    upload(tag, repo,
           f"Catalogue and manifests of {len(cities)} conurbations",
           "The index the application reads: the catalogue of served "
           "conurbations, and one manifest per city naming the files to "
           "download and their digests. The files themselves are in the "
           "per-country releases beside this one.",
           index, staging, dry_run, latest=False)

    for name in stale:
        print(f"  removing {name}: its city is withdrawn")
        run(["gh", "release", "delete-asset", tag, name, "--repo", repo,
             "--yes"], dry_run)
    run(["gh", "release", "edit", tag, "--repo", repo, "--latest"], dry_run)


def check_published(cities: list[dict], repo: str) -> None:
    """Refuse to publish a manifest describing a file that is not online.

    This runs between the country releases and the index, which is the last
    moment anything can be stopped: once the index's manifests are out they are
    what every installation reads.

    A manifest is a list of digests, and the application believes it to the
    byte. So a manifest may only go out once the files it names are online
    *under those very digests* — the case this guard exists for being a run
    that stamps a manifest without sending what it describes, which is what
    ``--network`` does to every city it does not name.
    """
    disagreements = []
    # The release a file is in is read from its URL rather than derived from
    # this run's tag: a manifest fetched back from the index still names the
    # release it was published to, which a later tag does not rename.
    listings: dict[str, dict[str, str]] = {}
    for city in cities:
        for dataset in city["manifest"]["datasets"]:
            for entry in dataset["files"]:
                release, name = entry["url"].rsplit("/", 2)[-2:]
                if release not in listings:
                    listings[release] = online_digests(release, repo) or {}
                online = listings[release]
                if online.get(name) != entry["sha256"]:
                    disagreements.append(
                        f"{city['id']}: {name} is "
                        f"{'absent' if name not in online else 'another file'} "
                        f"in {release}")
    if not disagreements:
        print(f"  the files of {len(cities)} cities are online, digests included")
        return
    for line in disagreements[:10]:
        print(f"    {line}")
    if len(disagreements) > 10:
        print(f"    … and {len(disagreements) - 10} more")
    raise PublishError(
        f"{len(disagreements)} files named by a manifest are not online as that "
        f"manifest describes them: publish those cities' files — without "
        f"--network, or with it naming them — before their manifests go out")


def verify(cities: list[dict], repo: str) -> bool:
    """Ask for the addresses the application will ask for, and read one whole.

    Reporting on what was sent proves nothing: what matters is that the URLs
    written in the manifests answer, and that a file downloaded from one of
    them still matches its digest.
    """
    import hashlib
    failures = []
    # One listing per release, kept: a manifest names the release its files are
    # in through their URLs, and a country is asked about once.
    listings: dict[str, dict[str, str]] = {}

    def digest_online(url: str) -> str | None:
        release_tag, name = url.rsplit("/", 2)[-2:]
        if release_tag not in listings:
            listings[release_tag] = online_digests(release_tag, repo) or {}
        return listings[release_tag].get(name)

    for city in cities:
        url = (f"https://github.com/{repo}/releases/latest/download/"
               f"manifest-{city['id']}.json")
        try:
            with urllib.request.urlopen(url, timeout=60) as answer:
                published = json.loads(answer.read())
        except Exception as error:  # noqa: BLE001 — the reason is reported
            failures.append((city["id"], f"manifest: {error}"))
            continue
        if published.get("network") != city["id"]:
            failures.append((city["id"], "manifest names another network"))
            continue
        # What the published manifest promises, against what is really at the
        # end of the URLs it gives. Reporting on what was sent proves nothing,
        # and one city read whole proves it of one city: this compares all of
        # them, and costs one call per country.
        for dataset in published.get("datasets", []):
            for entry in dataset["files"]:
                if digest_online(entry["url"]) != entry["sha256"]:
                    name = entry["url"].rsplit("/", 1)[-1]
                    failures.append((city["id"], f"digest announced: {name}"))
    print(f"  {len(cities) - len({city for city, _ in failures})}/{len(cities)} "
          f"manifests answer and describe the files that are online")

    # The whole of one city, downloaded rather than asked about: the digest
    # GitHub reports is not the digest of what it hands over.
    sample = min(cities, key=lambda city: sum(
        entry["sizeBytes"] for dataset in city["manifest"]["datasets"]
        for entry in dataset["files"]))
    print(f"  reading {sample['id']} whole, as the application would")
    for dataset in sample["manifest"]["datasets"]:
        for entry in dataset["files"]:
            with urllib.request.urlopen(entry["url"], timeout=300) as answer:
                payload = answer.read()
            if hashlib.sha256(payload).hexdigest() != entry["sha256"]:
                failures.append((sample["id"], f"digest: {entry['name']}"))
    for city, reason in failures[:10]:
        print(f"    {city}: {reason}")
    return not failures


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", default=DEFAULT_REPO)
    parser.add_argument("--tag", required=True,
                        help="tag of the index release, data-YYYY-MM; the "
                             "country releases take it with -<country>")
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--network", action="append", default=[],
                        help="publish the heavy files of these networks only, "
                             "by identifier; repeatable. The index release "
                             "still carries every generated city")
    parser.add_argument("--first-publication", action="store_true",
                        help="go on when no release holds an index at all, "
                             "which only a first publication explains")
    parser.add_argument("--no-index", action="store_true",
                        help="leave the index release alone. The catalogue is "
                             "what makes a city visible to every installation, "
                             "including those too old to serve it, so it can "
                             "have to wait for an application release")
    arguments = parser.parse_args()

    try:
        if subprocess.run(["gh", "auth", "status"], capture_output=True).returncode:
            raise PublishError("gh is not logged in: gh auth login")

        cities = read_cities()
        if not cities:
            raise PublishError(f"No generated city in {DATA_DIR}")
        by_country = defaultdict(list)
        for city in cities:
            by_country[city["country"]].append(city)
        print(f"{len(cities)} cities, {len(by_country)} countries\n")

        # A run named by "--network" concerns those networks and no others:
        # stamping a manifest whose files are not going out is what leaves a
        # city announcing a digest nothing online carries.
        wanted = set(arguments.network)
        unsendable = sorted(city["id"] for city in cities
                            if city["id"] in wanted and not city["local"])
        if unsendable:
            raise PublishError(
                f"no files on this disk for {', '.join(unsendable)}: their "
                f"manifest was fetched, there is nothing of theirs to publish")
        # A fetched manifest has no files to send: its city goes back into the
        # index as it is, and nowhere else.
        published = [city for city in cities if city["local"]
                     and (not wanted or city["id"] in wanted)]
        sending = {city["id"] for city in published}
        fetched = sum(1 for city in cities if not city["local"] and city["fetched"])
        # A manifest without files that fetch_manifests.py did not write is one
        # generated here whose files were since deleted: it goes back out, and
        # check_published is what stops it if its files are not online.
        orphans = sorted(city["id"] for city in cities
                         if not city["local"] and not city["fetched"])
        print(f"{fetched} fetched manifests go back unchanged")
        if orphans:
            print(f"  without files and not fetched: {', '.join(orphans[:10])}")
        print()

        # Before a single byte goes out, and only when the index is updated.
        if not arguments.no_index:
            print("── Index completeness ──")
            check_index_complete(cities, arguments.repo,
                                 arguments.first_publication)
            print()

        print("── Manifests ──")
        stamped = stamp_manifests(published, arguments.tag, arguments.dry_run)

        # Before anything is sent: a catalogue that lies about a city is worth
        # catching here rather than after 5.6 GB have gone out.
        print("\n── Catalogue ──")
        check_catalogue(cities, stamped, arguments.dry_run)

        print("\n── Country releases ──")
        staging = REPO_ROOT / "data" / "release" / "staging"
        # Named networks only, where they are asked for. The comparison against
        # what is already online would otherwise carry along every file
        # regenerated since the last publication, in countries nobody meant to
        # touch: publishing six cities must send six cities.
        for country, group in sorted(by_country.items()):
            group = [city for city in group if city["id"] in sending]
            if not group:
                continue
            files = [pair for city in group for pair in heavy_files(city)]
            upload(f"{arguments.tag}-{country}", arguments.repo,
                   f"Data of {len(group)} conurbations — {country.upper()}",
                   f"Base maps, routing graphs and address indexes of "
                   f"{len(group)} conurbations. The manifests describing them "
                   f"are in the {arguments.tag} release.",
                   files, staging, arguments.dry_run, latest=False)

        # Last: the manifests may only go out once the files they name are
        # online, and the application's manifest URLs depend on this release
        # being "latest".
        print("\n── Index release, published last ──")
        if arguments.no_index:
            print("  left alone (--no-index): the catalogue online still "
                  "describes the previous set of cities")
            return 0

        # The last moment anything can be stopped, and only where the manifests
        # are really going out: past this point they are what a phone obeys.
        if arguments.dry_run:
            print("  dry run: nothing was sent, so nothing is compared")
        else:
            check_published(cities, arguments.repo)
        update_index(cities, arguments.tag, arguments.repo, staging,
                     arguments.dry_run)

        if arguments.dry_run:
            print("\nDry run: nothing was sent.")
            return 0
        print("\n── Check ──")
        return 0 if verify(cities, arguments.repo) else 1

    except PublishError as error:
        print(f"\nError: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
