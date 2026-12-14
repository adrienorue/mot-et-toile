"""Verifies the app seed and the dictionary importer without network access."""

import unittest
from refresh_words import RETIRED, SEED, SourceUnavailable, identity, key, make_word, read_words, refresh


DEFINITION = """
<div class="mw-parser-output">
<div class="mw-heading"><h2><span class="sectionlangue" id="en">Anglais</span></h2></div>
<h3><span class="titredef">Nom commun</span></h3>
<ol><li>English text that must never appear in the catalog.</li></ol>
<div class="mw-heading"><h2><span class="sectionlangue" id="fr">Français</span></h2></div>
<h3><span class="titredef">Nom commun</span></h3>
<ol>
  <li><span class="registre">(Vulgaire)</span> Définition au registre exclu.</li>
  <li><span class="registre">(Littéraire)</span> Une <a>définition assez longue</a> pour
    cette entrée.<sup class="reference">[1]</sup>
    <ul><li>Exemple protégé ou source à ne pas importer.</li></ul></li>
</ol>
<h4>Synonymes</h4>
<ol><li>Liste numérotée à ignorer.</li></ol>
</div>
"""


class WordsTest(unittest.TestCase):
    def test_seed(self):
        rows = read_words(SEED)
        self.assertGreaterEqual(len(rows), 900)
        self.assertEqual(len({word['id'] for word in rows}), len(rows))
        self.assertEqual(len({key(word['term']) for word in rows}), len(rows))
        self.assertTrue({'céruléen', 'lie', 'factieux', "à vau-l'eau"} <= {
            key(word['term']) for word in rows
        })

    def test_extract_sense_and_attribution(self):
        word = make_word(
            dict(title='échantillon', revid=314, text=DEFINITION),
            ('échantillon', 271, 'Termes littéraires en français'),
        )
        self.assertEqual(word['definition'], 'Une définition assez longue pour cette entrée.')
        self.assertTrue(word['sourceUrl'].endswith('&oldid=314'))
        self.assertEqual(word['license'], 'CC BY-SA 4.0')
        self.assertTrue(word['adapted'])

    def test_retired_terms_cannot_return_as_rare_senses(self):
        self.assertFalse({identity(word['term']) for word in read_words(SEED)} & RETIRED)
        for term in ('tomber dans les pommes', 'tourner autour du pot', 'lire entre les lignes',
                     "mettre la puce à l'oreille", 'fumer à la chaine', 'semaine'):
            candidate = (term, 1, 'Termes rares en français')
            self.assertIsNone(make_word(dict(title=term, text=DEFINITION, revid=1), candidate))

    def test_expressions_must_have_a_marked_sense(self):
        term = 'faire chère lie'
        candidate = (term, 271, 'Expressions en français')
        html = DEFINITION.replace('Nom commun', 'Locution verbale')
        def extract(source):
            return make_word(dict(title=term, text=source, revid=314), candidate)
        self.assertIn('littéraire', extract(html)['kind'])
        self.assertIsNone(extract(html.replace('(Littéraire)', '')))
        self.assertIsNone(extract(html.replace('Une ', 'Référence nécessaire. Une ')))
        self.assertIsNone(extract(html.replace('(Vulgaire)', '')))

    def test_import_avoids_variant_spellings_and_identical_glosses(self):
        class Source:
            def candidates(self, category):
                for i, term in enumerate(('s’époumoner', "s'epoumoner", 'autre')):
                    yield (term, i, category)

            def entry(self, page):
                return dict(title=('s’époumoner', "s'epoumoner", 'autre')[page], revid=1, text=DEFINITION)

        words, error = refresh([], Source(), 5)
        self.assertIsNone(error)
        self.assertEqual([word['term'] for word in words], ['s’époumoner'])

    def test_source_failure_keeps_partial_additions(self):
        class Source:
            def candidates(self, category):
                yield ('échantillon', 271, category)
                yield ('interruption', 314, category)

            def entry(self, page):
                if page == 314:
                    raise SourceUnavailable('Fixture en panne')
                return dict(title='échantillon', revid=314, text=DEFINITION)

        words, error = refresh([], Source(), 2)
        self.assertEqual([word['term'] for word in words], ['échantillon'])
        self.assertIsInstance(error, SourceUnavailable)


if __name__ == '__main__':
    unittest.main()
