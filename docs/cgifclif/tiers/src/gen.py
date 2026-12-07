import json, sys, re, collections
import os; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from atoms5 import A
M = json.load(open(sys.argv[1]))
OUT = sys.argv[2]

prior = {}; supp = {}; tier_of = {}
for s in M['seeds']:
    for c in s['components']:
        role = c.get('role') or 'primary'
        p = M['nars']['defaults'].get(role, [0.85, 0.6])[1]
        if s.get('supplementary'): p = M['nars']['defaults']['supplementary'][1]
        if c['key'] == 'finch-law-discourse': p = M['nars']['defaults']['first_list_tier'][1]
        prior[c['key']] = p; tier_of[c['key']] = s['tier']
BAND = {'S': 0.4, 'L': 0.3, 'U': 0.2}

def q(s): return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"
def toplevel(f):
    d = 0; n = 0; i = 0
    for ch in f:
        if ch == '(':
            if d == 0: n += 1
            d += 1
        elif ch == ')':
            d -= 1
            if d < 0: raise ValueError('unbalanced: ' + f)
    if d != 0: raise ValueError('unbalanced: ' + f)
    return n

FAMILIES = {
 'equity-corrects-letter': ('Equity corrects a law where its general words fail the case, by the lawgiver\'s intent.',
   ['aristotle.epieikeia-corrects-law','aristotle.equity-intention','aquinas.letter-and-necessity','aquinas.epikeia-virtue','stgerman.equity-defined','digest.praetorian-law','digest.sense-not-words','digest.aequitas-spectanda','colitt.equity-of-statute','case.earl-of-oxford','gilbert.praetorian-analogy','grotius.equitable-interpretation','pothier.common-intention']),
 'no-unjust-enrichment': ('No one is to be enriched at another\'s expense; what is gained so is restored.',
   ['aristotle.corrective','cicero.no-gain-from-another','digest.no-enrichment-12.6.14','digest.no-enrichment-50.17.206','pufendorf.restitution','domat.payment-not-due','grotius.restore-and-enrichment','gratian.restitution-penance','sext.peccatum-non-dimittitur','pomeroy.constructive-trust','case.keech-v-sandford']),
 'pacta-servanda': ('Agreements are to be kept.',
   ['digest.pacta-servabo','liber-extra.pacta-nuda','pufendorf.pacts-kept','grotius.promises','grotius.appetitus-societatis','vattel.faith-of-treaties','cicero.justice-first-office','xii.uti-lingua','us.contracts-clause','case.fletcher-v-peck']),
 'unjust-law-not-law': ('An enactment contrary to natural or divine law is not law.',
   ['augustine.unjust-law-not-law','aquinas.all-law-from-eternal','aquinas.conclusion-and-determination','aquinas.unjust-law-binding','cicero.pernicious-decrees','cicero.decrees-not-justice','gratian.natural-law-prevails','finch.positive-against-reason-void','bl.law-of-nature-supreme','hooker.consent-makes-law']),
 'law-of-the-land': ('No one is deprived of liberty or property except by judgment of peers or the law of the land.',
   ['mc.c39-law-of-land','mc.confirmation-1297','coke2.due-process','por.consent-to-taxes','us.due-process-takings','us.fourteenth','tn.law-of-land','case.vanzant-v-waddel']),
 'justice-not-sold-or-delayed': ('Right and justice are not sold, denied or delayed; every injury has a remedy.',
   ['mc.c40-justice-not-sold','coke2.justice-free-full-speedy','tn.open-courts','bl.ubi-jus','case.marbury-ubi-jus','pomeroy.maxim-no-wrong-without-remedy','torah.just-judgment']),
 'consent-to-burdens': ('What touches all is approved by all; no tax or law without consent.',
   ['code.quod-omnes-tangit','sext.quod-omnes-tangit','mc.common-counsel','por.consent-to-taxes','bor.prerogative-taxation','fortescue.dominium-politicum','hooker.consent-makes-law','us.declaration-consent','suarez.power-in-community']),
 'ruler-under-law': ('The ruler is under God and the law.',
   ['bracton.king-under-law','torah.king-under-law','code.digna-vox','fortescue.body-politic','bor.suspending-power','bor.dispensing-power','vattel.fundamental-laws','chitty.no-wrong']),
 'ruler-above-law': ('The ruler is released from the laws (the counter-family; conflicts with ruler-under-law).',
   ['digest.princeps-solutus','digest.quod-principi-placuit','bl.parliament-sovereign','baldus.rex-imperator']),
 'talion-and-compensation': ('Injury is answered by like injury or by its value.',
   ['torah.talion','talmud.talion-as-money','hammurabi.talion','xii.talio']),
 'custom-as-law': ('Reasonable long custom has the force of law.',
   ['aquinas.custom-force-of-law','digest.custom-desuetude','gratian.laws-confirmed-by-use','liber-extra.custom-reasonable','glanvill.unwritten-laws','bracton.unwritten-custom','bl.custom-tests','malynes.customary-not-sovereign']),
 'mandamus-ministerial': ('A clear ministerial duty can be compelled; a discretion cannot be directed.',
   ['fitzherbert.writs-de-cursu','high.mandamus-ministerial','high.no-mandamus-discretion','case.marbury-ministerial','case.kendall-v-stokes','case.baggs-case','case.r-v-barker','coke4.chancery-two-powers','case.decatur-v-paulding','case.kentucky-v-dennison','case.mississippi-v-johnson','high.discretionary-grant','high.no-mandamus-to-illegal-act']),
 'parens-patriae': ('The sovereign has care of those who cannot care for themselves.',
   ['staunford.idiots-lands','chitty.parens-patriae','staunford.wardship','sr.prerogativa-regis-fools','case.eyre-v-shaftsbury']),
 'equitable-defences': ('Equity withholds relief from the unclean, the stale and the volunteer.',
   ['case.dering-clean-hands','pomeroy.maxim-clean-hands','case.smith-v-clay-laches','pomeroy.maxim-vigilant','case.ellison-volunteer','pomeroy.maxim-do-equity']),
 'superior-court-controls-inferior': ('A superior court keeps inferior courts and officers within their jurisdiction and makes them do justice.',
   ['coke4.kings-bench-superintends','case.baggs-case','high.prohibition','fitzherbert.procedendo','high.quo-warranto']),
 'continuity-of-received-law': ('Law in force before a change of sovereignty continues until the new legislature alters it.',
   ['tn.continuity-1796','tn.reception','cooper.tn-chancery-follows-english']),
 'lex-posterior': ('Of two conflicting enactments of one authority, the later prevails.',
   ['xii.last-word-law','institutes.natural-immutable']),
}

ids = set(); per_tier = collections.Counter(); per_band = collections.Counter(); unsure = []
lines = []
L = lines.append
L('(cl-module "https://trikeshed.local/legal-seven-tiers/v1"')
L("(cl-imports \"https://trikeshed.local/legal-seed-manifest/v1\")")
L(f"(cl-comment {q('Seven legal authority tiers, drafted from recall of the seed works on 2026-12-06, before any scan. Tier numbers and names follow manifest.json (schema trikeshed.legal-seed-manifest/v1): tier 7 is highest (eternal and divine law), tier 1 lowest (positive municipal law), and (TierAbove 7 6) ... (TierAbove 2 1). Every atom cites its passage by reference, quotes nothing at length, and carries a NARS truth value whose confidence is below its seed scan prior, so scans revise it. SUMO is benchmark and test material only; no class here comes from SUMO.')})")
L('')
L(f"(cl-comment {q('Confidence rule. Band S (doctrine and locator recalled firmly) = 0.4; L (doctrine firm, locator approximate) = 0.3; U (unsure) = 0.2. Each is then capped at the seed prior minus 0.1: primary and reporter 0.6, router 0.5, supplementary 0.4, first-list 0.35. With w = c/(1-c), a recall atom weighs at most 0.67 against 1.5 for a primary scan at c 0.6, so one matching scan carries the revision.')})")
L('')
L(f"(cl-comment {q('Vocabulary: Doctrine, fromWork, locator, doctrineTier, gloss, asserts (IKL that), memoryTruth f c, provenance, unsure. Deontic and Hohfeld terms (burden, claim, permit, noright, embargo, power, liability, immunity, disability) and defeasibility terms (rule, strict, defeasible, defeater, overrides, conflicts, opposite, later, more-specific) are those of the spec, Part 3.')})")
L("(forall (d) (if (Doctrine d) (exists (w t l) (and (fromWork d w) (doctrineTier d t) (locator d l) (Tier t)))))")
L("(forall (d w s t) (if (and (fromWork d w) (componentOf w s) (seedTier s t)) (doctrineTier d t)))")
L(f"(cl-comment {q('doctrineTier and the spec predicate tier use the same numbering since the spec took the manifest order (7 highest) on 2026-12-06, so they are joined below.')})")
L("(forall (d f c) (if (memoryTruth d f c) (and (< c 0.5) (provenance d recall))))")
L("(forall (d p) (if (asserts d p) (Doctrine d)))")
L("(forall (d t) (iff (doctrineTier d t) (tier d t)))")
L(f"(cl-comment {q('Override by tier, written against TierAbove under the manifest numbering (7 highest), as the spec authority-tiers axioms now are. Within a tier, specificity then recency decide, as in the spec.')})")
L("(forall (r s t u) (if (and (doctrineTier r t) (doctrineTier s u) (TierAbove t u) (conflicts r s)) (overrides r s)))")
L("(forall (r s t) (if (and (doctrineTier r t) (doctrineTier s t) (conflicts r s) (more-specific r s)) (overrides r s)))")
L("(forall (r s t) (if (and (doctrineTier r t) (doctrineTier s t) (conflicts r s) (not (more-specific s r)) (later r s)) (overrides r s)))")
L("(forall (f d) (if (and (DoctrineFamily f) (inFamily d f)) (Doctrine d)))")
L(f"(cl-comment {q('Persuasive and secondary authority has no tier (spec, Part 3, 2026-12-06). A treatise (router role), a dictum or a party argument keeps the tier of the source it reports and acts only as a defeater (it blocks, but establishes nothing) until a primary or reported source in the same family states the same doctrine. An atom that cites a reported case counts as confirmed, and so does any atom in a family with one.')})")
L("(forall (d) (iff (confirmedByPrimary d) (or (citesReportedCase d) (exists (f e v) (and (inFamily d f) (inFamily e f) (or (citesReportedCase e) (and (fromWork e v) (or (hasRole v primary) (hasRole v reporter)))))))))")
L("(forall (d w) (if (and (fromWork d w) (hasRole w router) (not (hasRole w primary)) (not (confirmedByPrimary d))) (defeater d)))")
L("(forall (d) (if (or (hasAttitude d dicta) (hasAttitude d argument)) (defeater d)))")
L("(forall (d p) (if (and (defeater d) (asserts d p)) (not (establishes d p))))")
L(f"(cl-comment {q('Families group atoms from different tiers that state the same doctrine. Agreement across tiers is convergent evidence for NARS revision; the ruler-under-law and ruler-above-law families conflict, and TierAbove decides between them.')})")
L('')

tiername = {t['tier']: t['name'] for t in M['tiers']}
for t in [7,6,5,4,3,2,1]:
    L(f"(cl-comment {q(f'===== Tier {t}: {tiername[t]} =====')})")
    for (tt, w, i, loc, band, f, gloss, form, uns) in [x for x in A if x[0] == t]:
        if w not in prior: raise SystemExit('unknown work ' + w)
        if tier_of[w] != tt: raise SystemExit(f'tier mismatch {i}: atom {tt} vs manifest {tier_of[w]}')
        if i in ids: raise SystemExit('dup ' + i)
        ids.add(i)
        c = round(min(BAND[band], prior[w] - 0.1), 2)
        n = toplevel(form)
        body = form if n == 1 else '(and ' + form + ')'
        did = f'"t{t}.{i}"'
        L('')
        L(f'(Doctrine {did}) (fromWork {did} "{w}") (doctrineTier {did} {t})')
        L(f'(locator {did} {q(loc)})')
        L(f'(gloss {did} {q(gloss)})')
        L(f'(asserts {did} (that {body}))')
        L(f'(memoryTruth {did} {f} {c}) (provenance {did} recall) (recallBand {did} {band})')
        if i.startswith('case.'): L(f'(citesReportedCase {did})')
        if uns:
            L(f'(unsure {did} {q(uns)})'); unsure.append((t, i, uns))
        per_tier[t] += 1; per_band[(t, band)] += 1
    L('')

L(f"(cl-comment {q('===== Doctrine families across tiers =====')})")
for fam, (desc, members) in FAMILIES.items():
    L(f'(DoctrineFamily "{fam}") (familyGloss "{fam}" {q(desc)})')
    for m in members:
        if m not in ids: raise SystemExit(f'family {fam}: unknown atom {m}')
        t = [x[0] for x in A if x[2] == m][0]
        L(f'(inFamily "t{t}.{m}" "{fam}")')
L('(conflicts "ruler-under-law" "ruler-above-law")')
L(')')
text = '\n'.join(lines) + '\n'
toplevel(text)  # whole module balanced
open(OUT, 'w').write(text)
print('atoms', len(ids), dict(sorted(per_tier.items(), reverse=True)))
for t in [7,6,5,4,3,2,1]:
    print(t, {b: per_band[(t, b)] for b in 'SLU'})
print('unsure', len(unsure)); print('families', len(FAMILIES), sum(len(v[1]) for v in FAMILIES.values()))
