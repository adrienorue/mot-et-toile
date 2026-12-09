import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import catalog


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

    def test_roundtrip(self):
        first = catalog.LIVE.read_bytes()
        self.assertNotIn('assetPath', catalog.read(catalog.LIVE)['artworks'][0])
        catalog.prepare(self.folder)
        catalog.publish(self.folder)
        self.assertEqual(first, catalog.LIVE.read_bytes())

    def test_keep_remote_additions(self):
        extra = dict(self.word, id='w2', term='azur')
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
