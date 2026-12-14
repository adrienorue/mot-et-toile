import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import catalog
from refresh_art import cleveland_artwork, get_artwork, text_only


class Publication(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.folder = root / 'stage'
        paths = patch.multiple(catalog, ASSETS=root / 'assets', LIVE=root / 'latest.json')
        paths.start()
        self.addCleanup(paths.stop)
        self.word = dict(id='w', term='lie', definition='Dépôt au fond du vin.')
        self.art = dict(id='a', title='Étude', artist='Anonyme', license='CC0',
                        sourceUrl='https://example.org/a', imageUrl='https://example.org/a.jpg',
                        assetPath='artworks/a.jpg')
        catalog.write(catalog.ASSETS / 'words.json', [self.word])
        catalog.write(catalog.ASSETS / 'artworks.json', {'artworks': [self.art]})
        catalog.prepare(self.folder)
        catalog.publish(self.folder)

    def test_skip_written_faces_in_both_sources(self):
        for title in ('Page from Tales of a Parrot (Tuti-nama): text page',
                      'Page from Tales of a Parrot (Tuti-nama): text page (blank)',
                      'Text, Folio 17 (recto), from a Kalpa-sutra',
                      'Text: folio 2 (verso)', 'Blank leaf, folio 188',
                      'Leaf from an Antiphonary: Text (verso)'):
            self.assertTrue(text_only(title), title)
            self.assertIsNone(get_artwork(dict(isPublicDomain=True, objectName='Painting', title=title)))
            self.assertIsNone(cleveland_artwork(dict(share_license_status='CC0', type='Manuscript',
                                                    technique='gouache', title=title)))
        for title in ('Landscape with a lotus pool, from a Tuti-nama (Tales of a Parrot)',
                      'Leaf from a Book of Hours: Text with Illustrated Border (verso)',
                      'Text Page, Persian Prose (recto); A king hunting (verso)',
                      'The Nativity (recto); Text (verso)', 'Album of Calligraphy and Paintings'):
            self.assertFalse(text_only(title), title)

    def test_reject_retired_and_duplicate_entries(self):
        for term in ('tomber dans les pommes', '  LIE  ', 'fumer à la chaine'):
            with self.assertRaises(ValueError):
                catalog.validate([self.word, dict(self.word, id='w2', term=term)], 'words')
        with self.assertRaises(ValueError):
            catalog.validate([dict(self.art, title='Text, folio 32')], 'artworks')

    def test_roundtrip(self):
        first = catalog.LIVE.read_bytes()
        self.assertNotIn('assetPath', catalog.read(catalog.LIVE)['artworks'][0])
        catalog.prepare(self.folder)
        catalog.publish(self.folder)
        self.assertEqual(first, catalog.LIVE.read_bytes())

    def test_keep_remote_additions(self):
        extra = dict(self.word, id='w2', term='azuréen')
        catalog.write(self.folder / 'words.json', [self.word, extra])
        catalog.publish(self.folder)
        catalog.prepare(self.folder)
        self.assertIn(extra, catalog.read(self.folder / 'words.json'))

    def test_reject_broken_feed_without_replacing_live_file(self):
        first = catalog.LIVE.read_bytes()
        for bad in ([], [self.word] * 2, [dict(self.word, definition=' ')]):
            catalog.write(self.folder / 'words.json', bad)
            with self.assertRaises(ValueError):
                catalog.publish(self.folder)
            self.assertEqual(first, catalog.LIVE.read_bytes())


if __name__ == '__main__':
    unittest.main()
