"""Prepare and publish the two independent Mot et Toile collections."""
import argparse
import json
from pathlib import Path

from refresh_art import text_only
from refresh_words import RETIRED, identity

ASSETS = Path('app/src/main/assets')
LIVE = Path('catalog/latest.json')


def read(path):
    return json.loads(path.read_text(encoding='utf8'))


def write(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    data = json.dumps(value, ensure_ascii=False, separators=(',', ':')).encode() + b'\n'
    if path == LIVE and len(data) > 7_900_000:
        raise ValueError('Feed exceeds the phone budget. Review or rotate older entries.')
    tmp = path.with_suffix('.tmp')
    tmp.write_bytes(data)
    tmp.replace(path)


def rows(path, key):
    value = read(path)
    return value[key] if isinstance(value, dict) else value


def validate(items, key):
    fields = ('id', 'term', 'definition') if key == 'words' else (
        'id', 'title', 'artist', 'license', 'sourceUrl', 'imageUrl')
    if not 0 < len(items) <= 15000:
        raise ValueError(f'Invalid {key} count')
    seen = set()
    terms = set()
    for item in items:
        for field in fields:
            value = item.get(field)
            if not isinstance(value, str) or not value.strip():
                raise ValueError(f'Missing {field} in {item.get("id")}')
            if field.endswith('Url') and not value.startswith('https://'):
                raise ValueError('HTTPS required')
        if key == 'artworks' and text_only(item['title']):
            raise ValueError(f'Text-only page {item["id"]}')
        if key == 'words':
            term = identity(item['term'])
            if term in RETIRED or term in terms:
                raise ValueError(f'Retired or duplicate term {item["term"]}')
            terms.add(term)
        if item['id'] in seen:
            raise ValueError(f'Duplicate {key} ID {item["id"]}')
        seen.add(item['id'])


def prepare(folder):
    for key in ('words', 'artworks'):
        initial = rows(ASSETS / (key + '.json'), key)
        old = rows(LIVE, key) if LIVE.exists() else []
        merged = {x['id']: x for x in (initial + old if key == 'artworks' else old + initial)}
        values = list(merged.values())
        write(folder / (key + '.json'), {'artworks': values} if key == 'artworks' else values)


def publish(folder):
    feed = {}
    for key in ('words', 'artworks'):
        items = rows(folder / (key + '.json'), key)
        validate(items, key)
        if LIVE.exists() and len(items) < len(rows(LIVE, key)):
            raise ValueError('Unexpected catalogue shrinkage')
        feed[key] = [{k: v for k, v in item.items() if k != 'assetPath'} for item in items]
        print(key, len(items))
    write(LIVE, feed)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('action', choices=['prepare', 'publish'])
    parser.add_argument('folder', type=Path)
    args = parser.parse_args()
    (prepare if args.action == 'prepare' else publish)(args.folder)
