import json, os, sys, unittest
sys.path.insert(0, os.path.join(os.path.dirname(__file__), '..'))
from enproof import nal

FIXTURE = os.path.join(os.path.dirname(__file__), '..', 'fixtures', 'nal-truth.json')


class NalTruthFixture(unittest.TestCase):
    """One contract, two lanes: borg.trikeshed.narsese.NalTruthFixtureTest reads this same file through `Nal`."""

    def test_every_row_reads_as_its_closed_form(self):
        with open(FIXTURE, encoding='utf-8') as f:
            rows = json.load(f)['rows']
        self.assertEqual(14, len(rows))
        for row in rows:
            got = nal.RULES[row['rule']](tuple(row['t1']), tuple(row['t2']))
            for g, w in zip(got, row['truth']):
                self.assertAlmostEqual(g, w, places=8, msg=str(row))
            self.assertAlmostEqual(got[1] / (1 - got[1]), row['w'], places=5, msg=str(row))


if __name__ == '__main__':
    unittest.main()
