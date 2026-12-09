"""Check the browser ZIP writer with an independent reader."""
import io
import subprocess
import unittest
import zipfile
from pathlib import Path


class BatchArchive(unittest.TestCase):
    def test_jpegs_and_credits(self):
        module = Path(__file__).resolve().parents[1] / 'web' / 'zip.js'
        script = module.read_text() + """
          const files = Array.from({length:200}, (_, i) =>
            [i+'.jpg', new Blob([Uint8Array.of(255,216,i,255,217)])]);
          files.push(['crédits.txt',new Blob(['Céruléen'])]);
          process.stdout.write(Buffer.from(await (await archive(files)).arrayBuffer()));
        """
        data = subprocess.check_output(['node', '--input-type=module', '-e', script])
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            self.assertIsNone(archive.testzip())
            self.assertEqual(len(archive.namelist()), 201)
            self.assertEqual(archive.read('199.jpg'), bytes([255,216,199,255,217]))
            self.assertEqual(archive.read('crédits.txt').decode(), 'Céruléen')


if __name__ == '__main__':
    unittest.main()
