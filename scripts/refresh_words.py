#!/usr/bin/env python3
"""Add short, attributed French dictionary senses to an existing catalog."""

import argparse
import hashlib
from html.parser import HTMLParser
import itertools
import json
from pathlib import Path
import re
import sys
import time
import unicodedata
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlencode
from urllib.request import Request, urlopen

SEED = Path(__file__).resolve().parents[1] / 'app/src/main/assets/words.json'
SITE = 'https://fr.wiktionary.org'
LICENSE_URL = 'https://creativecommons.org/licenses/by-sa/4.0/'
# Each category list is ordered from the newest change to the oldest, then mixed.
CATEGORIES = (
    'Termes littéraires en français',
    'Termes poétiques en français',
    'Termes rares en français',
    'Termes vieillis en français',
)
REGISTERS = {'littéraire', 'poétique', 'rare', 'vieilli', 'désuet', 'anciennement'}
EXCLUDED = {
    'injurieux', 'vulgaire', 'grossier', 'offensant', 'sexuel', 'péjoratif',
    'familier', 'populaire', 'argot', 'argotique', 'anglicisme', 'néologisme',
    'raciste', 'ethnophobe', 'masculin équivalent', 'féminin équivalent',
}
QUALIFIERS = {'emploi', 'registre', 'term', 'label'}
HEADINGS = {
    'nom commun': 'nom', 'adjectif': 'adjectif', 'verbe': 'verbe',
    'adverbe': 'adverbe', 'proverbe': 'proverbe', 'phrase': 'expression',
    'interjection': 'interjection', 'locution verbale': 'locution verbale',
    'locution nominale': 'locution nominale', 'locution adverbiale': 'locution adverbiale',
    'locution adjectivale': 'locution adjectivale',
}
VOID = {'area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input', 'link',
        'meta', 'param', 'source', 'track', 'wbr'}


def key(term):
    return unicodedata.normalize('NFC', term).lower().replace('’', "'")


def normalize(value):
    return ' '.join(unicodedata.normalize('NFC', value).split())


def is_headword(title):
    return (3 <= len(title) <= 68 and title[0].islower() and
            re.fullmatch(r"[^\W\d_]+(?:[ '’‑-][^\W\d_]+)*", title))


def identity(term):
    """Match spelling variants without changing the historical public IDs."""
    text = unicodedata.normalize('NFKD', key(normalize(term))).replace('œ', 'oe')
    return ''.join(char for char in text if char.isalnum())


RETIRED = {identity(line) for line in Path(__file__).with_name('retired_words.txt')
           .read_text(encoding='utf-8').splitlines() if line.strip()}


class SourceUnavailable(Exception):
    pass


class Wiktionnaire:
    def __init__(self, contact):
        self.agent = f'MotEtToile/1.0 ({contact})'

    def query(self, **params):
        query = urlencode(dict(format='json', formatversion=2, maxlag=5, **params))
        request = Request(f'{SITE}/w/api.php?{query}', headers={
            'User-Agent': self.agent, 'Accept': 'application/json',
        })
        for attempt in range(3):
            try:
                # The script requests pages serially and leaves time between requests.
                time.sleep(0.25)
                with urlopen(request, timeout=14) as response:
                    payload = json.load(response)
                error = payload.get('error')
                if not error:
                    return payload
                if error.get('code') in {'missingtitle', 'invalidtitle'}:
                    return {}
                if error.get('code') not in {'maxlag', 'ratelimited', 'readonly'}:
                    raise SourceUnavailable(error.get('info', 'Erreur du Wiktionnaire'))
                delay = 5 * (2 ** attempt)
            except HTTPError as e:
                if e.code not in {429, 500, 502, 503, 504}:
                    raise SourceUnavailable(f'HTTP {e.code}') from e
                retry_after = e.headers.get('Retry-After', '')
                delay = min(60, int(retry_after)) if retry_after.isdigit() else 2 ** attempt
            except (URLError, OSError, ValueError):
                delay = 2 ** attempt
            if attempt < 2:
                time.sleep(delay)
        raise SourceUnavailable('Le Wiktionnaire ne répond pas après les nouvelles tentatives.')

    def candidates(self, category):
        continuation = {}
        # Older records remain reachable on later runs as accepted headwords enter the feed.
        for _ in range(12):
            payload = self.query(
                action='query', list='categorymembers', cmtitle=f'Catégorie:{category}',
                cmnamespace='0', cmtype='page', cmlimit=200, cmsort='timestamp',
                cmdir='desc', **continuation,
            )
            for member in payload.get('query', {}).get('categorymembers', []):
                yield member['title'], member['pageid'], category
            continuation = payload.get('continue')
            if not continuation:
                return

    def entry(self, page_id):
        return self.query(
            action='parse', pageid=page_id, prop='text|revid',
            disabletoc=1, disableeditsection=1, disablestylededuplication=1,
        ).get('parse')


class FrenchSenses(HTMLParser):
    """Read sense text from French definition lists, omitting quotations and references."""

    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.stack = []
        self.french = False
        self.kind = ''
        self.heading = None
        self.sense = None
        self.senses = []

    def handle_starttag(self, tag, raw_attrs):
        attrs = dict(raw_attrs)
        classes = set(attrs.get('class', '').split())
        frame = tag, classes, attrs.get('id', '')
        if tag in {'h2', 'h3', 'h4'}:
            self.heading = {'tag': tag, 'text': [], 'lang': '', 'def': False}
            if tag == 'h2':
                self.french = False
                self.kind = ''
            elif tag in {'h3', 'h4'}:
                self.kind = ''
        elif self.heading is not None and tag == 'span':
            if 'sectionlangue' in classes:
                self.heading['lang'] = frame[2]
            if 'titredef' in classes:
                self.heading['def'] = True
        if self.french and self.kind and tag == 'li' and self.stack:
            if self.stack[-1][0] == 'ol' and not any(
                elem[0] in {'li', 'ul', 'table'} for elem in self.stack[:-1]
            ):
                self.sense = {'depth': len(self.stack), 'text': [], 'tags': [], 'kind': self.kind}

        if tag not in VOID:
            self.stack.append(frame)

    def handle_startendtag(self, tag, attrs):
        self.handle_starttag(tag, attrs)
        if tag not in VOID:
            self.handle_endtag(tag)

    def handle_data(self, data):
        if self.heading is not None:
            self.heading['text'].append(data)
        if self.sense is None:
            return
        nested = self.stack[self.sense['depth'] + 1:]
        if any(tag in {'ol', 'ul', 'dl', 'sup', 'small', 'table', 'q'} or
               classes.intersection({'reference', 'sources', 'example', 'mw-editsection',
                                     'bandeau-draft', 'mw-ref'}) for tag, classes, _ in nested):
            return
        if any(classes.intersection(QUALIFIERS) for _, classes, _ in nested):
            self.sense['tags'].append(data)
        else:
            self.sense['text'].append(data)

    def handle_endtag(self, tag):
        if self.heading is not None and tag == self.heading['tag']:
            label = normalize(''.join(self.heading['text'])).lower()
            if tag == 'h2':
                self.french = self.heading['lang'] == 'fr'
            elif self.french and self.heading['def']:
                self.kind = HEADINGS.get(label, '')
            self.heading = None

        for index in range(len(self.stack) - 1, -1, -1):
            if self.stack[index][0] == tag:
                if self.sense is not None and index <= self.sense['depth']:
                    tags = set(re.findall(r"[^()\s,;]+", normalize(''.join(self.sense['tags'])).lower()))
                    definition = normalize(''.join(self.sense['text']))
                    self.senses.append((self.sense['kind'], definition, tags))
                    self.sense = None
                del self.stack[index:]
                return


# Preserve attribution when revising a gloss already distributed to readers.
REVIEWED = {
    'lare': ('nom masculin · Antiquité', 'Divinité romaine qui veillait sur un foyer ou un lieu.'),
    'aqualique': ('nom · rare', 'Personne qui ne boit que de l’eau ou qui en boit en quantité excessive.'),
    'frimas': ('nom masculin', 'Brouillard qui gèle en se déposant. Au pluriel, les rigueurs de l’hiver.'),
    'guéret': ('nom masculin', 'Terre labourée qui attend les semailles. En poésie, champ cultivé.'),
    'compter ses abattis': ('locution verbale · familier', 'Vérifier après une épreuve que l’on est encore entier.'),
    'songerie': ('nom féminin · littéraire', 'Rêverie dans laquelle on laisse vagabonder ses pensées.'),
    'éperler': ('verbe · poétique', 'Disposer ou laisser tomber en une suite de petites perles.'),
    'effleur': ('nom masculin · poétique', 'Contact si léger qu’il est à peine perceptible.'),
    'muser': ('verbe · littéraire', 'Flâner en s’attardant à des riens.'),
    'outreciel': ('adjectif · poétique', 'Qui se situe au-delà de l’atmosphère terrestre.'),
    'menacer le ciel': ('locution verbale · poétique', 'S’élever si haut qu’on paraît toucher les nuages.'),
    'nager comme un chien de plomb': ('locution verbale · vieilli', 'Nager si mal que l’on risque de couler.'),
    'stagnance': ('nom féminin · littéraire', 'État de ce qui reste immobile ou cesse de progresser.'),
}


def make_word(entry, candidate):
    title, _, category = candidate
    if entry.get('title') != title or not is_headword(title) or identity(title) in RETIRED:
        return None

    parser = FrenchSenses()
    parser.feed(entry.get('text', ''))
    for kind, definition, tags in parser.senses:
        if tags & EXCLUDED:
            continue
        # A poetic secondary meaning of an everyday headword is not enough.
        # A marked sense is required even for multi-word expressions.
        if not tags & REGISTERS:
            return None
        if definition.startswith('(') or re.search(
            r'définition manquante|à compléter|ajouter une|\(ajouter\)|ébauche|'
            r'orthographe de|conjugaison de|synonyme de|voir aussi|https?://|'
            r'référence nécessaire|résoudre le problème|^ou |^et |^variante |^altération de',
            definition, re.IGNORECASE
        ):
            continue
        if not (24 <= len(definition) <= 145) or len(definition.split()) < 4:
            continue
        if (definition.startswith(('→', 'Variante', 'Pluriel de', 'Féminin de', 'Voir ', 'Forme de')) or
                re.search(r'[{}\[\]<>#=]', definition)):
            continue
        registers = sorted(tags & REGISTERS)
        if registers:
            kind += ' · ' + registers[0]
        revision = entry.get('revid')
        if not isinstance(revision, int) or revision < 1:
            return None
        definition = definition.rstrip()
        if definition[-1] not in '.!?…':
            definition += '.'
        return {
            'id': 'fr-' + hashlib.sha256(key(title).encode()).hexdigest()[:16],
            'term': title, 'kind': kind, 'definition': definition,
            'sourceUrl': f'{SITE}/w/index.php?title={quote(title.replace(" ", "_"))}&oldid={revision}',
            'attribution': 'Contributeurs du Wiktionnaire',
            'license': 'CC BY-SA 4.0',
            'licenseUrl': LICENSE_URL,
            'adapted': True,
        }
    return None


def read_words(path):
    value = json.loads(path.read_text(encoding='utf-8'))
    rows = value['words'] if isinstance(value, dict) else value
    if not isinstance(rows, list) or not all(isinstance(row, dict) and
                                            {'term', 'id', 'definition', 'kind'} <= row.keys()
                                            for row in rows):
        raise ValueError(f'Catalogue de mots invalide : {path}')
    return rows


def refresh(words, source, requested):
    if requested == 0:
        return [], None
    examined = RETIRED | {identity(word['term']) for word in words}
    meanings = {identity(word['definition']) for word in words}
    additions = []
    remaining_requests = requested * 5 + 15
    groups = [source.candidates(category) for category in CATEGORIES]
    try:
        # Interleave the categories without requesting entire pages of definitions at once.
        for candidates in itertools.zip_longest(*groups):
            for candidate in filter(None, candidates):
                title, page_id, _ = candidate
                normalized = identity(title)
                if normalized in examined or not is_headword(title):
                    continue
                examined.add(normalized)
                if remaining_requests <= 0:
                    return additions, None
                remaining_requests -= 1
                entry = source.entry(page_id)
                if entry is not None:
                    word = make_word(entry, candidate)
                    if word and identity(word['definition']) not in meanings:
                        meanings.add(identity(word['definition']))
                        additions.append(word)
                        if len(additions) >= requested:
                            return additions, None
    except SourceUnavailable as exc:
        return additions, exc
    return additions, None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--previous', type=Path, help='Tableau de mots ou catalogue combiné précédent.')
    parser.add_argument('--output', type=Path, required=True, help='Tableau JSON de mots à écrire.')
    parser.add_argument('--contact', default='https://github.com/adrienorue/mot-et-toile')
    parser.add_argument('--add', type=int, default=24, help='Nombre maximal de nouveaux mots.')
    args = parser.parse_args()
    if not 0 <= args.add <= 250:
        parser.error('--add doit être compris entre 0 et 250')
    words = read_words(SEED)
    by_term = {key(word['term']): word for word in words}
    if args.previous is not None and args.previous.exists():
        for word in read_words(args.previous):
            by_term.setdefault(key(word['term']), word)
    words = list(by_term.values())
    additions, error = refresh(words, Wiktionnaire(args.contact), args.add)
    words.extend(additions)
    for word in words:
        if word.get("adapted") and word["term"] in REVIEWED:
            word["kind"], word["definition"] = REVIEWED[word["term"]]
    args.output.parent.mkdir(parents=True, exist_ok=True)
    temp = args.output.with_name(f'.{args.output.name}.tmp')
    temp.write_text(json.dumps(words, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    temp.replace(args.output)
    print(f'{len(words)} mots, {len(additions)} nouveautés.')
    if error is not None:
        print(f'Actualisation des mots interrompue ({error}). Le catalogue existant est conservé.',
              file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
