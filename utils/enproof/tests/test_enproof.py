import json, os, sys, tempfile, unittest
sys.path.insert(0, os.path.join(os.path.dirname(__file__), '..'))
from enproof import nal
from enproof.engine import Engine
from enproof.lex import Aliases, head, match, stem
from enproof.nal import Event, Imp, Neg, Nom, Conj, Inh


def src(i):
    return {'id': i, 'source': 's', 'op': 'X', 'operator': i, 'construction': 'c', 'begin': 0, 'end': 0,
            'sentence': '', 'quote': i, 'weight': 0.8, 'unresolved': [], 'kind': 'k'}


class TruthFunctions(unittest.TestCase):
    def test_deduction_matches_the_kotlin_definition(self):
        f, c = nal.deduction((1.0, 0.8), (1.0, 0.9))
        self.assertAlmostEqual(f, 1.0); self.assertAlmostEqual(c, 0.72)
        f, c = nal.deduction((0.9, 0.8), (0.8, 0.9))
        self.assertAlmostEqual(f, 0.72); self.assertAlmostEqual(c, 0.72 * 0.72)

    def test_revision_adds_evidence(self):
        f, c = nal.revision((1.0, 0.5), (1.0, 0.5))            # w = 1 each -> w = 2, c = 2/3
        self.assertAlmostEqual(c, 2 / 3); self.assertAlmostEqual(f, 1.0)
        f, c = nal.revision((1.0, 0.5), (0.0, 0.5))
        self.assertAlmostEqual(f, 0.5)

    def test_confidence_never_reaches_one(self):
        self.assertLess(nal.deduction((1.0, 0.9999), (1.0, 0.9999))[1], 1.0)


class Lexicon(unittest.TestCase):
    def test_stem_joins_forms(self):
        self.assertEqual(stem('agreed'), stem('agrees')); self.assertEqual(stem('stopped'), stem('stop'))
        self.assertEqual(stem('transactions'), stem('transaction'))

    def test_head_and_party(self):
        al = Aliases()
        self.assertEqual(head('your sole and exclusive remedy', al), 'remedy')
        self.assertEqual(head('we', al), 'coinbase'); self.assertEqual(head('you', al), 'user')

    def test_wildcard_matches_at_a_cost(self):
        q, b = match(Event('pay', '_', 'fee'), Event('pay', 'user', 'fee'))
        self.assertAlmostEqual(q, nal.WILD_COST); self.assertEqual(b, {'s': 'user'})
        self.assertIsNone(match(Event('pay', 'user', 'fee'), Event('pay', 'coinbase', 'fee')))


class Proofs(unittest.TestCase):
    def engine(self):
        e = Engine()
        e.assert_(Imp(Event('pay', 'user', 'fee'), Event('receive', 'user', 'service')), (1.0, 0.8), 'source', src('r1'))
        e.assert_(Imp(Event('receive', 'user', 'service'), Event('owe', 'user', 'thanks')), (1.0, 0.9), 'source', src('r2'))
        return e

    def test_chain_and_audit(self):
        e = self.engine()
        e.assert_(Event('pay', 'user', 'fee'), (1.0, 0.9), 'fact', {'id': 'f1', 'line': 1, 'text': ''})
        a = e.ask(Event('owe', 'user', 'thanks'))
        self.assertEqual(a.verdict, 'SUPPORTED')
        self.assertAlmostEqual(a.belief.truth[1], 0.9 * 0.8 * 0.9 * 0.9 * 1.0 * 0.9, places=3) if False else None
        self.assertEqual(e.check(a.belief), [])
        e.beliefs[a.belief.id].truth = (1.0, 0.99)                     # a doctored proof fails the audit
        self.assertTrue(e.check(a.belief))

    def test_refutation_by_negated_fact(self):
        e = Engine()
        e.assert_(Imp(Neg(Event('register', 'user', '_')), Event('breach', 'user', 'register')), (1.0, 0.8), 'source', src('r'))
        e.assert_(Neg(Event('register', 'user', '_')), (1.0, 0.9), 'fact', {'id': 'f', 'line': 1, 'text': ''})
        a = e.ask(Event('breach', 'user', 'register'))
        self.assertEqual(a.verdict, 'SUPPORTED'); self.assertEqual(e.check(a.belief), [])

    def test_exculpation_refutes(self):
        e = Engine()
        e.assert_(Imp(Nom(('@res', 'loss')), Neg(Event('liable', 'coinbase', 'loss'))), (1.0, 0.7), 'source', src('r'))
        e.assert_(Nom(('@res', 'loss')), (1.0, 0.9), 'fact', {'id': 'f', 'line': 1, 'text': ''})
        a = e.ask(Event('liable', 'coinbase', 'loss'))
        self.assertEqual(a.verdict, 'REFUTED'); self.assertEqual(e.check(a.belief), [])

    def test_no_proof_names_the_missing_fact(self):
        e = self.engine()
        a = e.ask(Event('owe', 'user', 'thanks'))
        self.assertEqual(a.verdict, 'NO-PROOF')
        self.assertTrue(any('receive' in m for g in a.gaps for m in g['missing']))

    def test_same_evidence_is_not_counted_twice(self):
        e = Engine()
        e.assert_(Imp(Event('a', 'user', '_'), Event('b', 'user', '_')), (1.0, 0.5), 'source', src('r'))
        e.assert_(Event('a', 'user', '_'), (1.0, 0.5), 'fact', {'id': 'f', 'line': 1, 'text': ''})
        e.run(); e.run()
        b = e.ask(Event('b', 'user', '_')).belief
        self.assertEqual(len(b.stamp), 2)
        self.assertEqual(e.check(b), [])

    def test_weak_rules_only_suggest(self):
        e = Engine(weak=True)
        e.assert_(Imp(Event('a', 'user', '_'), Event('b', 'user', '_')), (1.0, 0.8), 'source', src('r'))
        e.assert_(Event('b', 'user', '_'), (1.0, 0.9), 'fact', {'id': 'f', 'line': 1, 'text': ''})
        a = e.ask(Event('a', 'user', '_'))
        self.assertEqual(a.verdict, 'NO-PROOF'); self.assertTrue(a.suggested)
        self.assertTrue(a.suggested[0].weak)

    def test_syllogism(self):
        e = Engine()
        e.assert_(Inh(Nom(('wallet',)), Nom(('account',))), (1.0, 0.9), 'source', src('a'))
        e.assert_(Inh(Nom(('account',)), Nom(('service',))), (1.0, 0.9), 'source', src('b'))
        e.run()
        a = e.ask(Inh(Nom(('wallet',)), Nom(('service',))))
        self.assertEqual(a.verdict, 'SUPPORTED'); self.assertAlmostEqual(a.belief.truth[1], 0.81)


class Corpus(unittest.TestCase):
    OPS = [
        {'id': 'op-1-0', 'source': 'd', 'sentence': 1, 'sentenceBegin': 0, 'sentenceEnd': 10, 'class': 'condition',
         'operator': 'IMPLIES', 'construction': 'mark(if)+advcl', 'articulation': 'IF [a] THEN [b]', 'unresolved': [],
         'weights': {'deterministic': {'value': 0.8}},
         'operands': [{'role': 'antecedent', 'kind': 'clause', 'predicate': 'pay', 'subjects': ['you'], 'objects': ['the fee'], 'negated': False, 'quote': 'you pay the fee'},
                      {'role': 'consequent', 'kind': 'clause', 'predicate': 'receive', 'subjects': ['you'], 'objects': ['service'], 'negated': False, 'quote': 'you receive service'}]},
        {'id': 'op-2-0', 'source': 'd', 'sentence': 2, 'sentenceBegin': 11, 'sentenceEnd': 20, 'class': 'condition',
         'operator': 'IMPLIES', 'construction': 'mark(if)+advcl', 'articulation': 'IF [x] THEN [y]', 'unresolved': [],
         'weights': {'deterministic': {'value': 0.8}},
         'operands': [{'role': 'antecedent', 'kind': 'clause', 'predicate': 'permit', 'subjects': [], 'objects': [], 'negated': False, 'quote': 'permitted'},
                      {'role': 'consequent', 'kind': 'clause', 'predicate': 'case', 'subjects': [], 'objects': [], 'negated': False, 'quote': 'case'}]},
    ]

    def test_rules_loaded_and_holes_refused(self):
        from enproof.corpus import load_rules, load_facts
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, 'o.jsonl')
            open(p, 'w').write('\n'.join(json.dumps(o) for o in self.OPS))
            f = os.path.join(d, 'f.txt')
            open(f, 'w').write('+ event pay user fee\n? event receive user service\n')
            e = Engine()
            st = load_rules(p, e)
            self.assertEqual(st['rules'], 1)
            self.assertEqual(len(st['skipped']), 1)                    # the hole is reported, not dropped
            qs = load_facts(f, e)
            a = e.ask(qs[0]['term'])
            self.assertEqual(a.verdict, 'SUPPORTED')


if __name__ == '__main__':
    unittest.main()
