#!/usr/bin/env python3
"""Extend the Mot et Toile catalog with CC0 paintings from Cleveland and The Met."""

import argparse
import concurrent.futures
import csv
import io
import json
import random
import re
import sys
import threading
import time
from collections import defaultdict, deque
from datetime import datetime, timezone
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import urlparse
from urllib.request import Request, urlopen


API = "https://collectionapi.metmuseum.org/public/collection/v1"
SEARCH_API = "https://collectionapi.metmuseum.org/public/collection/v1.1/search"
USER_AGENT = "MotEtToile/1.0 (Android wallpaper; museum open access)"
CMA_CSV = "https://media.githubusercontent.com/media/ClevelandMuseumArt/openaccess/master/data.csv"
JSON_LIMIT = 4_000_000
SENSITIVITIES = re.compile(r"\b(nude|nudes|nudity|crucifixion|beheading|massacre)\b", re.I)
# Match catalogue descriptions of the displayed face, not the mere mention of
# a manuscript or text on the back of a painting. Retain decorated borders.
TEXT_FACE = re.compile(
    r"^(?:genealogical\s+)?text\b(?!\s+with\b)|"
    r"^(?:colophon|blank (?:leaf|page|folio)|preface|persian verses)\b|"
    r":\s*(?:music and )?(?:text(?: page)?|blank(?: page)?)"
    r"(?:\s*\((?:recto|verso|blank)\))*\s*$|"
    r"(?:,\s*colophon|\bunillustrated (?:leaf|page|folio))$",
    re.I,
)


def text_only(title):
    # Some records describe two faces, or a scene followed by a text page.
    return all(TEXT_FACE.search(face.strip()) for face in title.split(';'))


MET_REQUEST_PERIOD = 0.6
met_rate_lock = threading.Lock()
met_next_request = 0.0


def load_url(url):
    global met_next_request
    for attempt in range(3):
        try:
            with met_rate_lock:
                time.sleep(max(0.0, met_next_request - time.monotonic()))
                met_next_request = time.monotonic() + MET_REQUEST_PERIOD
            request = Request(url, headers={"User-Agent": USER_AGENT, "Accept": "application/json"})
            with urlopen(request, timeout=14) as response:
                payload = response.read(JSON_LIMIT + 1)
                if len(payload) > JSON_LIMIT:
                    raise ValueError(f"Met response is too large for {url}")
                return json.loads(payload)
        except HTTPError as error:
            if error.code not in {429, 500, 502, 503, 504} or attempt == 2:
                raise
            retry = error.headers.get("Retry-After", "")
            time.sleep(min(60, int(retry)) if retry.isdigit() else 2 ** attempt)
        except (URLError, TimeoutError):
            if attempt == 2:
                raise
            time.sleep(2 ** attempt)


def get_artwork(record):
    if record.get("isPublicDomain") is not True:
        return None
    classification = str(record.get("classification") or "").casefold()
    object_name = str(record.get("objectName") or "").casefold()
    if not (
        object_name == "painting"
        or classification.startswith("paintings")
        or classification.startswith("codices") and "painting" in object_name
    ):
        return None

    title = str(record.get("title") or "").strip()
    tags = " ".join(str(tag.get("term", "")) for tag in (record.get("tags") or []))
    if not title or len(title) > 160 or text_only(title) or SENSITIVITIES.search(f"{title} {tags}"):
        return None

    image_url = record.get("primaryImageSmall") or record.get("primaryImage") or ""
    image = urlparse(image_url)
    source_url = record.get("objectURL") or ""
    source = urlparse(source_url)
    if image.scheme != "https" or image.netloc != "images.metmuseum.org":
        return None
    if source.scheme != "https" or source.netloc != "www.metmuseum.org":
        return None

    object_id = record.get("objectID")
    if type(object_id) is not int or object_id <= 0:
        return None
    artist = str(record.get("artistDisplayName") or "Artiste anonyme").strip()
    return {
        "id": f"met-{object_id}",
        "title": title,
        "artist": artist[:180],
        "date": str(record.get("objectDate") or "").strip()[:80],
        "sourceUrl": source_url,
        "imageUrl": image_url,
        "license": "CC0",
    }


def load_artworks(path):
    with path.open(encoding="utf-8") as source:
        data = json.load(source)
    artworks = data.get("artworks") if isinstance(data, dict) else None
    if not isinstance(artworks, list) or any(
        not isinstance(art, dict) or not isinstance(art.get("id"), str) for art in artworks
    ):
        raise ValueError(f"Expected a list of artworks with IDs in {path}")
    return artworks


def fetch_candidates(seed):
    randomizer = random.Random(seed)
    queries = [
        f"{API}/objects?departmentIds=11",
        f"{SEARCH_API}?departmentId=6&hasImages=true&q=painting&offset={100 * randomizer.randrange(8)}",
        f"{SEARCH_API}?departmentId=1&hasImages=true&q=painting&offset={100 * randomizer.randrange(5)}",
        f"{SEARCH_API}?departmentId=14&hasImages=true&q=painting&offset={100 * randomizer.randrange(4)}",
        f"{SEARCH_API}?departmentId=21&hasImages=true&q=painting&offset={100 * randomizer.randrange(6)}",
    ]

    def candidate_list(url):
        try:
            results = load_url(url)
            return [object_id for object_id in results.get("objectIDs") or [] if type(object_id) is int]
        except (ValueError, HTTPError, URLError, TimeoutError) as error:
            print(f"Met search failed for {url}: {error}", file=sys.stderr)
            return []

    with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
        groups = list(pool.map(candidate_list, queries))
    if not any(groups):
        raise ValueError("The Met API returned no candidate IDs")
    for group in groups:
        randomizer.shuffle(group)
    # Interleave departments so the size of the European collection does not dominate
    # the discovery pipeline. Each object is checked for its rights and medium separately.
    interleaved = []
    while any(groups):
        for group in groups:
            if group:
                interleaved.append(group.pop())
    return list(dict.fromkeys(interleaved))


def fetch_artwork(object_id):
    try:
        return get_artwork(load_url(f"{API}/objects/{object_id}")), False
    except HTTPError as error:
        if error.code in {404, 410}:
            return None, False
        print(f"Met object {object_id}: {error}", file=sys.stderr)
        return None, True
    except (ValueError, URLError, TimeoutError) as error:
        print(f"Met object {object_id}: {error}", file=sys.stderr)
        return None, True


def extend_met(artworks, limit, seed, workers):
    known_ids = {art["id"] for art in artworks}
    known_images = {art.get("imageUrl") for art in artworks}
    candidates = [i for i in fetch_candidates(seed) if f"met-{i}" not in known_ids]
    additions = 0
    errors = 0
    completed = 0
    budget = min(len(candidates), max(16, min(5 * limit, 150)))
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
        for start in range(0, budget, workers):
            for art, failed in pool.map(fetch_artwork, candidates[start : min(start + workers, budget)]):
                completed += 1
                errors += failed
                if additions < limit and art and art["imageUrl"] not in known_images:
                    artworks.append(art)
                    known_images.add(art["imageUrl"])
                    additions += 1
            if additions >= limit:
                break
            if completed >= 16 and errors * 2 > completed:
                raise RuntimeError(f"Met API errors exceeded half the requests ({errors}/{completed})")
    if not additions and errors:
        raise RuntimeError(f"Met API errors prevented an update ({errors}/{completed})")
    print(f"Met: {additions} new paintings, {len(artworks)} total, {errors}/{completed} failed requests")
    return artworks


def cleveland_artwork(row):
    if row["share_license_status"].casefold() != "cc0":
        return None
    title = row["title"].strip()
    technique = row["technique"].casefold()
    painted_manuscript = row["type"] == "Manuscript" and any(
        medium in technique for medium in ("watercolor", "gouache", "tempera", "ink and color")
    )
    if row["type"] not in {"Painting", "Portrait Miniature"} and not painted_manuscript:
        return None
    if not title or len(title) > 160 or text_only(title) or SENSITIVITIES.search(title):
        return None
    image = urlparse(row["image_web"])
    source = urlparse(row["url"])
    if image.scheme != "https" or image.netloc != "openaccess-cdn.clevelandart.org":
        return None
    if source.scheme != "https" or source.netloc not in {"clevelandart.org", "www.clevelandart.org"}:
        return None
    if not row["id"].isdigit():
        return None

    creator = row["creators"].strip()
    if creator == "[]" or not creator:
        creator = "Artiste anonyme"
    else:
        creator = re.sub(r",\s*(artist|painter)$", "", creator, flags=re.I)
    return {
        "id": f"cma-{row['id']}",
        "title": title,
        "artist": creator[:160],
        "date": row["creation_date"].strip()[:80],
        "sourceUrl": row["url"],
        "imageUrl": row["image_web"],
        "license": "CC0",
    }


def read_cleveland_csv(source):
    csv.field_size_limit(2_000_000)
    reader = csv.DictReader(source)
    fields = {"id", "share_license_status", "title", "technique", "type", "image_web", "url",
              "creators", "creation_date", "department"}
    if not reader.fieldnames or not fields.issubset(reader.fieldnames):
        raise ValueError("The Cleveland Museum of Art has changed its CSV schema")
    for row in reader:
        art = cleveland_artwork(row)
        if art:
            yield row["department"], art


def cleveland_candidates(local_csv):
    if local_csv:
        with local_csv.open(encoding="utf-8-sig", newline="") as source:
            yield from read_cleveland_csv(source)
    else:
        request = Request(CMA_CSV, headers={"User-Agent": USER_AGENT})
        with urlopen(request, timeout=30) as response:
            with io.TextIOWrapper(response, encoding="utf-8-sig", newline="") as source:
                yield from read_cleveland_csv(source)


def extend_cleveland(artworks, limit, seed, local_csv):
    existing = {art["id"]: index for index, art in enumerate(artworks)}
    known_images = {art.get("imageUrl") for art in artworks}
    groups = defaultdict(list)
    revisions = {}
    encountered = 0
    for department, art in cleveland_candidates(local_csv):
        encountered += 1
        if art["id"] in existing:
            index = existing[art["id"]]
            asset = artworks[index].get("assetPath")
            if asset:
                art["assetPath"] = asset
            if art != artworks[index]:
                revisions[index] = art
        elif art["imageUrl"] not in known_images:
            groups[department].append(art)
            known_images.add(art["imageUrl"])
    if not encountered:
        raise ValueError("The Cleveland Museum of Art CSV provided no eligible works")

    for index, art in revisions.items():
        artworks[index] = art
    randomizer = random.Random(seed)
    departments = sorted(groups)
    randomizer.shuffle(departments)
    rounds = deque(groups[department] for department in departments)
    for group in rounds:
        randomizer.shuffle(group)
    additions = 0
    while rounds and additions < limit:
        group = rounds.popleft()
        artworks.append(group.pop())
        additions += 1
        if group:
            rounds.append(group)
    print(f"Cleveland: {additions} new, {len(revisions)} updated, {len(artworks)} total")
    return artworks


def write_artworks(output, artworks):
    output.parent.mkdir(parents=True, exist_ok=True)
    temp = output.with_name(f".{output.name}.tmp")
    try:
        temp.write_text(json.dumps({"artworks": artworks}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        temp.replace(output)
    finally:
        temp.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--base", type=Path, help="Bundled catalog read before the previous output")
    parser.add_argument("--limit", type=int, default=30, help="Maximum number of new paintings")
    parser.add_argument("--seed", default=datetime.now(timezone.utc).date().isoformat())
    parser.add_argument("--workers", type=int, default=6, choices=range(1, 9))
    parser.add_argument("--source", default="auto", choices=("auto", "cleveland", "met"))
    parser.add_argument("--cleveland-csv", type=Path, help="Use a local copy of the Cleveland dataset")
    args = parser.parse_args()
    if not 1 <= args.limit <= 6000:
        parser.error("--limit must be between 1 and 6000")
    sources = [path for path in (args.base, args.output if args.output.exists() else None) if path]
    artworks = {}
    for path in dict.fromkeys(sources):
        for art in load_artworks(path):
            artworks.setdefault(art["id"], art)
    updated = list(artworks.values())
    if args.source in {"auto", "cleveland"}:
        original_artworks = updated.copy()
        try:
            updated = extend_cleveland(updated, args.limit, args.seed, args.cleveland_csv)
        except (ValueError, HTTPError, URLError, TimeoutError, csv.Error) as error:
            if args.source == "cleveland":
                raise
            print(f"Cleveland refresh failed: {error}", file=sys.stderr)
        remaining = args.limit - (len(updated) - len(original_artworks))
        if args.source == "auto" and remaining > 0:
            try:
                updated = extend_met(updated, remaining, args.seed, args.workers)
            except (ValueError, RuntimeError, HTTPError, URLError, TimeoutError) as error:
                if updated == original_artworks:
                    raise
                print(f"Met refresh failed after Cleveland additions: {error}", file=sys.stderr)
    else:
        updated = extend_met(updated, args.limit, args.seed, args.workers)
    write_artworks(args.output, updated)


if __name__ == "__main__":
    main()
