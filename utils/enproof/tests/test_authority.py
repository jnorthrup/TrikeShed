import os, sys, unittest
sys.path.insert(0, os.path.join(os.path.dirname(__file__), '..'))
from enproof import authority, deontic
from enproof.engine import Engine
from enproof.lex import Aliases
from enproof.nal import Conj, Deon, Event, Imp, Neg
from enproof.rete import ReteEngine

FACT = lambda n: {'id': f'f{n}', 'line': n, 'text': '', 't': None, 'kind': 'fact'}
SRC = lambda i: {'id': i, 'source': 's', 'op': 'X', 'operator': i, 'construction': 'c', 'begin': 0, 'end': 0, 'sentence': '',
                 'quote': i, 'weight': 0.8, 'unresolved': [], 'kind': 'k'}


class Authorities(unittest.TestCase):
    def test_quote_must_exist_in_the_text(self):
        e = ReteEngine()
        st = authority.load_authorities(e, {'cal-civ-2223': 'One who wrongfully detains a thing is an involuntary trustee thereof, for the benefit of the owner.',
                                            'riggs-v-palmer': 'unrelated text'})
        ids = {r['id']: r['why'] for r in st['refused']}
        self.assertIn('riggs-own-wrong', ids)
        self.assertEqual(ids['riggs-own-wrong'], 'quotation not found in the source text')
        self.assertEqual(st['loaded'], 1)

    def test_offsets_slice_the_quote_and_audit_passes(self):
        text = 'xx One who wrongfully\n  detains a thing is an involuntary trustee thereof, for the benefit of the owner. yy'
        e = ReteEngine(); authority.load_authorities(e, {'cal-civ-2223': text})
        e.assert_(Event('wrongful-detention', 'coinbase', 'fund'), (1.0, 0.9), 'fact', FACT(1))
        a = e.ask(Event('constructive-trust', 'coinbase', 'fund'))
        self.assertEqual(a.verdict, 'SUPPORTED')
        self.assertEqual(e.check(a.belief, {'cal-civ-2223': text}), [])
        src = [b for b in e.beliefs.values() if b.rule == 'authority'][0].src
        self.assertEqual(text[src['begin']:src['end']], src['cite_text'])
        bad = text.replace('detains', 'detainz')                  # a text that no longer holds the quotation fails the audit
        self.assertTrue(e.check(a.belief, {'cal-civ-2223': bad}))

    def test_chain_to_duty(self):
        text = 'One who wrongfully detains a thing is an involuntary trustee thereof, for the benefit of the owner'
        e = ReteEngine(); authority.load_authorities(e, {'cal-civ-2223': text})
        e.assert_(Event('wrongful-detention', 'coinbase', 'fund'), (1.0, 0.9), 'fact', FACT(1))
        a = e.ask(Deon('O', Event('hold-for-beneficiary', 'coinbase', 'fund')))
        self.assertEqual(a.verdict, 'SUPPORTED')

    def test_no_trust_without_the_fact(self):
        text = 'One who wrongfully detains a thing is an involuntary trustee thereof, for the benefit of the owner'
        e = ReteEngine(); authority.load_authorities(e, {'cal-civ-2223': text})
        self.assertEqual(e.ask(Event('constructive-trust', 'coinbase', 'fund')).verdict, 'NO-PROOF')


class Hohfeld(unittest.TestCase):
    def mk(self):
        e = ReteEngine(Aliases({'user': {'you', 'user'}, 'coinbase': {'we', 'coinbase'}})); deontic.load_doctrine(e); return e

    def test_duty_has_a_claim_right_for_the_counterparty(self):
        e = self.mk()
        e.assert_(Deon('O', Event('register', 'user', '_')), (1.0, 0.8), 'source', SRC('o'))
        e.run()
        cl = [b for b in deontic.derived_statuses(e) if b.term.mod == 'C']
        self.assertEqual(len(cl), 1)
        self.assertEqual((cl[0].term.act.subj, cl[0].term.act.obj), ('coinbase', 'user'))   # holder coinbase, against user
        self.assertEqual(e.check(cl[0]), [])

    def test_power_has_a_liability_and_takes_effect_when_exercised(self):
        e = self.mk()
        e.assert_(Deon('W', Event('amend', 'coinbase', 'agreement')), (1.0, 0.8), 'source', SRC('w'))
        e.run()
        self.assertEqual(len([b for b in deontic.derived_statuses(e) if b.term.mod == 'L']), 1)
        self.assertEqual(e.ask(Event('effective', 'coinbase', 'amend')).verdict, 'NO-PROOF')
        e.assert_(Event('amend', 'coinbase', 'agreement'), (1.0, 0.9), 'fact', FACT(2))
        self.assertEqual(e.ask(Event('effective', 'coinbase', 'amend')).verdict, 'SUPPORTED')

    def test_prohibition_denies_permission(self):
        e = self.mk()
        e.assert_(Deon('F', Event('share', 'user', 'account')), (1.0, 0.8), 'source', SRC('f'))
        e.run()
        a = e.ask(Deon('P', Event('share', 'user', 'account')))
        self.assertEqual(a.verdict, 'REFUTED')


class Retraction(unittest.TestCase):
    def build(self, cls, skip=None):
        e = cls()
        e.assert_(Imp(Event('a', 'x', '_'), Event('b', 'x', '_')), (1.0, 0.9), 'source', SRC('r1'))
        e.assert_(Imp(Event('c', 'x', '_'), Event('b', 'x', '_')), (1.0, 0.8), 'source', SRC('r2'))
        e.assert_(Imp(Event('b', 'x', '_'), Event('d', 'x', '_')), (1.0, 0.9), 'source', SRC('r3'))
        for n, p in ((1, 'a'), (2, 'c')):
            if skip != n:
                e.assert_(Event(p, 'x', '_'), (1.0, 0.9), 'fact', FACT(n))
        e.run()
        return e

    def truth(self, e, pred):
        a = e.ask(Event(pred, 'x', '_')); return (a.verdict, None if a.belief is None else tuple(round(v, 6) for v in a.belief.truth))

    def test_retract_equals_rebuild(self):
        for cls in (Engine, ReteEngine):
            e = self.build(cls)
            before = self.truth(e, 'd')
            self.assertEqual(before[0], 'SUPPORTED')
            self.assertGreater(e.retract(['f1']), 0)
            fresh = self.build(cls, skip=1)
            self.assertEqual(self.truth(e, 'd'), self.truth(fresh, 'd'), cls.__name__)
            e.retract(['f2'])
            self.assertEqual(self.truth(e, 'd')[0], 'NO-PROOF')
            e2 = self.build(cls); e2.retract(['f1']); e2.retract(['f2'])
            self.assertEqual(self.truth(e2, 'b')[0], 'NO-PROOF')


class HashJoin(unittest.TestCase):
    def test_join_on_shared_variable_uses_the_index(self):
        e = ReteEngine()
        e.assert_(Imp(Conj((Event('hold', '?p', '?x'), Event('own', '?q', '?x'))), Event('owe', '?p', '?q')), (1.0, 0.9), 'source', SRC('r'))
        for i in range(30):
            e.assert_(Event('hold', 'h%d' % i, 'thing%d' % i), (1.0, 0.9), 'fact', FACT(100 + i))
            e.assert_(Event('own', 'o%d' % i, 'thing%d' % i), (1.0, 0.9), 'fact', FACT(200 + i))
        e.run()
        self.assertEqual(e.ask(Event('owe', 'h7', 'o7')).verdict, 'SUPPORTED')
        self.assertEqual(e.ask(Event('owe', 'h7', 'o8')).verdict, 'NO-PROOF')
        st = e.stats()
        self.assertEqual(st['firings'], 30)                 # not 900: only the pairs that share ?x are joined
        self.assertGreater(st['entriesSkippedByIndex'], 500)


if __name__ == '__main__':
    unittest.main()
