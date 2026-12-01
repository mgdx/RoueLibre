"""Bringing back the published manifests of the cities not generated here.

Nobody keeps every city on one disk, and the index release is made to match
``data/out``: a city whose manifest is missing there vanishes from every phone.
These cases hold what ``fetch_manifests.py`` must do about it — fetch what is
published, never overwrite a regenerated city, refuse what is not a manifest of
the network asked for — and what ``publish_data.py`` must then do with a
manifest that came without its files. No case goes out on the network.
"""

from __future__ import annotations

import contextlib
import hashlib
import http.client
import io
import json
import os
import subprocess
import time
import urllib.error
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import mock

import fetch_manifests
import publish_data
from build_manifest import sha256_of

REPO = "test/data"
URL = "https://example.invalid/releases/latest/download/manifest-{id}.json"
CATALOGUE_URL = "https://example.invalid/releases/latest/download/catalogue.json"


def manifest_of(network: str, tag: str = "data-2026-08-fr",
                digest: str = "0" * 64, size: int = 4) -> dict:
    """A manifest as build_manifest.py writes it, reduced to one file."""
    return {
        "formatVersion": 1,
        "releaseTag": tag,
        "generatedAt": "2026-08-20T10:00:00Z",
        "network": network,
        "boundingBox": {"south": 50.0, "west": 3.0, "north": 50.1, "east": 3.1},
        "datasets": [{
            "id": "addresses",
            "description": "Address index",
            "files": [{
                "name": "addresses.sqlite",
                "url": f"https://github.com/{REPO}/releases/download/{tag}/"
                       f"{network}-addresses.sqlite",
                "sizeBytes": size,
                "sha256": digest,
            }],
        }],
    }


def catalogue_of(sizes: dict[str, int | None]) -> dict:
    return {"catalogueUrl": CATALOGUE_URL,
            "cities": [{"id": network, "dataSizeBytes": size, "releaseTag": None}
                       for network, size in sizes.items()]}


def write_config(cities_dir: Path, network: str, country: str = "FR") -> Path:
    path = cities_dir / f"{network}.json"
    path.write_text(json.dumps({
        "network": {"id": network},
        "country": country,
        "dataRelease": {"manifestUrl": URL.format(id=network)},
    }), encoding="utf-8")
    return path


class Answer(io.BytesIO):
    """What urlopen hands back, usable as a context manager like the real one."""


def host(pages: dict[str, bytes | int | Exception]):
    """A fake urlopen: a body, an HTTP status, or an exception per URL."""
    asked: list[str] = []

    def urlopen(request, timeout=None):
        url = request.full_url
        asked.append(url)
        page = pages.get(url, 404)
        if isinstance(page, Exception):
            raise page
        if isinstance(page, int):
            raise urllib.error.HTTPError(url, page, "status", {}, None)
        return Answer(page)

    return urlopen, asked


def fake_gh(releases: list[dict], failing: bool = False):
    """A subprocess.run answering the gh commands the tools read with: the
    release list, and a login check. Anything else is a test's mistake."""
    asked: list[list[str]] = []

    def run(command, capture_output=True, text=True):
        asked.append(command)
        if failing:
            return subprocess.CompletedProcess(command, 1, "", "HTTP 503")
        if command[1:3] == ["release", "list"]:
            return subprocess.CompletedProcess(command, 0, json.dumps(releases), "")
        if command[1:3] == ["auth", "status"]:
            return subprocess.CompletedProcess(command, 0, "", "")
        raise AssertionError(f"unexpected gh call: {command}")

    return run, asked


def release(tag: str, created: str, **marks: bool) -> dict:
    return {"tagName": tag, "createdAt": created, "isDraft": False,
            "isPrerelease": False, **marks}


class FetchManifests(unittest.TestCase):

    def setUp(self) -> None:
        self.directory = TemporaryDirectory()
        root = Path(self.directory.name)
        self.cities = root / "cities"
        self.data = root / "out"
        self.cities.mkdir()
        self.data.mkdir()
        self.catalogue = root / "catalogue.json"
        self.write_catalogue({})
        self.online_catalogue: bytes | int = json.dumps(catalogue_of({})).encode()
        # The releases gh lists, read when latest serves no catalogue.
        self.releases: list[dict] = []

    def tearDown(self) -> None:
        self.directory.cleanup()

    def write_catalogue(self, sizes: dict[str, int | None]) -> None:
        self.catalogue.write_text(json.dumps(catalogue_of(sizes)))

    def run_tool(self, pages: dict, *arguments: str) -> tuple[int, str, list[str]]:
        urlopen, asked = host({CATALOGUE_URL: self.online_catalogue, **pages})
        out = io.StringIO()
        with mock.patch.object(fetch_manifests.urllib.request, "urlopen", urlopen), \
                mock.patch.object(fetch_manifests.subprocess, "run",
                                  fake_gh(self.releases)[0]), \
                contextlib.redirect_stdout(out), \
                contextlib.redirect_stderr(out):
            status = fetch_manifests.main(
                ["--cities-dir", str(self.cities), "--data-dir", str(self.data),
                 "--catalogue", str(self.catalogue), "--repo", REPO, *arguments])
        return status, out.getvalue(), [url for url in asked
                                        if not url.endswith("/catalogue.json")]

    def target(self, network: str) -> Path:
        return self.data / network / "manifest.json"

    def body(self, network: str, **changes) -> bytes:
        return json.dumps(manifest_of(network, **changes)).encode()

    def test_a_published_manifest_is_downloaded_where_the_tools_look(self) -> None:
        write_config(self.cities, "pony")
        body = self.body("pony")
        status, out, _ = self.run_tool({URL.format(id="pony"): body})
        self.assertEqual(0, status, out)
        self.assertEqual(body, self.target("pony").read_bytes())
        self.assertTrue(fetch_manifests.is_fetched(self.target("pony")))
        self.assertIn("1 downloaded", out)

    def test_a_local_manifest_is_never_overwritten_nor_asked_for(self) -> None:
        write_config(self.cities, "pony")
        self.target("pony").parent.mkdir()
        self.target("pony").write_text("regenerated here")
        status, out, asked = self.run_tool({URL.format(id="pony"): self.body("pony")})
        self.assertEqual(0, status)
        self.assertEqual("regenerated here", self.target("pony").read_text())
        self.assertEqual([], asked)
        self.assertIn("1 already present", out)

    def test_a_city_never_published_is_listed_and_the_others_carry_on(self) -> None:
        write_config(self.cities, "alpha")
        write_config(self.cities, "beta")
        self.write_catalogue({"alpha": None, "beta": 4})
        status, out, _ = self.run_tool({URL.format(id="beta"): self.body("beta")})
        self.assertEqual(0, status, out)
        self.assertFalse(self.target("alpha").exists())
        self.assertTrue(self.target("beta").exists())
        self.assertIn("1 never published", out)
        self.assertIn("alpha", out)

    def test_a_404_on_a_city_the_catalogue_calls_published_is_an_error(self) -> None:
        write_config(self.cities, "pony")
        self.write_catalogue({"pony": 4})
        status, out, _ = self.run_tool({})
        self.assertEqual(1, status)
        self.assertIn("answers 404", out)

    def test_a_404_on_a_city_the_online_catalogue_calls_published_is_an_error(self) -> None:
        write_config(self.cities, "pony")
        self.online_catalogue = json.dumps(catalogue_of({"pony": 4})).encode()
        status, out, _ = self.run_tool({})
        self.assertEqual(1, status)
        self.assertIn("answers 404", out)

    def test_no_index_anywhere_stops_the_tool(self) -> None:
        """Every city would otherwise look never published."""
        write_config(self.cities, "pony")
        self.online_catalogue = 404
        status, out, asked = self.run_tool({URL.format(id="pony"): self.body("pony")})
        self.assertEqual(1, status)
        self.assertEqual([], asked)
        self.assertIn("--first-publication", out)

    def test_a_first_publication_goes_on_when_said_so(self) -> None:
        write_config(self.cities, "pony")
        self.online_catalogue = 404
        status, out, _ = self.run_tool({}, "--first-publication")
        self.assertEqual(0, status, out)
        self.assertIn("1 never published", out)

    def test_the_newest_index_stands_in_for_latest(self) -> None:
        """Latest serving no catalogue — a release of heavy files made latest,
        or an index whose mark an interrupted run never set — the manifests
        come from the newest release holding one."""
        write_config(self.cities, "pony")
        self.write_catalogue({"pony": 4})
        self.online_catalogue = 404
        self.releases = [release("data-2026-05-fr", "2026-05-02T00:00:00Z"),
                         release("data-2026-05", "2026-05-01T00:00:00Z")]
        index = f"https://github.com/{REPO}/releases/download/data-2026-05/"
        status, out, asked = self.run_tool({
            index + "catalogue.json": json.dumps(catalogue_of({"pony": 4})).encode(),
            index + "manifest-pony.json": self.body("pony"),
        })
        self.assertEqual(0, status, out)
        self.assertEqual([index + "manifest-pony.json"], asked)
        self.assertIn("data-2026-05", out)
        self.assertTrue(self.target("pony").exists())

    def test_a_catalogue_without_its_url_is_a_clear_error(self) -> None:
        write_config(self.cities, "pony")
        self.catalogue.write_text(json.dumps({"cities": []}))
        status, out, _ = self.run_tool({})
        self.assertEqual(1, status)
        self.assertIn("no catalogueUrl", out)
        self.assertNotIn("Traceback", out)

    def test_hidden_and_partial_files_are_no_leftovers(self) -> None:
        write_config(self.cities, "pony")
        (self.data / "pony").mkdir()
        (self.data / "pony" / ".DS_Store").write_bytes(b"x")
        (self.data / "pony" / "manifest.json.part").write_bytes(b"{")
        status, out, _ = self.run_tool({URL.format(id="pony"): self.body("pony")})
        self.assertEqual(0, status, out)
        self.assertTrue(self.target("pony").exists())

    def test_a_manifest_of_another_network_is_refused(self) -> None:
        write_config(self.cities, "pony")
        status, out, _ = self.run_tool({URL.format(id="pony"): self.body("horse")})
        self.assertEqual(1, status)
        self.assertFalse(self.target("pony").exists())
        self.assertIn("horse", out)

    def test_invalid_json_is_refused(self) -> None:
        write_config(self.cities, "pony")
        status, out, _ = self.run_tool({URL.format(id="pony"): b"<html>"})
        self.assertEqual(1, status)
        self.assertFalse(self.target("pony").exists())
        self.assertIn("not JSON", out)

    def test_a_manifest_missing_a_required_field_is_refused(self) -> None:
        write_config(self.cities, "pony")
        manifest = manifest_of("pony")
        del manifest["datasets"][0]["files"][0]["sha256"]
        status, _, _ = self.run_tool(
            {URL.format(id="pony"): json.dumps(manifest).encode()})
        self.assertEqual(1, status)
        self.assertFalse(self.target("pony").exists())

    def test_a_digest_that_is_not_one_is_refused(self) -> None:
        write_config(self.cities, "pony")
        status, out, _ = self.run_tool(
            {URL.format(id="pony"): self.body("pony", digest="xyz")})
        self.assertEqual(1, status)
        self.assertIn("unusable sha256", out)

    def test_a_file_outside_its_release_or_repository_is_refused(self) -> None:
        write_config(self.cities, "pony")
        manifest = manifest_of("pony")
        manifest["releaseTag"] = "data-2026-09-fr"
        status, out, _ = self.run_tool(
            {URL.format(id="pony"): json.dumps(manifest).encode()})
        self.assertEqual(1, status)
        self.assertIn("is not under", out)
        status, out, _ = self.run_tool(
            {URL.format(id="pony"): self.body("pony")}, "--repo", "other/data")
        self.assertEqual(1, status)

    def test_a_dry_run_asks_and_writes_nothing(self) -> None:
        write_config(self.cities, "pony")
        status, out, asked = self.run_tool(
            {URL.format(id="pony"): self.body("pony")}, "--dry-run")
        self.assertEqual(0, status)
        self.assertEqual([URL.format(id="pony")], asked)
        self.assertFalse((self.data / "pony").exists())
        self.assertIn("1 would be written", out)

    def test_network_names_the_cities_fetched(self) -> None:
        write_config(self.cities, "alpha")
        write_config(self.cities, "beta")
        pages = {URL.format(id=network): self.body(network)
                 for network in ("alpha", "beta")}
        status, _, asked = self.run_tool(pages, "--network", "beta")
        self.assertEqual(0, status)
        self.assertEqual([URL.format(id="beta")], asked)

    def test_an_unreachable_host_stops_the_tool(self) -> None:
        write_config(self.cities, "alpha")
        write_config(self.cities, "beta")
        status, out, asked = self.run_tool(
            {URL.format(id="alpha"): urllib.error.URLError("no route to host")})
        self.assertEqual(1, status)
        self.assertEqual([URL.format(id="alpha")], asked)
        self.assertIn("could not be reached", out)

    def test_a_transfer_cut_short_stops_the_tool(self) -> None:
        write_config(self.cities, "pony")
        status, out, _ = self.run_tool(
            {URL.format(id="pony"): http.client.IncompleteRead(b"{")})
        self.assertEqual(1, status)
        self.assertIn("could not be reached", out)

    def test_a_server_error_stops_the_tool(self) -> None:
        write_config(self.cities, "pony")
        status, out, _ = self.run_tool({URL.format(id="pony"): 502})
        self.assertEqual(1, status)
        self.assertIn("HTTP 502", out)

    def test_a_configuration_without_manifest_url_is_an_error(self) -> None:
        (self.cities / "pony.json").write_text(json.dumps({"network": {"id": "pony"}}))
        status, out, _ = self.run_tool({})
        self.assertEqual(1, status)
        self.assertIn("no dataRelease.manifestUrl", out)

    def test_nothing_is_written_beside_files_a_generation_left(self) -> None:
        """Its files and the online manifest would disagree, and publishing
        would send the first beneath the second."""
        write_config(self.cities, "pony")
        (self.data / "pony").mkdir()
        (self.data / "pony" / "addresses.sqlite").write_bytes(b"cut short")
        status, out, asked = self.run_tool({URL.format(id="pony"): self.body("pony")})
        self.assertEqual(1, status)
        self.assertEqual([], asked)
        self.assertFalse(self.target("pony").exists())
        self.assertIn("addresses.sqlite", out)

    def test_refresh_replaces_a_fetched_manifest_only(self) -> None:
        write_config(self.cities, "fetched")
        write_config(self.cities, "generated")
        old = self.body("fetched")
        fetch_manifests.write_fetched(self.target("fetched"), old, replace=False)
        self.target("generated").parent.mkdir()
        self.target("generated").write_text("generated here")
        new = self.body("fetched", tag="data-2026-09-fr")
        status, out, _ = self.run_tool(
            {URL.format(id=network): new for network in ("fetched", "generated")},
            "--refresh")
        self.assertEqual(0, status, out)
        self.assertEqual(new, self.target("fetched").read_bytes())
        self.assertTrue(fetch_manifests.is_fetched(self.target("fetched")))
        self.assertEqual("generated here", self.target("generated").read_text())
        self.assertIn("1 refreshed", out)

    def test_a_fetched_manifest_regenerated_since_is_no_longer_fetched(self) -> None:
        write_config(self.cities, "pony")
        fetch_manifests.write_fetched(self.target("pony"), self.body("pony"),
                                      replace=False)
        self.target("pony").write_text("rewritten by build_manifest.py")
        self.assertFalse(fetch_manifests.is_fetched(self.target("pony")))
        status, _, asked = self.run_tool(
            {URL.format(id="pony"): self.body("pony")}, "--refresh")
        self.assertEqual(0, status)
        self.assertEqual([], asked)

    def test_write_fetched_never_replaces_what_appeared_meanwhile(self) -> None:
        target = self.target("pony")
        target.parent.mkdir()
        target.write_text("generated meanwhile")
        with self.assertRaises(FileExistsError):
            fetch_manifests.write_fetched(target, b"{}", replace=False)
        self.assertEqual("generated meanwhile", target.read_text())
        self.assertEqual(["manifest.json"], [p.name for p in target.parent.iterdir()])


def gh_parts(command: list[str]) -> tuple[list[str], list[str]]:
    """The positional words of a gh command and its file arguments, wherever
    the options sit: ``gh release upload <tag> <files…>``."""
    with_value = {"--repo", "--title", "--notes", "--jq"}
    positional, skip = [], False
    for argument in command[1:]:
        if skip:
            skip = False
        elif argument in with_value:
            skip = True
        elif not argument.startswith("--"):
            positional.append(argument)
    return positional[:3], positional[3:]


class PublishingAfterAPartialRegeneration(unittest.TestCase):
    """One city regenerated here, one whose manifest was fetched."""

    TAG = "data-2026-08"

    def setUp(self) -> None:
        self.directory = TemporaryDirectory()
        root = Path(self.directory.name)
        self.cities = root / "cities"
        self.data = root / "out"
        self.cities.mkdir()
        self.data.mkdir()
        self.catalogue = root / "catalogue.json"
        for name, value in (("CITIES_DIR", self.cities), ("DATA_DIR", self.data),
                            ("CATALOGUE", self.catalogue), ("REPO_ROOT", root)):
            patcher = mock.patch.object(publish_data, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)

        # Regenerated here: its file and the manifest describing it.
        write_config(self.cities, "local")
        (self.data / "local").mkdir()
        self.index = self.data / "local" / "addresses.sqlite"
        self.index.write_bytes(b"new")
        self.write_manifest(manifest_of("local", f"{self.TAG}-fr",
                                        sha256_of(self.index), 3))
        # Fetched: a manifest of another tag, and none of its files.
        write_config(self.cities, "fetched")
        self.fetched_digest = "f" * 64
        fetch_manifests.write_fetched(
            self.data / "fetched" / "manifest.json",
            json.dumps(manifest_of("fetched", "data-2026-05-fr",
                                   self.fetched_digest, 4)).encode(),
            replace=False)
        self.write_catalogue()
        # The catalogue latest serves, whatever this run's tag, and the
        # releases holding an index, by tag.
        self.served = json.loads(self.catalogue.read_text())
        self.index_releases = {self.TAG: self.served}

        # What is online, kept up to date by the uploads the test lets through.
        self.online = {
            "data-2026-05-fr": {"fetched-addresses.sqlite": self.fetched_digest},
            self.TAG: {"manifest-local.json": "x", "manifest-fetched.json": "x"},
        }
        self.commands: list[list[str]] = []

    def tearDown(self) -> None:
        self.directory.cleanup()

    def write_manifest(self, manifest: dict) -> None:
        path = self.data / manifest["network"] / "manifest.json"
        path.parent.mkdir(exist_ok=True)
        path.write_text(json.dumps(manifest), encoding="utf-8")

    def write_catalogue(self) -> None:
        entries = []
        for path in sorted(self.data.glob("*/manifest.json")):
            manifest = json.loads(path.read_text())
            entries.append({
                "id": manifest["network"],
                "dataSizeBytes": publish_data.manifest_size(manifest),
                "releaseTag": manifest["releaseTag"],
            })
        self.catalogue.write_text(json.dumps(
            {"catalogueUrl": CATALOGUE_URL, "cities": entries}))

    def run_command(self, command: list[str], dry_run: bool = False) -> str:
        self.commands.append(command)
        if dry_run or command[0] != "gh":
            return ""
        words, paths = gh_parts(command)
        if words[:2] == ["release", "upload"]:
            release = self.online.setdefault(words[2], {})
            for argument in paths:
                release[Path(argument).name] = sha256_of(Path(argument))
        elif words[:2] == ["release", "delete-asset"]:
            self.online[words[2]].pop(paths[0])
        return ""

    def download(self, url: str) -> bytes | None:
        """The host as fetch_manifests sees it: the catalogue latest serves
        (None for a 404), and those of the releases holding an index."""
        if url == CATALOGUE_URL:
            if isinstance(self.served, Exception):
                raise self.served
            return None if self.served is None else json.dumps(self.served).encode()
        release, name = url.rsplit("/", 2)[-2:]
        if name == "catalogue.json" and release in self.index_releases:
            return json.dumps(self.index_releases[release]).encode()
        return None

    def publish(self, *arguments: str) -> tuple[int, str]:
        out = io.StringIO()
        # Every release online, as gh lists them; their tags sort by date.
        listed = [release(tag, tag)
                  for tag in sorted(set(self.online) | set(self.index_releases))]
        with mock.patch.object(publish_data.subprocess, "run",
                               fake_gh(listed)[0]), \
                mock.patch.object(publish_data, "run", self.run_command), \
                mock.patch.object(publish_data, "online_digests",
                                  lambda tag, repo: self.online.get(tag)), \
                mock.patch.object(fetch_manifests, "download", self.download), \
                mock.patch.object(publish_data, "verify", return_value=True), \
                mock.patch("sys.argv", ["publish_data.py", "--tag", self.TAG,
                                        *arguments]), \
                contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            status = publish_data.main()
        return status, out.getvalue()

    def uploaded(self) -> list[str]:
        names = []
        for command in self.commands:
            words, paths = gh_parts(command)
            if command[0] == "gh" and words[:2] == ["release", "upload"]:
                names.extend(Path(path).name for path in paths)
        return sorted(names)

    def restamped(self) -> list[str]:
        return [command[command.index("--output") + 1] for command in self.commands
                if any(argument.endswith("build_manifest.py") for argument in command)]

    def test_a_fetched_manifest_is_neither_restamped_nor_sent(self) -> None:
        before = (self.data / "fetched" / "manifest.json").read_bytes()
        status, out = self.publish()
        self.assertEqual(0, status, out)
        self.assertEqual([], self.restamped())
        self.assertEqual(["catalogue.json", "local-addresses.sqlite",
                          "manifest-fetched.json", "manifest-local.json"],
                         self.uploaded())
        # Back in the index byte for byte.
        self.assertEqual(before, (self.data / "fetched" / "manifest.json").read_bytes())

    def test_a_dry_run_announces_no_stamp_for_a_fetched_manifest(self) -> None:
        status, out = self.publish("--dry-run")
        self.assertEqual(0, status, out)
        self.assertNotIn("fetched →", out)

    def test_naming_a_fetched_city_is_refused(self) -> None:
        status, out = self.publish("--network", "fetched")
        self.assertEqual(1, status)
        self.assertIn("no files on this disk for fetched", out)
        self.assertEqual([], self.uploaded())

    def test_a_published_city_without_a_manifest_stops_the_index(self) -> None:
        """The case the guard exists for: a city gone from data/out."""
        (self.data / "fetched" / "manifest.json").unlink()
        status, out = self.publish()
        self.assertEqual(1, status)
        self.assertIn("fetched", out)
        self.assertIn("fetch_manifests.py", out)
        self.assertIn("--no-index", out)
        self.assertEqual([], self.uploaded())

    def test_the_online_catalogue_catches_a_catalogue_rebuilt_without_it(self) -> None:
        """build_catalogue.py run on the partial data/out says the city was
        never generated; the index online still says otherwise."""
        (self.data / "fetched" / "manifest.json").unlink()
        self.write_catalogue()
        status, out = self.publish()
        self.assertEqual(1, status)
        self.assertIn("would vanish from the index: fetched", out)

    def test_the_guard_holds_under_a_new_tag(self) -> None:
        """No index exists yet under the new tag; the one served still counts."""
        (self.data / "fetched" / "manifest.json").unlink()
        self.write_catalogue()
        self.TAG = "data-2026-12"
        status, out = self.publish()
        self.assertEqual(1, status)
        self.assertIn("would vanish from the index: fetched", out)
        self.assertEqual([], self.uploaded())

    def test_an_unreadable_online_index_stops_the_guard(self) -> None:
        self.served = fetch_manifests.FetchError("HTTP 503")
        status, out = self.publish()
        self.assertEqual(1, status)
        self.assertIn("the published index cannot be read", out)
        self.assertEqual([], self.uploaded())

    def test_a_withdrawn_city_still_in_the_online_index_is_let_go(self) -> None:
        self.served["cities"].append({"id": "gone", "dataSizeBytes": 9})
        status, out = self.publish()
        self.assertEqual(0, status, out)

    def created(self) -> dict[str, list[str]]:
        """The releases created, with the options they were created with."""
        return {gh_parts(command)[0][2]: command for command in self.commands
                if command[0] == "gh"
                and gh_parts(command)[0][:2] == ["release", "create"]}

    def test_a_first_publication_is_refused_unless_said_so(self) -> None:
        self.served = None
        self.index_releases = {}
        self.online = {}
        status, out = self.publish()
        self.assertEqual(1, status)
        self.assertIn("--first-publication", out)
        self.assertEqual([], self.uploaded())

    def test_a_first_publication_goes_on_when_said_so(self) -> None:
        self.served = None
        self.index_releases = {}
        self.online = {"data-2026-05-fr": self.online["data-2026-05-fr"]}
        status, out = self.publish("--first-publication")
        self.assertEqual(0, status, out)
        self.assertIn("manifest-fetched.json", self.uploaded())

    def test_a_first_publication_is_still_guarded_by_the_repository(self) -> None:
        self.served = None
        self.index_releases = {}
        (self.data / "fetched" / "manifest.json").unlink()
        status, out = self.publish("--first-publication")
        self.assertEqual(1, status)
        self.assertIn("would vanish from the index: fetched", out)

    def test_a_country_release_made_latest_does_not_hide_the_index(self) -> None:
        """Latest names a release of heavy files: the index beside it counts."""
        self.served = None
        status, out = self.publish()
        self.assertEqual(0, status, out)
        self.assertIn(f"comparing with the index of {self.TAG}", out)

    def test_a_country_release_made_latest_still_guards(self) -> None:
        self.served = None
        (self.data / "fetched" / "manifest.json").unlink()
        self.write_catalogue()
        status, out = self.publish()
        self.assertEqual(1, status)
        self.assertIn("would vanish from the index: fetched", out)

    def test_a_stale_index_found_in_place_of_latest_is_refused(self) -> None:
        """An index older than the repository's catalogue cannot say what was
        published since: judging by it would let those cities vanish."""
        self.served = None
        catalogue = json.loads(self.catalogue.read_text())
        catalogue["generatedAt"] = "2026-08-20T00:00:00Z"
        self.catalogue.write_text(json.dumps(catalogue))
        self.index_releases[self.TAG] = {"cities": [],
                                         "generatedAt": "2026-05-01T00:00:00Z"}
        status, out = self.publish()
        self.assertEqual(1, status)
        self.assertIn(f"the newest index, {self.TAG}", out)
        self.assertIn("--latest", out)
        self.assertEqual([], self.uploaded())

    def gh_commands(self, verb: str) -> list[list[str]]:
        return [command for command in self.commands if command[0] == "gh"
                and gh_parts(command)[0][:2] == ["release", verb]]

    def test_an_existing_index_is_updated_never_deleted(self) -> None:
        local = self.data / "local" / "manifest.json"
        self.online[self.TAG]["manifest-local.json"] = sha256_of(local)
        status, out = self.publish()
        self.assertEqual(0, status, out)
        self.assertEqual([], self.gh_commands("delete"))
        self.assertNotIn(self.TAG, self.created())
        # What already matches stays; what differs goes up over it.
        self.assertNotIn("manifest-local.json", self.uploaded())
        self.assertIn("manifest-fetched.json", self.uploaded())
        upload = self.gh_commands("upload")[-1]
        self.assertIn("--clobber", upload)

    def test_the_manifest_of_a_withdrawn_city_is_removed(self) -> None:
        self.online[self.TAG]["manifest-gone.json"] = "x"
        status, out = self.publish()
        self.assertEqual(0, status, out)
        removed = [gh_parts(command)[1] for command in self.gh_commands("delete-asset")]
        self.assertEqual([["manifest-gone.json"]], removed)
        self.assertNotIn("manifest-gone.json", self.online[self.TAG])
        self.assertIn("catalogue.json", self.online[self.TAG])

    def test_latest_is_set_last(self) -> None:
        status, out = self.publish()
        self.assertEqual(0, status, out)
        last = [command for command in self.commands if command[0] == "gh"][-1]
        self.assertEqual(["release", "edit", self.TAG], gh_parts(last)[0])
        self.assertIn("--latest", last)

    def test_a_run_resumed_after_an_interrupted_index_upload(self) -> None:
        """This month's index half uploaded, then the run stopped: latest
        stayed on the previous month's index, which keeps serving and
        guarding, and the next run finishes this one and only then marks it."""
        previous = json.loads(self.catalogue.read_text())
        self.served = previous
        self.index_releases = {"data-2026-07": previous}
        local = self.data / "local" / "manifest.json"
        self.online[self.TAG] = {"manifest-local.json": sha256_of(local)}
        status, out = self.publish()
        self.assertEqual(0, status, out)
        self.assertNotIn(self.TAG, self.created())
        self.assertIn("manifest-fetched.json", self.uploaded())
        self.assertIn("catalogue.json", self.uploaded())
        self.assertNotIn("manifest-local.json", self.uploaded())
        self.assertEqual([], self.gh_commands("delete"))
        self.assertEqual([], self.gh_commands("delete-asset"))
        edits = self.gh_commands("edit")
        self.assertEqual(1, len(edits))
        self.assertEqual(self.TAG, gh_parts(edits[0])[0][2])
        last = [command for command in self.commands if command[0] == "gh"][-1]
        self.assertIs(edits[0], last)

    def test_a_configured_city_missing_from_the_index_is_never_removed(self) -> None:
        """Its manifest is online, the catalogues no longer say so: removing it
        would take a city away; the index is left untouched."""
        (self.data / "fetched" / "manifest.json").unlink()
        self.write_catalogue()
        self.served = json.loads(self.catalogue.read_text())
        status, out = self.publish()
        self.assertEqual(1, status)
        self.assertIn("refusing to remove", out)
        self.assertEqual([], self.gh_commands("delete-asset"))
        self.assertEqual([], self.gh_commands("edit"))
        self.assertNotIn("catalogue.json", self.uploaded())

    def test_the_tag_must_be_given(self) -> None:
        with mock.patch("sys.argv", ["publish_data.py"]), \
                contextlib.redirect_stderr(io.StringIO()), \
                self.assertRaises(SystemExit):
            publish_data.main()

    def test_no_release_is_created_latest(self) -> None:
        del self.online[self.TAG]
        status, out = self.publish()
        self.assertEqual(0, status, out)
        created = self.created()
        for tag in (f"{self.TAG}-fr", self.TAG):
            self.assertIn("--latest=false", created[tag])
            self.assertNotIn("--latest", created[tag])
        # The index is marked only by the edit that ends the run.
        edits = self.gh_commands("edit")
        self.assertEqual([self.TAG], [gh_parts(edit)[0][2] for edit in edits])
        self.assertIn("--latest", edits[0])

    def test_hidden_and_partial_files_do_not_unsettle_routing(self) -> None:
        routing = self.data / "local" / "routing"
        routing.mkdir()
        segment = routing / "E0_N50.rd5"
        segment.write_bytes(b"graph")
        (routing / ".DS_Store").write_bytes(b"x")
        (routing / "E5_N50.rd5.part").write_bytes(b"gr")
        manifest = json.loads((self.data / "local" / "manifest.json").read_text())
        manifest["datasets"].append({"id": "routing", "files": [{
            "name": "E0_N50.rd5", "url": "https://x/data-2026-08-fr/local-E0_N50.rd5",
            "sizeBytes": 5, "sha256": sha256_of(segment)}]})
        self.write_manifest(manifest)
        city = next(city for city in publish_data.read_cities()
                    if city["id"] == "local")
        self.assertTrue(publish_data.describes_its_files(city))

    def test_no_index_is_not_held_back(self) -> None:
        (self.data / "fetched" / "manifest.json").unlink()
        self.write_catalogue()
        status, out = self.publish("--no-index")
        self.assertEqual(0, status, out)
        self.assertEqual(["local-addresses.sqlite"], self.uploaded())

    def test_a_half_present_city_is_refused(self) -> None:
        manifest = json.loads((self.data / "local" / "manifest.json").read_text())
        second = dict(manifest["datasets"][0]["files"][0], name="tiles.mbtiles")
        manifest["datasets"].append({"id": "tiles", "files": [second]})
        self.write_manifest(manifest)
        status, out = self.publish()
        self.assertEqual(1, status)
        self.assertIn("1 of the 2 files", out)
        self.assertEqual([], self.uploaded())

    def test_files_under_a_fetched_manifest_are_described_again(self) -> None:
        """A generation cut short before its manifest, then a fetch: the files
        differ from what the manifest says, and must not go up beneath it."""
        # The fetched manifest names this run's release, so the tag alone would
        # not send it to be stamped again.
        self.write_manifest(manifest_of("fetched", f"{self.TAG}-fr",
                                        self.fetched_digest, 4))
        (self.data / "fetched" / "addresses.sqlite").write_bytes(b"regen")
        city = next(city for city in publish_data.read_cities()
                    if city["id"] == "fetched")
        self.assertTrue(city["local"])
        with mock.patch.object(publish_data, "run", self.run_command), \
                contextlib.redirect_stdout(io.StringIO()):
            stamped = publish_data.stamp_manifests([city], self.TAG, dry_run=False)
        self.assertEqual({"fetched"}, stamped)
        self.assertEqual([str(self.data / "fetched" / "manifest.json")],
                         self.restamped())

    def test_a_manifest_older_than_unchanged_files_is_left_alone(self) -> None:
        """Dates say nothing: a file touched but not changed needs no stamp."""
        old = time.time() - 3600
        os.utime(self.data / "local" / "manifest.json", (old, old))
        city = next(city for city in publish_data.read_cities()
                    if city["id"] == "local")
        with mock.patch.object(publish_data, "run", self.run_command), \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(set(), publish_data.stamp_manifests(
                [city], self.TAG, dry_run=False))

    def test_a_manifest_describing_other_files_is_stamped_again(self) -> None:
        self.index.write_bytes(b"NEW")
        city = next(city for city in publish_data.read_cities()
                    if city["id"] == "local")
        with mock.patch.object(publish_data, "run", self.run_command), \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual({"local"}, publish_data.stamp_manifests(
                [city], self.TAG, dry_run=False))


class OnlineDigests(unittest.TestCase):
    """Only a missing release is "absent"; any other failure stops."""

    def ask(self, returncode: int, stderr: str):
        answer = subprocess.CompletedProcess([], returncode, "", stderr)
        with mock.patch.object(publish_data.subprocess, "run", return_value=answer):
            return publish_data.online_digests("data-2026-08", REPO)

    def test_a_missing_release_is_none(self) -> None:
        self.assertIsNone(self.ask(1, "gh: Not Found (HTTP 404)"))

    def test_a_failing_gh_raises(self) -> None:
        for stderr in ("error connecting to api.github.com",
                       "gh: API rate limit exceeded (HTTP 403)",
                       "gh: Bad credentials (HTTP 401)"):
            with self.assertRaises(publish_data.PublishError):
                self.ask(1, stderr)


class LitterInTheRoutingFolder(unittest.TestCase):
    """build_manifest.py describes every file of the routing folder, so a
    .DS_Store or a partial download there would go out to every phone."""

    def test_hidden_and_partial_files_are_not_described(self) -> None:
        import build_manifest
        routing = next(dataset for dataset in build_manifest.DATASETS
                       if dataset.identifier == "routing")
        with TemporaryDirectory() as directory:
            folder = Path(directory) / "routing"
            folder.mkdir()
            (folder / "E0_N50.rd5").write_bytes(b"graph")
            (folder / ".DS_Store").write_bytes(b"x")
            (folder / "E5_N50.rd5.part").write_bytes(b"gr")
            entry = build_manifest.describe(routing, Path(directory),
                                            "https://x", "data-2026-08-fr", "pony")
            self.assertEqual(["E0_N50.rd5"],
                             [file["name"] for file in entry["files"]])

    def test_a_folder_of_litter_alone_is_missing(self) -> None:
        import build_manifest
        routing = next(dataset for dataset in build_manifest.DATASETS
                       if dataset.identifier == "routing")
        with TemporaryDirectory() as directory:
            folder = Path(directory) / "routing"
            folder.mkdir()
            (folder / ".DS_Store").write_bytes(b"x")
            with self.assertRaises(build_manifest.ManifestError):
                build_manifest.describe(routing, Path(directory),
                                        "https://x", "data-2026-08-fr", "pony")


class IndexStandingInForLatest(unittest.TestCase):
    """served_index when latest serves no catalogue, gh and the host faked at
    the level of the command and of the URL: which release is the index."""

    def serve(self, releases: list[dict], catalogues: dict[str, dict],
              not_before: str | None = None, failing: bool = False):
        pages = {CATALOGUE_URL: 404}
        for tag, catalogue in catalogues.items():
            url = fetch_manifests.release_url(REPO, tag, "catalogue.json")
            pages[url] = json.dumps(catalogue).encode()
        urlopen, self.asked = host(pages)
        gh, self.gh_asked = fake_gh(releases, failing)
        with mock.patch.object(fetch_manifests.subprocess, "run", gh), \
                mock.patch.object(fetch_manifests.urllib.request, "urlopen", urlopen):
            return fetch_manifests.served_index(CATALOGUE_URL, REPO, not_before)

    def test_the_newest_published_index_is_chosen(self) -> None:
        """Sorted by date, not by listing order; drafts, pre-releases and
        releases of heavy files are passed over."""
        releases = [
            release("data-2026-04", "2026-04-02T00:00:00Z"),
            release("data-2026-08-fr", "2026-08-20T00:00:00Z"),
            release("data-2026-08", "2026-08-21T00:00:00Z", isDraft=True),
            release("data-2026-09", "2026-09-01T00:00:00Z", isPrerelease=True),
            release("data-2026-05", "2026-05-02T00:00:00Z"),
        ]
        catalogues = {tag: {"cities": [], "generatedAt": f"{tag}"}
                      for tag in ("data-2026-04", "data-2026-08",
                                  "data-2026-09", "data-2026-05")}
        index = self.serve(releases, catalogues)
        self.assertEqual("data-2026-05", index.release)
        # Asked by URL, newest first, the drafts and pre-releases never.
        asked = [url.rsplit("/", 2)[-2] for url in self.asked[1:]]
        self.assertEqual(["data-2026-08-fr", "data-2026-05"], asked)
        list_command = self.gh_asked[0]
        self.assertIn("isPrerelease", " ".join(list_command))

    def test_none_when_no_release_holds_one(self) -> None:
        releases = [release("data-2026-08-fr", "2026-08-20T00:00:00Z")]
        self.assertIsNone(self.serve(releases, {}))

    def test_an_index_older_than_the_repository_catalogue_is_refused(self) -> None:
        releases = [release("data-2026-05", "2026-05-02T00:00:00Z")]
        catalogues = {"data-2026-05": {"cities": [],
                                       "generatedAt": "2026-05-01T00:00:00Z"}}
        with self.assertRaises(fetch_manifests.FetchError) as raised:
            self.serve(releases, catalogues, not_before="2026-08-20T00:00:00Z")
        self.assertIn("gh release edit", str(raised.exception))

    def test_an_index_as_recent_as_the_repository_catalogue_is_used(self) -> None:
        releases = [release("data-2026-08", "2026-08-21T00:00:00Z")]
        catalogues = {"data-2026-08": {"cities": [],
                                       "generatedAt": "2026-08-20T00:00:00Z"}}
        index = self.serve(releases, catalogues, not_before="2026-08-20T00:00:00Z")
        self.assertEqual("data-2026-08", index.release)

    def test_a_failing_gh_is_never_taken_for_no_index(self) -> None:
        with self.assertRaises(fetch_manifests.FetchError):
            self.serve([], {}, failing=True)


class Marker(unittest.TestCase):

    def test_the_marker_is_written_before_the_manifest(self) -> None:
        """Interrupted between the two, a fetched manifest must not be left
        without its marker, where it would pass for a generated one."""
        with TemporaryDirectory() as directory:
            target = Path(directory) / "pony" / "manifest.json"
            with mock.patch.object(Path, "replace", side_effect=OSError("cut")), \
                    self.assertRaises(OSError):
                fetch_manifests.write_fetched(target, b"{}", replace=False)
            self.assertFalse(target.exists())
            self.assertTrue(fetch_manifests.marker_of(target).exists())
            self.assertFalse(fetch_manifests.is_fetched(target))

    def test_the_marker_holds_the_digest_of_the_manifest(self) -> None:
        with TemporaryDirectory() as directory:
            target = Path(directory) / "pony" / "manifest.json"
            fetch_manifests.write_fetched(target, b"{}", replace=False)
            self.assertEqual(hashlib.sha256(b"{}").hexdigest(),
                             fetch_manifests.marker_of(target).read_text().strip())


if __name__ == "__main__":
    unittest.main()
