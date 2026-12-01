# Generating the offline datasets

These scripts produce the three files the application downloads on first
launch: the base map, the routing graph and the address index. They are
versioned here so the data can be regenerated without depending on anyone —
that is one of the two safeguards `SPEC.md` §4.4 requires, the other being
manual import in the application.

## In one command

```bash
tools/generate_all.sh --city config/cities/rennes.json
```

That is the whole command for any of the configured conurbations. The
OpenStreetMap extract and the address-base departments come from the
configuration's `dataSources` block, derived from the reference box;
`--region` and `--departments` override them where a box reaches a sliver of a
neighbouring department the sampling missed.

## Finding the networks in the first place

`config/cities/` holds one file per network served, and those files are not
written by hand:

```bash
python3 tools/discover_networks.py    # calls every feed on earth, writes the list
python3 tools/add_city.py --list      # what it would add, and under what name
python3 tools/add_city.py --all       # writes the configurations
python3 tools/build_catalogue.py      # re-derives the catalogue from them
```

`discover_networks.py` reads the catalogues `SPEC.md` §4.1 accepts — the GBFS
registry `systems.csv`, France's national access point, and the hand-checked
addresses of `config/extra-feeds.json` — calls every address they publish,
and keeps only what this application can actually serve: stations with real
docks, a fleet holding bicycles and no car, at least ten stations, a box that
still describes a conurbation, a feed needing no key. It then places what it
kept: Geofabrik's extract index says which OpenStreetMap extract covers the
box, the GeoNames gazetteer names the municipalities the stations stand in, and
France's geographic API says which Base Adresse Nationale extracts to download.
The reasoned list it produces, rejections included, is
[`docs/networks.md`](../docs/networks.md); the same survey in machine-readable
form lands in `data/networks.json`.

Calling sixteen hundred feeds takes the better part of an hour. `--country FR`
restricts it to one country, and `--offline` re-renders the report from the
last survey without calling anything.

`add_city.py` turns each surveyed network into a configuration: verified feed
address, network and authority names, licence, reference box recomputed against
the live feed, opening framing, and the sources a generation run needs. It
never touches a configuration that already exists unless told to.

Two passes say otherwise, each over the cities already served and each narrow
enough to leave the rest of the file alone. `--refresh-sources` derives the
`dataSources` block again from the box each configuration carries, a network
having extended over a border since — or, as Washington had, having been
written against extracts that were never those of its own box. A French
box's departments are left as `compute_bbox.py` wrote them from that same box;
the survey's are taken only where a configuration names none.
`--refresh-names` names the configurations whose `displayName` is still
their own identifier — the city list read "bogota-bikebogota — Bogotá" — and
touches nothing else: a name derived correctly, or settled by hand, is none of
its business, and the identifier itself never moves, since it names the
directory a city's data lives in on the device. Run
`python3 tools/build_catalogue.py` after it.

## Publishing what was generated

```bash
python3 tools/publish_data.py --tag data-YYYY-MM --dry-run   # what it would do
python3 tools/publish_data.py --tag data-YYYY-MM             # does it
```

`--tag` is required: it names the index release, and the country releases take
it with `-<country>`. Publishing to an existing tag updates it; a new month's
tag creates a new index beside the old one, which keeps serving until the new
one is marked *latest*. The `--release-tag` given to `generate_all.sh` does not
have to match: a manifest whose tag is not `<tag>-<country>` is stamped again
before anything is sent.

Needs `gh` and a `gh auth login`. Re-runnable: an asset already online is left
alone, so an interrupted upload is finished by running it again.

**One release per country, and a last one holding the index.** GitHub allows
**1,000 assets per release** — the message is `file_count limited to 1000
assets per release` — and the conurbations served come to more than a thousand
files, three or four each. The heavy files therefore go to `data-<tag>-fr`,
`data-<tag>-de`, `data-<tag>-jp`; even the largest country stays far below the
ceiling as networks grow.

The last release, `data-<tag>`, holds nothing but the catalogue and one
manifest per city. It exists because the application asks for
`releases/latest/download/manifest-<network>.json`, and *latest* names one
release of the repository, the newest unless told otherwise: every manifest
must sit in one release, and that release must be *latest*. Hence the rules the
script enforces:

- **The index is updated after everything else, and never deleted.** Every
  manifest whose digest differs goes up over the old one (`--clobber`), the
  catalogue last.
- **Only the index is *latest*, and only once complete.** Every release is
  created `--latest=false`, since gh would otherwise make each new one
  *latest*; the index is marked with `gh release edit <tag> --latest` at the
  end of every run, after its last manifest went up. Until then the previous
  index keeps serving.
- **Only a withdrawn city's manifest is removed** — one whose city has no
  configuration left. A manifest online for a configured city missing from
  `data/out` stops the run before the index is touched.

Publish data any other way and the manifests become unreachable without a
single URL changing. Since the index is never deleted, a run interrupted
anywhere is finished by running it again: what is already online under the
right digest is left alone.

When *latest* serves no catalogue — a country release made *latest* by hand, or
an index whose mark an interrupted run never set — the guard and
`fetch_manifests.py` read the newest release holding a catalogue instead: `gh
release list`, read-only, then each candidate's
`releases/download/<tag>/catalogue.json`. Drafts and pre-releases are passed
over, and an index generated before the repository's catalogue is refused
rather than trusted. When no release holds one at all, both stop unless given
`--first-publication`, which only a first publication explains; the catalogue
in the repository then guards alone.

A city's files are found from its country, which its configuration already
declares. Nothing records where a file went, so a partial upload never leaves a
registry to reconcile: run it again and it resumes.

### Publishing after a partial regeneration

The index is made to match `data/out`, and a city whose manifest is not
there would vanish from it: every phone then gets a 404 for that city's manifest,
and the city can no longer be downloaded. Nobody keeps every city on one disk,
so after regenerating a few of them, bring the manifests of the others back
before publishing:

```bash
tools/generate_all.sh --city config/cities/<city>.json   # each city to regenerate
python3 tools/fetch_manifests.py --dry-run   # what it would fetch
python3 tools/fetch_manifests.py             # the published manifest of every other city
python3 tools/build_catalogue.py             # sizes read from the complete data/out
python3 tools/publish_data.py --tag data-YYYY-MM --dry-run --network <city> --network …
python3 tools/publish_data.py --tag data-YYYY-MM --network <city> --network …
```

`fetch_manifests.py` first reads the published catalogue — the `catalogueUrl`
of `config/catalogue.json` — and stops if it does not answer: the index would be
missing or the URL wrong, and every city would look unpublished. It then
downloads, for each configured city with no `data/out/<id>/manifest.json`, the
manifest its configuration's `dataRelease.manifestUrl` points to, checks that it
is a manifest of that network whose files sit in `--repo` under its own release
tag, and writes it beside a `manifest.fetched` marker holding its digest.

- **It never overwrites a generated manifest**, and writes nothing into a
  directory holding data files without a manifest — a generation cut short.
- A 404 is listed as never published, unless a catalogue, in the repository or
  online, gives the city a size: then its manifest has gone missing, and that is
  an error.
- An unreachable host stops the tool.
- `--refresh` downloads again the manifests it fetched before, those whose
  marker still matches; one regenerated since is left alone.
- `--network` narrows it to some cities, `--data-dir` points it elsewhere.

`publish_data.py` recognises a manifest without its files: it neither restamps
nor uploads anything for that city, which goes back into the index byte for
byte, its files staying in the release its URLs already name. Naming such a city
in `--network` is refused.

**Name the regenerated cities with `--network`.** Without it, every city
holding its files on this disk is stamped again if its files differ from its
manifest and compared with what is online — cities regenerated earlier for
another reason, or left half-way, would go out with this run although nobody
meant to publish them. Naming the cities keeps the run to what was just
regenerated; the index still carries every manifest in `data/out`.

Before updating the index, `publish_data.py` refuses to go on if a city the
catalogue in the repository or the one online gives a size to has no manifest in
`data/out`, and names those cities. The online catalogue is the one *latest*
serves, whatever the tag of the run, and it must answer. The usual cause is a
city not fetched; the other is a city published with `--no-index` whose manifest
was since lost, which never reached an index to fetch it from and has to be
regenerated. `--no-index` leaves the index alone and skips that check.

## Keeping the figures honest

```bash
python3 tools/update_readme_figures.py           # rewrites what is stale
python3 tools/update_readme_figures.py --check   # exit 1 if anything is stale
```

`README.md` and `docs/offline-data.md` quote the same handful of figures several
times each — how many networks are served, in how many countries, how many
stations they hold, what a median city weighs, what the release APK weighs. Each
appears in a badge, in a feature and in a sentence, and written by hand the first
network added would leave some of those places lying with nothing to say which
one is right.

So none of them is written by hand. The counts and the median size are read from
`config/catalogue.json`, which `build_catalogue.py` derives from the
configurations and the manifests; the APK sizes are read from the release APKs
themselves, under `app/build/outputs/apk/release/`, so the figure is the file's
own size and not a memory of it. **Run it after `build_catalogue.py`, and after
`./gradlew assembleRelease` when the application's own weight is what changed** —
with no release build on disk it leaves those two figures alone and says so,
rather than inventing them. It refuses to pass silently over a sentence it cannot
find: a figure whose place has been reworded is an error, not a no-op. Only the
figures move; the hand wrapping around them is the author's.

## Prerequisites

```bash
sudo apt install osmium-tool tippecanoe default-jdk python3-yaml curl
```

**Use `/usr/bin/python3`, not conda's.** Some distributions' Python builds their
`sqlite3` module without FTS4, the only full-text search engine guaranteed on
the Android versions the application targets. The index script refuses to run in
that case, with a message saying so.

Expect around **6 GB** of temporary disk space and **5 minutes** on a 16-core
machine, most of which is downloading the sources.

## The scripts, in the order they run

| Script | Role |
|---|---|
| `discover_networks.py` | Surveys every GBFS feed of every country, keeps the docked bike networks, writes `docs/networks.md` |
| `add_city.py` | Turns a surveyed network into a `config/cities/*.json` |
| `compute_bbox.py` | Computes the reference bounding box and the map's opening framing from the GBFS feed's stations, and writes them into the city configuration |
| `build_tiles.py` | Produces `tiles.mbtiles` from an OpenStreetMap extract |
| `build_routing.py` | Produces the BRouter `*.rd5` graph |
| `build_address_index.py` | Produces `addresses.sqlite`, from the Base Adresse Nationale in France and from the OpenStreetMap extract everywhere else |
| `build_manifest.py` | Describes the release: sizes, SHA-256 digests, URLs |
| `build_catalogue.py` | Derives the catalogue of served cities from their configurations, and lists the withdrawn ones from `config/withdrawn-cities.json` |
| `refresh_normalization_fixtures.py` | Recomputes the normalisation reference cases after the shared rules change |
| `fetch_manifests.py` | Downloads the published manifest of every configured city not generated locally, so the index can be updated whole |
| `publish_data.py` | Uploads the generated sets to the `RoueLibre-data` releases, at the addresses the manifests name |
| `update_readme_figures.py` | Copies the counts, the median dataset size and the APK sizes into `README.md` and `docs/offline-data.md` |
| `expand_changelogs.py` | Copies each release's fastlane notes to the per-architecture version codes F-Droid reads them under |

Shared modules: `city_config.py` (reading the city configuration and the box's
geometry) and `address_normalization.py` (street-name normalisation, applied by
the application too).

## Configuration files

| File | Contents |
|---|---|
| `config/cities/<city>.json` | Everything specific to a conurbation: network, GBFS feed URL, bounding box, centring, the extracts its data is cut from. **The only place** these values exist |
| `config/catalogue.json` | The index of those configurations, derived from them |
| `tools/map_features.yaml` | The allowlist of objects kept in the base map, and the list of those deliberately excluded |
| `config/address-normalization/<language>.json` | Street-name normalisation rules, one file per language, shared with the application |
| `config/extra-feeds.json` | Auto-discovery addresses found outside the public catalogues, each with the page it was read from |

## Street-name normalisation, one file per language

`config/address-normalization/<language>.json` is what makes a typed street
meet an indexed one: it lowercases, folds the letters accent removal cannot
reach, strips accents and punctuation, expands abbreviations, and splits a
leading way type off the proper name so that "gambetta" finds "rue Gambetta".

**There is one file per language because a street type is a word of a
language.** "Rue" and "boulevard" say nothing about a Warsaw address, where the
word is *ulica* and the abbreviation *ul.*; "Straße" is typed *Strasse* by half
of Germany, and no accent removal folds a ß. The language meant is the one the
**address base** is written in, not the one the interface speaks: an index
built over Antwerp is searched in Dutch whatever the phone is set to. The index
records which file it was built with, and the application reads it back from
there — the two ends therefore cannot be paired wrongly.

Each file covers a whole language, not one city. Two reasons:

* an address base carries its country's abbreviations — the DGFiP's way-type
  codes `ALL`, `CHE`, `MTE`, `RLE`, `LD`, `TRA`, `PRV` in France, `ul.`, `al.`,
  `pl.` in Poland, `Str.`, `Cd.`, `Sk.` elsewhere — and a code left unexpanded
  is a street nobody finds by typing its name in full;
* a conurbation names its ways in its own words. *Traverse* and *vallon* are
  Marseille, *montée* and *traboule* Lyon, *courée* and *drève* the North,
  *venelle* and *hent* Brittany, *cavée* Normandy, *carriera* and *cami* the
  Occitan south, *ravine*, *morne* and *habitation* Guadeloupe and Réunion;
  *calle*, *calzada* and *cerrada* are Spanish America, *calle* and
  *fondamenta* Venice. Leaving a region's vocabulary out costs its inhabitants
  the type/name split.

A language with no file of its own falls back on English — plain folding, no
street type, which still finds a street typed in full. Writing one is a pull
request against a single JSON file, and `reference-<language>.json` in the
test fixtures proves it the day it lands rather than the day a city speaking
it has its data generated.

After editing the rules, recompute the reference cases the Kotlin test replays:

```bash
python3 tools/refresh_normalization_fixtures.py   # --check to see without writing
```

Read its diff. A case that moves is a street whose split has changed, and
whether that is an improvement is a judgement no script can make.

## The reference bounding box

The three datasets share a single box, **derived from the stations
themselves**: their enclosing rectangle, widened by 3 km. It is never written by
hand — `compute_bbox.py` recomputes it on every regeneration and writes it back
into the city configuration, which makes it follow extensions of the network by
itself.

It is deliberately not the metropolis's administrative boundary, which would
cover vast rural areas without a single station and would inflate all three sets
for nothing.

**A feed does not always hold one conurbation.** `compute_bbox.py` gathers the
stations into clusters — 25 km from one member is enough to join one — and sets
aside those that are both over 100 km from the most populous cluster and
smaller than a tenth of the network (`SPEC.md` §4). Careem BIKE publishes 206
stations in Dubai and 6 in Medina, 1,580 km away, and the box drawn around both
measured 1,612 km by 100. Every cluster set aside is named in the log, with its
size, its distance and one of its stations; nothing is dropped in silence. A
network legitimately spread over a region is *not* touched by this — Nicosia
puts 14 % of its stations on the far side of Cyprus and keeps them. Where the
rule would still cut a network's own towns off, its configuration can say so:
`"keepDistantClusters": true` in the `boundingBox` block, written by hand and
read by `compute_bbox.py` and `sample_stations.py`, keeps every cluster and
logs it as kept; `add_city.py --overwrite` draws the box the same way and
writes the key back, its comment with it. BreizhGo carries it, for its three
stations in Ille-et-Vilaine.

**A box that shrinks takes its old files with it.** A city's output directory
is never wiped between runs — `tiles.mbtiles` and `addresses.sqlite` cost hours
and a run resumed after a failed step must find them where it left them — so
the graph, the one dataset made of several files named after the 5°×5° square
each covers, is where a correction leaves debris. Careem BIKE's box went from
1,612 km wide to 45 and the run that followed produced the two squares it now
needs, beside the eight of the desert between Medina and the Emirates that the
old one had asked for. `build_manifest.py` lists what the directory holds, so
the manifest announced ten files and 11.8 MB of graph instead of two and 4.0 —
7.7 MB a Dubai user would have downloaded for nothing. `build_routing.py` now
removes, after copying its output, every `*.rd5` this run did not produce, and
names each one with its size in the log. It touches nothing else: sources and
caches live in `data/osm/`, `data/ban/`, `data/cache/` and `data/work/`, and
the two single-file datasets are not its to remove.

**The map's opening centre comes from the same reading**: the median of the
positions of the most populous cluster, at the zoom that frames that cluster.
Not the middle of the rectangle, which for Dubai fell 769 km from the nearest
bike. A centring already in the file is left alone as long as it still shows
the network.

## Running the tests

The Python side has its own tests, and they go out on no network:

```bash
python3 -m unittest discover --start-directory tools/tests --top-level-directory tools
```

`tools/tests/test_city_framing.py` reads every `config/cities/*.json` and fails
on a city whose map opens with none of its recorded stations within a
screenful. That is the check Dubai went through: its data was complete and
correct on the device, and the map simply opened somewhere else.

## Sizes obtained over the Lille box

Real measurements from 12 August 2026, over a box of 442 km² (21.2 × 20.9 km)
derived from 268 stations.

| Set | `SPEC.md` budget | Obtained | |
|---|---|---|---|
| Base map | 30 – 60 MB, ceiling 200 | **36.4 MB** | 4,195 tiles, zooms 10 to 16 |
| Routing graph | 15 – 40 MB | **1.7 MB** | a single `E0_N50.rd5` file |
| Address index | 13 – 28 MB | **6.0 MB** | 11,090 streets, 286,028 numbers |
| **Total downloaded** | | **44.1 MB** | |

Breakdown of the base map: the building footprints, present from zoom 15 on,
account for over half of it on their own. That is the first lever to pull if
the ceiling were reached on another city — raising their `minZoom` to 16, or
dropping the layer.

## Sizes obtained over the seventy French networks

Generated in one run on 12 August 2026, 2 h 15 on a sixteen-core machine, the
sources already downloaded.

| | |
|---|---|
| Total | **1.08 GB** for 70 conurbations |
| Median | **10.9 MB** per conurbation, all three sets together |
| Lightest | Auray, **3.2 MB** |
| Heaviest | Paris, **143.0 MB** — 114.9 of base map, 20.9 of addresses, 7.2 of routing |

Paris is the only one over 60 MB, and it stays well under the 300 MB
`SPEC.md` §4.2 sets as the figure to design for. Since a network is no longer
refused for the ground its stations cover, regional feeds have joined the list
and some exceed that figure — their weight is announced before the download,
never worked around. Its box holds 1.24 million building
footprints against 78,000 for Lille, which is the whole of the difference.

## Regenerating the embedded fonts

Bricolage Grotesque is distributed as a variable font, but
`fontVariationSettings` only exists from API 28 while the application targets
API 26: on an Android 8 the requested weights would be ignored and the titles
would render thin. Two static instances are therefore frozen at the only weights
used.

```bash
pip install fonttools
python3 -m fontTools.varLib.instancer BricolageGrotesque.ttf \
    wght=700 wdth=100 opsz=24 -o bricolage_bold.ttf
python3 -m fontTools.varLib.instancer BricolageGrotesque.ttf \
    wght=600 wdth=100 opsz=24 -o bricolage_semibold.ttf
```

The two files weigh 182 kB in total, against 408 kB for the complete variable
font: the compatibility constraint also lightened the APK. Atkinson Hyperlegible
is already static and is embedded as it is.

The map's own glyphs are cut from those fonts by `node tools/build_glyphs.js`,
and it produces **every range of the Basic Multilingual Plane**, 354 kB in all.
That is not thoroughness for its own sake: a range MapLibre asks for and does
not find fails the tile whose label needed it, and nothing of that tile is
drawn — one Romanian letter emptied Hunedoara's map of its streets, its river
and its parks. A range the font does not cover answers in forty-four bytes, so
the whole plane costs little and no place name can blank a map again.

## Sources and licences

| Source | Use | Licence |
|---|---|---|
| [OpenStreetMap](https://www.openstreetmap.org) ([Geofabrik](https://download.geofabrik.de/) extracts) | base map, routing graph, landmarks | ODbL |
| [Water polygons](https://osmdata.openstreetmap.de/data/water-polygons.html) of osmdata.openstreetmap.de, made from OpenStreetMap's coastlines | the sea on the base map | ODbL |
| [Base Adresse Nationale](https://adresse.data.gouv.fr/) | house numbers | ODbL |
| [BRouter](https://github.com/abrensch/brouter) 1.7.10 | routing graph generator | MIT |
| [SRTM 1″](https://registry.opendata.aws/terrain-tiles/) through *terrain-tiles* | the graph's elevation data | public domain |
| The network's GBFS feed | reference bounding box, availability | see the city configuration |

The BRouter archive is verified by SHA-256 digest before use: the generator's
version is pinned, as the build's reproducibility requires.

## Implementation notes

**Downloading the sources.** Every source is fetched under a temporary name,
checked — `gzip -t` for the address base, `osmium fileinfo` for an extract —
and only then given its final name. Two reasons, both met in practice.
`adresse.data.gouv.fr` drops its stream in mid-body on about one request in
three, and curl's `--retry` does not replay that: it covers timeouts, refused
connections, 429 and 5xx, not a transfer that dies after a 200, which is why
`--retry-all-errors` is passed. And curl writes as it goes, so a transfer
interrupted at the final name leaves a truncated file that the "already
present" test takes for a complete download, every later run reusing it and
failing three steps away. That host is also asked in HTTP/1.1, which it
survives; Geofabrik served 164 extracts over HTTP/2 without one failure and is
left alone.

**The sea.** OpenStreetMap has no sea polygon: the sea exists there only as
`natural=coastline` lines, and a regional extract holds them cut wherever the
region ends, so no tag filter turns them into an area. Before, the map of a
coastal city drew its sea in the colour of the land, the dotted municipal
boundary alone marking the shore. The water polygons that
osmdata.openstreetmap.de derives from those same coastlines close that gap:
`generate_all.sh` fetches the split version in WGS 84 once, some 900 MB,
resuming the transfer if it drops, and unpacks it into
`data/osm/water-polygons-split-4326/`, where it is reused like an extract.
`build_tiles.py` picks the pieces holding water inside the box — reading the
shapefile with the standard library, no geographic library involved — and
tippecanoe cuts them to the box as it cuts every layer.

They are built in **a tippecanoe pass of their own, which is never thinned**,
and tile-join puts them into the `water` layer, the one marked `includeSea` in
`map_features.yaml`. Thinning drops whole features in the densest tiles, and a
dropped piece of sea would be a square of land in the middle of the water. The
sea is therefore drawn exactly as a lake is, light and dark themes alike, and
an inland box gets nothing from it — its tiles come out byte for byte as they
were.

The file is not refreshed by itself, any more than the extracts are. Every run
of `build_tiles.py` prints the date of the OpenStreetMap data it was made from
(`Sea     : water polygons of …`); to take a newer one, delete
`data/osm/water-polygons-split-4326/` and run `generate_all.sh` again. A
`water_polygons.qix` lying in that directory is a leftover of the first
version of this pipeline, which used GDAL: nothing reads it, and it can be
deleted.
`python3 tools/sea_polygons.py --list-coastal` names the networks whose box
reaches the sea — 84 of 365 on 1 December 2026 — which are the ones whose map
changes when it is refreshed. A few of them look inland and are not mistakes:
Zagreb's network runs bikes down to the Adriatic coast, and its box with it;
Nicosia's box spans the island to Larnaca and Limassol; and OpenStreetMap draws
the coastline up the tidal estuaries — the Forth to Stirling, the Weser to
Bremen — and around Montpellier's lagoons, which the box reaches at Palavas.

**Which extracts a box is cut from.** The box is sampled every kilometre of
ground and each sample takes the smallest extract holding it. Every kilometre
because an extract narrower than the step falls between two samples and is
never downloaded, which leaves a hole of exactly its shape in the map, in the
routing graph and in the addresses at once: Washington shipped with such a hole
over the District of Columbia, missed by a grid of twenty-five samples
([issue #4](https://github.com/mgdx/RoueLibre/issues/4)). And the smallest
extract because Geofabrik publishes bundles beside territories — `europe/dach`,
`europe/britain-and-ireland`, `north-america/us-south` — which add no ground:
whatever land they hold, a finer extract holds too. They are set aside before
the sampling, or the corner of a box reaching into the North Sea would pull six
gigabytes down behind it for the water off Ostend.

`tools/tests/test_city_extracts.py` asks of every configuration whether it
names the extracts its own box reaches. It needs Geofabrik's index in
`data/cache/`, and is skipped where that file is not.

**Which departments a French box reaches** is the same question asked of the
state's geographic API, and sampled the same way — every kilometre of ground,
Brive's box holding one square kilometre of the Dordogne where its addresses
used to stop at the Corrèze. A sample there is a network call and not
arithmetic, so a box is asked a thousand times at most: six kilometres apart
over a network the size of the Grand Est, where a sliver of a department may
still be missed.

Both lists are written by `compute_bbox.py`, which is what moves the box they
follow from, and `generate_all.sh` runs it before it downloads anything.

**Merging two extracts.** Geofabrik cuts all its regions from the same daily
snapshot, and two extracts downloaded on different days hold the same node
under two versions. `osmium merge` keeps both, and everything downstream stops
at "Node ID twice in input". The script compares the extracts' snapshot
timestamps before merging and refuses rather than produce that file: delete
them from `data/osm/` and let it fetch them again.

**Reusing the cut.** `build_tiles.py` keeps the box's cut between runs — it
costs minutes on a large region — but reuses it only when the file beside it,
`area.provenance.json`, says it was made of the same extract for the same box.
Existence alone used to be the test, and since the working files are removed
only when a run succeeds, a run interrupted after the cut handed its own to the
next city. Each network also works in `data/work/tiles/<network>/` rather than
in one shared directory. To re-cut on purpose, delete the directory.

**OSM extraction.** The base map uses osmium's `smart` strategy, which keeps
relations whole: without it, only 41 of the box's municipalities have an
assemblable outline, against 72 with. The routing graph uses `complete_ways`,
because `smart` would pull in the entirety of the long-distance cycle routes
that merely pass through — as far as the middle of France. The tiles are then
clipped to the box by tippecanoe, otherwise overhanging objects would draw a
fringe of partial data outside the covered area.

**Address grouping, from the BAN.** Addresses are grouped by (INSEE code,
former municipality, normalised street name) rather than by `id_fantoir`: the
latter is empty on 24,363 of the box's 286,338 rows, which cut 69 streets in
two. The former municipality's code is part of the key, otherwise two homonymous
streets of a merged municipality end up conflated.

**Address grouping, from OpenStreetMap.** There is no national identifier to
group on, so the key is (normalised municipality, normalised street name), and
the municipality is found from where each piece lies. OpenStreetMap tags
`addr:city` on the numbers and almost never on the ways, so a piece without one
joins the nearest same-named piece that has one within 500 m, then passes it on
to the stretches of the same name it touches, and a street with no number
anywhere takes the name of the inhabited place nearest its middle. Two halves
of one street whose numbers name their town two ways — "Boston" and "Allston"
house by house — are folded back together when most of the smaller lies along
the larger. The municipality was once left
to the ways themselves, and every homonym in the box became one street: the
four Massachusetts Avenues of Boston, Cambridge, Arlington and Lexington came
out as a single one labelled "Lexington", and a number repeated along them was
placed in whichever town won.

**House-number positions.** Each number is stored as a delta from its street's
representative point, in hundred-thousandths of a degree. Round-trip error
measured over 40,877 addresses: median **0.35 m**, 99th percentile 0.62 m, and
only 17 addresses beyond 50 m — inconsistencies in the address base itself, not
in the encoding.
