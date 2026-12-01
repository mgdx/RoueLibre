"""Bringing back the published manifests of the cities not generated here.

Nobody keeps every city on one disk, and the index release is re-created from
``data/out``: a city whose manifest is missing there vanishes from every phone.
These cases hold what ``fetch_manifests.py`` must do about it — fetch what is
published, never overwrite a regenerated city, refuse what is not a manifest of
the network asked for — and what ``publish_data.py`` must then do with a
manifest that came without its files. No case goes out on the network.
"""

from __future__ import annotations

import contextlib
import io
import json
import urllib.error
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import mock

import fetch_manifests
import publish_data
from build_manifest import sha256_of

URL = "https://example.invalid/releases/latest/download/manifest-{id}.json"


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
                "url": f"https://example.invalid/releases/download/{tag}/"
                       f"{network}-addresses.sqlite",
                "sizeBytes": size,
                "sha256": digest,
            }],
        }],
    }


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


class FetchManifests(unittest.TestCase):

    def setUp(self) -> None:
        self.directory = TemporaryDirectory()
        root = Path(self.directory.name)
        self.cities = root / "cities"
        self.data = root / "out"
        self.cities.mkdir()
        self.data.mkdir()

    def tearDown(self) -> None:
        self.directory.cleanup()

    def run_tool(self, pages: dict, *arguments: str) -> tuple[int, str, list[str]]:
        urlopen, asked = host(pages)
        out = io.StringIO()
        with mock.patch.object(fetch_manifests.urllib.request, "urlopen", urlopen), \
                contextlib.redirect_stdout(out), \
                contextlib.redirect_stderr(out):
            status = fetch_manifests.main(
                ["--cities-dir", str(self.cities), "--data-dir", str(self.data),
                 *arguments])
        return status, out.getvalue(), asked

    def target(self, network: str) -> Path:
        return self.data / network / "manifest.json"

    def test_a_published_manifest_is_downloaded_where_the_tools_look(self) -> None:
        write_config(self.cities, "pony")
        body = json.dumps(manifest_of("pony")).encode()
        status, out, _ = self.run_tool({URL.format(id="pony"): body})
        self.assertEqual(0, status)
        self.assertEqual(body, self.target("pony").read_bytes())
        self.assertIn("1 downloaded", out)

    def test_a_local_manifest_is_never_overwritten_nor_asked_for(self) -> None:
        write_config(self.cities, "pony")
        self.target("pony").parent.mkdir()
        self.target("pony").write_text("regenerated here")
        body = json.dumps(manifest_of("pony")).encode()
        status, out, asked = self.run_tool({URL.format(id="pony"): body})
        self.assertEqual(0, status)
        self.assertEqual("regenerated here", self.target("pony").read_text())
        self.assertEqual([], asked)
        self.assertIn("1 already present", out)

    def test_a_city_never_published_is_listed_and_the_others_carry_on(self) -> None:
        write_config(self.cities, "alpha")
        write_config(self.cities, "beta")
        body = json.dumps(manifest_of("beta")).encode()
        status, out, _ = self.run_tool({URL.format(id="beta"): body})
        self.assertEqual(0, status)
        self.assertFalse(self.target("alpha").exists())
        self.assertTrue(self.target("beta").exists())
        self.assertIn("1 never published", out)
        self.assertIn("alpha", out)

    def test_a_manifest_of_another_network_is_refused(self) -> None:
        write_config(self.cities, "pony")
        body = json.dumps(manifest_of("horse")).encode()
        status, out, _ = self.run_tool({URL.format(id="pony"): body})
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

    def test_a_dry_run_asks_and_writes_nothing(self) -> None:
        write_config(self.cities, "pony")
        body = json.dumps(manifest_of("pony")).encode()
        status, out, asked = self.run_tool({URL.format(id="pony"): body}, "--dry-run")
        self.assertEqual(0, status)
        self.assertEqual([URL.format(id="pony")], asked)
        self.assertFalse((self.data / "pony").exists())
        self.assertIn("1 would be written", out)

    def test_network_names_the_cities_fetched(self) -> None:
        write_config(self.cities, "alpha")
        write_config(self.cities, "beta")
        pages = {URL.format(id=network): json.dumps(manifest_of(network)).encode()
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

    def test_a_server_error_stops_the_tool(self) -> None:
        write_config(self.cities, "pony")
        status, out, _ = self.run_tool({URL.format(id="pony"): 502})
        self.assertEqual(1, status)
        self.assertIn("HTTP 502", out)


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

        # Regenerated here: its file, then its manifest, so it is not stale.
        write_config(self.cities, "local")
        (self.data / "local").mkdir()
        index = self.data / "local" / "addresses.sqlite"
        index.write_bytes(b"new")
        self.write_manifest(manifest_of("local", f"{self.TAG}-fr",
                                        sha256_of(index), 3))
        # Fetched: a manifest of another tag, and none of its files.
        write_config(self.cities, "fetched")
        self.fetched_digest = "f" * 64
        self.write_manifest(manifest_of("fetched", "data-2026-05-fr",
                                        self.fetched_digest, 4))
        self.write_catalogue()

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
        self.catalogue.write_text(json.dumps({"cities": entries}))

    def run_command(self, command: list[str], dry_run: bool = False) -> str:
        self.commands.append(command)
        if dry_run:
            return ""
        if command[:3] == ["gh", "release", "upload"]:
            release = self.online.setdefault(command[3], {})
            for argument in command[7:]:
                release[Path(argument).name] = sha256_of(Path(argument))
        elif command[:3] == ["gh", "release", "delete"]:
            self.online.pop(command[3], None)
        return ""

    def publish(self, *arguments: str) -> tuple[int, str]:
        out = io.StringIO()
        authenticated = mock.Mock(returncode=0)
        with mock.patch.object(publish_data.subprocess, "run",
                               return_value=authenticated), \
                mock.patch.object(publish_data, "run", self.run_command), \
                mock.patch.object(publish_data, "online_digests",
                                  lambda tag, repo: self.online.get(tag)), \
                mock.patch.object(publish_data, "verify", return_value=True), \
                mock.patch("sys.argv", ["publish_data.py", "--tag", self.TAG,
                                        *arguments]), \
                contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            status = publish_data.main()
        return status, out.getvalue()

    def uploaded(self) -> list[str]:
        return sorted(Path(argument).name
                      for command in self.commands
                      if command[:3] == ["gh", "release", "upload"]
                      for argument in command[7:])

    def test_a_fetched_manifest_is_neither_restamped_nor_sent(self) -> None:
        status, out = self.publish()
        self.assertEqual(0, status, out)
        self.assertFalse(any("build_manifest.py" in " ".join(command)
                             for command in self.commands))
        self.assertEqual(["catalogue.json", "local-addresses.sqlite",
                          "manifest-fetched.json", "manifest-local.json"],
                         self.uploaded())
        # Back in the index as it was published.
        published = json.loads(
            (self.data / "fetched" / "manifest.json").read_text())
        self.assertEqual("data-2026-05-fr", published["releaseTag"])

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
        self.assertEqual([], self.uploaded())

    def test_the_online_index_catches_a_catalogue_rebuilt_without_it(self) -> None:
        """build_catalogue.py run on the partial data/out says the city was
        never generated; the index online still says otherwise."""
        (self.data / "fetched" / "manifest.json").unlink()
        self.write_catalogue()
        status, out = self.publish()
        self.assertEqual(1, status)
        self.assertIn("would vanish from the index: fetched", out)

    def test_a_withdrawn_city_still_in_the_online_index_is_let_go(self) -> None:
        self.online[self.TAG]["manifest-gone.json"] = "x"
        status, out = self.publish()
        self.assertEqual(0, status, out)

    def test_no_index_is_not_held_back(self) -> None:
        (self.data / "fetched" / "manifest.json").unlink()
        self.write_catalogue()
        self.online[self.TAG]["manifest-fetched.json"] = "x"
        status, out = self.publish("--no-index")
        self.assertEqual(0, status, out)
        self.assertEqual(["local-addresses.sqlite"], self.uploaded())


if __name__ == "__main__":
    unittest.main()
