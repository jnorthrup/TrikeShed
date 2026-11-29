import os, sys, unittest
sys.path.insert(0, os.path.join(os.path.dirname(__file__), '..'))
from enproof import causal, deontic
from enproof.corpus import parse_facts, load_facts
from enproof.engine import Engine
from enproof.lex import Aliases, stem
from enproof.nal import Conj, Deon, Event, Imp, Neg, Nom
from enproof.rete import ReteEngine


def src(i):
    return {'id': i, 'source': 's', 'op': 'X', 'operator': i, 'construction': 'c', 'begin': 0, 'end': 0,
            'sentence': '', 'quote': i, 'weight': 0.8, 'unresolved': [], 'kind': 'k'}


def fact(e, term, conf=0.9, n=[0]):
    n[0] += 1
    return e.assert_(term, (1.0 if not isinstance(term, Neg) else 1.0, conf), 'fact', {'id': f'f{n[0]}', 'line': n[0], 'text': '', 't': None, 'kind': 'fact'})


class ReteMatchesNaive(unittest.TestCase):
    def build(self, cls):
        e = cls()
        e.assert_(Imp(Conj((Event('pay', 'user', 'fee'), Event('sign', 'user', 'form'))), Event('receive', 'user', 'service')), (1.0, 0.8), 'source', src('r1'))
        e.assert_(Imp(Event('receive', 'user', 'service'), Event('owe', 'user', 'thanks')), (1.0, 0.9), 'source', src('r2'))
        e.assert_(Imp(Neg(Event('cancel', 'user', '_')), Event('renew', 'user', '_')), (1.0, 0.7), 'source', src('r3'))
        fact(e, Event('pay', 'user', 'fee')); fact(e, Event('sign', 'user', 'form'))
        e.assert_(Event('cancel', 'user', '_'), (0.0, 0.9), 'fact', {'id': 'fc', 'line': 99, 'text': '', 't': None, 'kind': 'fact'})
        e.run()
        return e

    def test_same_answers_and_truths(self):
        a, b = self.build(Engine), self.build(ReteEngine)
        for q in (Event('owe', 'user', 'thanks'), Event('receive', 'user', 'service'), Event('renew', 'user', '_')):
            x, y = a.ask(q), b.ask(q)
            self.assertEqual(x.verdict, y.verdict, q)
            self.assertAlmostEqual(x.belief.truth[0], y.belief.truth[0]); self.assertAlmostEqual(x.belief.truth[1], y.belief.truth[1])
            self.assertEqual(b.check(y.belief), [])

    def test_late_fact_and_late_rule_both_fire(self):
        e = ReteEngine()
        fact(e, Event('pay', 'user', 'fee'))
        e.run()
        e.assert_(Imp(Event('pay', 'user', 'fee'), Event('receive', 'user', 'service')), (1.0, 0.8), 'source', src('late'))
        self.assertEqual(e.ask(Event('receive', 'user', 'service')).verdict, 'SUPPORTED')

    def test_prefix_nodes_are_shared(self):
        e = ReteEngine()
        for i in range(3):
            e.assert_(Imp(Conj((Event('pay', 'user', 'fee'), Event('sign', 'user', f'f{i}'))), Event('c', 'user', str(i))), (1.0, 0.8), 'source', src(f'r{i}'))
        e.run()
        self.assertEqual(e.stats()['joinNodes'], 1 + 3)           # one shared first pattern, three second patterns


class Deontic(unittest.TestCase):
    def test_breach_of_obligation_and_conflict(self):
        e = ReteEngine(); deontic.load_doctrine(e)
        e.assert_(Deon('O', Event('register', 'user', '_')), (1.0, 0.8), 'source', src('osrc'))
        e.assert_(Neg(Event('register', 'user', '_')), (1.0, 0.9), 'fact', {'id': 'f', 'line': 1, 'text': '', 't': None, 'kind': 'fact'})
        a = e.ask(Event('breach', 'user', 'register'))
        self.assertEqual(a.verdict, 'SUPPORTED'); self.assertEqual(e.check(a.belief), [])
        e.assert_(Deon('F', Event('register', 'user', '_')), (1.0, 0.8), 'source', src('fsrc2'))
        e.run()
        self.assertEqual(len(deontic.conflicts(e)), 1)

    def test_no_breach_when_duty_done(self):
        e = ReteEngine(); deontic.load_doctrine(e)
        e.assert_(Deon('O', Event('register', 'user', '_')), (1.0, 0.8), 'source', src('o'))
        e.assert_(Event('register', 'user', '_'), (1.0, 0.9), 'fact', {'id': 'f', 'line': 1, 'text': '', 't': None, 'kind': 'fact'})
        self.assertEqual(e.ask(Event('breach', 'user', 'register')).verdict, 'NO-PROOF')

    def test_prohibition_breached_by_act(self):
        e = ReteEngine(); deontic.load_doctrine(e)
        e.assert_(Deon('F', Event('share', 'user', 'account')), (1.0, 0.8), 'source', src('fsrc'))
        e.assert_(Event('share', 'user', 'account'), (1.0, 0.9), 'fact', {'id': 'f', 'line': 1, 'text': '', 't': None, 'kind': 'fact'})
        self.assertEqual(e.ask(Event('breach', 'user', 'share')).verdict, 'SUPPORTED')


FACTS = {
    'butfor': "+ nom spark t=1\n+ nom fire t=2\n? why nom fire\n",
    'over': "+ nom spark t=1\n+ nom lightning t=1\n+ nom fire t=2\n? why nom fire\n",
    'late': "+ nom spark t=3\n+ nom fire t=2\n? why nom fire\n",
    'none': "+ nom rain t=1\n+ nom fire t=2\n? why nom fire\n",
}


def run_case(key, rules):
    import tempfile
    with tempfile.NamedTemporaryFile('w', suffix='.facts', delete=False) as f:
        f.write(FACTS[key]); path = f.name
    parsed = parse_facts(path, Aliases())
    def corpus(e):
        for i, (a, c) in enumerate(rules):
            e.assert_(Imp(Nom((stem(a),)), Nom((stem(c),)), 'cause'), (1.0, 0.8), 'source', src(f'r{i}'))
    case = causal.Case(lambda: ReteEngine(), corpus, parsed)
    r = causal.prove_cause(case, parsed[1][0]['term'])
    os.unlink(path)
    return r


class Causality(unittest.TestCase):
    def test_but_for(self):
        r = run_case('butfor', [('spark', 'fire')])
        self.assertEqual(r.verdict, 'CAUSE'); self.assertTrue(r.causes[0]['but_for']); self.assertTrue(r.causes[0]['precedes'])

    def test_overdetermination_is_contributing_not_but_for(self):
        r = run_case('over', [('spark', 'fire'), ('lightning', 'fire')])
        self.assertEqual(r.verdict, 'CONTRIBUTING')
        self.assertTrue(all(not c['but_for'] and c['ness_set'] for c in r.causes))

    def test_cause_after_effect_fails_precedence(self):
        r = run_case('late', [('spark', 'fire')])
        self.assertEqual(r.verdict, 'TEMPORAL-FAIL')

    def test_no_link_no_effect(self):
        r = run_case('none', [('spark', 'fire')])
        self.assertEqual(r.verdict, 'NO-EFFECT')


if __name__ == '__main__':
    unittest.main()
