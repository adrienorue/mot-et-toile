#!/usr/bin/env python3
"""Check that an assembled APK carries two complete offline catalogs."""

import argparse
import json
from pathlib import Path
import re
from urllib.parse import urlsplit
from zipfile import BadZipFile, ZipFile


MAX_CATALOG_BYTES = 8 * 1024 * 1024
MAX_ENTRIES = 15_000
ART_PATH = re.compile(r"artworks/[A-Za-z0-9._-]+\.(?:webp|jpg|jpeg|png)")


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def read_entries(apk, key, filename, fields):
    path = f"assets/{filename}"
    require(apk.getinfo(path).file_size <= MAX_CATALOG_BYTES, f"Catalogue trop volumineux : {path}")
    data = json.loads(apk.read(path))
    entries = data.get(key) if isinstance(data, dict) else data
    require(isinstance(entries, list) and 2 <= len(entries) <= MAX_ENTRIES, f"Taille du catalogue invalide : {path}")
    identifiers = set()
    for number, entry in enumerate(entries, start=1):
        require(isinstance(entry, dict), f"Entrée nº {number} invalide : {path}")
        for field in ("id", *fields):
            value = entry.get(field)
            require(isinstance(value, str) and value.strip(), f"Champ {field} absent : {path} nº {number}")
        identifier = entry["id"]
        require(identifier not in identifiers, f"Identifiant dupliqué : {identifier}")
        identifiers.add(identifier)
    return entries


def looks_like_image(data, path):
    suffix = Path(path).suffix
    if suffix == ".webp":
        return data.startswith(b"RIFF") and data[8:12] == b"WEBP"
    if suffix == ".png":
        return data.startswith(b"\x89PNG\r\n\x1a\n")
    return data.startswith(b"\xff\xd8\xff")


def verify(apk_path):
    with ZipFile(apk_path) as apk:
        corrupt_file = apk.testzip()
        require(corrupt_file is None, f"Fichier corrompu : {corrupt_file}")
        for required in ("AndroidManifest.xml", "classes.dex"):
            require(apk.getinfo(required).file_size > 0, f"Fichier APK vide : {required}")
        words = read_entries(apk, "words", "words.json", ("term", "definition"))
        paintings = read_entries(apk, "artworks", "artworks.json", ("title", "license", "sourceUrl"))
        offline = 0
        for painting in paintings:
            identifier = painting["id"]
            source = urlsplit(painting["sourceUrl"])
            require(source.scheme == "https" and source.hostname, f"Source de l’œuvre invalide : {identifier}")
            path = painting.get("assetPath")
            if not path:
                image_url = urlsplit(painting.get("imageUrl", ""))
                require(image_url.scheme == "https" and image_url.hostname, f"Image absente : {identifier}")
                continue
            require(isinstance(path, str) and ART_PATH.fullmatch(path), f"Chemin d’image invalide : {identifier}")
            with apk.open(f"assets/{path}") as image:
                header = image.read(16)
            require(looks_like_image(header, path), f"Image invalide : {path}")
            offline += 1
    require(offline >= 2, "Deux œuvres locales sont nécessaires à la rotation hors ligne.")
    return len(words), offline, len(paintings)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    try:
        words, offline, paintings = verify(args.apk)
    except (BadZipFile, ValueError, KeyError, TypeError, OSError) as exc:
        parser.exit(1, f"Vérification de l’APK en échec. {exc}\n")
    print(f"APK vérifié. {words} mots et expressions, {offline} œuvres hors ligne, {paintings} œuvres référencées.")


if __name__ == "__main__":
    main()
