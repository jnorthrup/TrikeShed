from atoms1 import A, a
# ---------------- TIER 5: canon law, conscience, jus gentium, law merchant ----------------
W = "corpus-juris-civilis"
a(5,W,"digest.ars-boni-et-aequi","Dig. 1.1.1 pr. (Ulpian, citing Celsus)","S",0.95,
  "Ius is named from iustitia; law is the art of the good and the equitable.",
  "(= law (artOf (unionOf good equitable)))")
a(5,W,"digest.public-private","Dig. 1.1.1.2","S",0.95,
  "Law is public (the state of the Roman commonwealth) or private (the interest of individuals); private law is drawn from natural law, the law of nations and civil law.",
  "(forall (l) (if (RomanLaw l) (or (PublicLaw l) (PrivateLaw l))))")
a(5,W,"digest.ius-naturale","Dig. 1.1.1.3","S",0.95,
  "Natural law is what nature has taught all animals.",
  "(forall (x) (if (Animal x) (taughtBy x nature iusNaturale)))")
a(5,W,"digest.ius-gentium","Dig. 1.1.1.4","S",0.95,
  "The law of nations is what all human peoples use.",
  "(forall (p) (if (People p) (uses p iusGentium)))")
a(5,W,"digest.iustitia","Dig. 1.1.10 pr.; Inst. 1.1 pr.","S",0.95,
  "Justice is the constant and perpetual will to render to each his right.",
  "(= justice (constantWillTo (that (renderToEach (suumOf each)))))")
a(5,W,"digest.tria-praecepta","Dig. 1.1.10.1; Inst. 1.1.3","S",0.95,
  "The precepts of law: live honestly, harm no one, give each his own.",
  "(forall (x y) (and (burden x community (that (liveHonestly x))) (embargo x y (that (harm x y))) (burden x y (that (render x y (suumOf y))))))")
a(5,W,"digest.praetorian-law","Dig. 1.1.7.1 (Papinian)","S",0.95,
  "Praetorian law was introduced to aid, supplement or correct the civil law for the public good.",
  "(forall (x) (if (praetorianRule x) (or (aids x iusCivile) (supplements x iusCivile) (corrects x iusCivile))))")
a(5,W,"digest.sense-not-words","Dig. 1.3.17 (Celsus)","S",0.95,
  "To know the laws is not to hold their words but their force and power.",
  "(forall (l) (if (Law l) (governedBy (applicationOf l) (vimAcPotestatem l))))")
a(5,W,"digest.custom-desuetude","Dig. 1.3.32.1 (Julian)","L",0.85,
  "Inveterate custom is kept as law, and laws may be abrogated by the tacit consent of all through disuse.",
  "(forall (c) (if (InveterateCustom c) (hasForceOfLaw c))) (forall (l) (if (desuetude l) (abrogated l)))")
a(5,W,"digest.princeps-solutus","Dig. 1.3.31 (Ulpian)","S",0.9,
  "The prince is released from the laws.",
  "(not (subjectTo princeps leges))")
a(5,W,"digest.quod-principi-placuit","Dig. 1.4.1 pr. (Ulpian)","S",0.95,
  "What pleases the prince has the force of law, since the people conferred its power on him by the lex regia.",
  "(forall (d) (if (decreeOf d princeps) (hasForceOfLaw d)))")
a(5,W,"code.digna-vox","Cod. 1.14.4","S",0.9,
  "It is a word worthy of the ruler's majesty for the prince to profess himself bound by the laws.",
  "(permit princeps people (that (professBound princeps leges)))")
a(5,W,"code.quod-omnes-tangit","Cod. 5.59.5.2","L",0.85,
  "What touches all must be approved by all.",
  "(forall (m) (if (touchesAll m) (requiresApprovalOf m all)))")
a(5,W,"digest.pacta-servabo","Dig. 2.14.7.7 (praetor's edict)","S",0.9,
  "The praetor says: I will uphold agreements made without fraud, not against statutes, plebiscites, senate resolutions or edicts.",
  "(forall (p) (if (and (Pact p) (not (dolus p)) (not (contrary p leges))) (enforces praetor p)))")
a(5,W,"digest.no-enrichment-12.6.14","Dig. 12.6.14 (Pomponius)","S",0.95,
  "By nature it is equitable that no one be made richer by another's loss.",
  "(forall (x y g) (if (gainAtExpenseOf x y g) (burden x y (that (restore x y g)))))")
a(5,W,"digest.no-enrichment-50.17.206","Dig. 50.17.206 (Pomponius)","S",0.95,
  "By natural law it is equitable that no one be enriched by another's loss and wrong.",
  "(forall (x y g) (if (and (gainAtExpenseOf x y g) (wrongTo y g)) (burden x y (that (restore x y g)))))")
a(5,W,"digest.aequitas-spectanda","Dig. 50.17.90 (Paul)","S",0.95,
  "In all things, and above all in law, equity is to be regarded.",
  "(forall (l) (if (Law l) (regards (applicationOf l) equity)))")
a(5,W,"digest.regula","Dig. 50.17.1 (Paul)","S",0.95,
  "Law is not taken from the rule; the rule is made from the law that exists.",
  "(forall (r) (if (Regula r) (derivesFrom r ius)))")
a(5,W,"institutes.natural-immutable","Inst. 1.2.11","L",0.85,
  "Natural laws, set by divine providence, stay firm and unchanged; civil laws change by tacit consent or later statute.",
  "(forall (l) (if (NaturalLaw l) (Immutable l)))")

W = "corpus-juris-canonici"
a(5,W,"gratian.golden-rule","Decretum D.1 d.a.c.1","S",0.95,
  "Mankind is ruled by natural law and by customs; natural law is what is in the Law and the Gospel, by which each is commanded to do to another what he wishes done to himself.",
  "(forall (x y p) (if (wishesDoneTo x p) (burden x y (that (doTo x y p)))))")
a(5,W,"gratian.natural-law-prevails","Decretum D.8 d.p.c.1; D.9 d.p.c.11","L",0.85,
  "Natural law prevails in dignity over customs and constitutions; whatever is contrary to it is void.",
  "(forall (c) (if (and (or (Custom c) (Constitution c)) (contrary c iusNaturale)) (void c)))")
a(5,W,"gratian.laws-confirmed-by-use","Decretum D.4 d.p.c.3","L",0.8,
  "Laws are instituted when promulgated and confirmed when approved by the usage of those who live under them.",
  "(forall (l) (if (and (promulgated l) (approvedByUse l)) (confirmed l)))")
a(5,W,"gratian.restitution-penance","Decretum C.14 q.6 c.1 (Augustine)","S",0.9,
  "If another's thing for which sin was committed can be restored and is not, penance is feigned, not done.",
  "(forall (x y g) (if (and (wrongfullyHolds x y g) (canRestore x g) (not (restores x y g))) (not (forgiven x))))")
a(5,W,"liber-extra.pacta-nuda","X 1.35.1","S",0.9,
  "Agreements, however bare, are to be kept.",
  "(forall (x y p) (if (nudePact x y p) (burden x y p)))")
a(5,W,"liber-extra.custom-reasonable","X 1.4.11 (Cum tanto)","L",0.8,
  "Custom derogates from positive law only if reasonable and lawfully prescribed.",
  "(forall (c l) (if (and (Custom c) (PositiveLaw l) (Reasonable c) (prescribed c)) (overrides c l)))")
a(5,W,"liber-extra.novit","X 2.1.13 (Novit)","S",0.85,
  "The Church judges temporal matters by reason of sin (ratione peccati).",
  "(forall (m) (if (involvesSin m) (jurisdiction ecclesia m)))")
a(5,W,"liber-extra.bad-faith-no-prescription","X 2.26.20 (Lateran IV c.41)","L",0.85,
  "No prescription runs without good faith, ecclesiastical or civil.",
  "(forall (x g) (if (malaFides x g) (not (prescribes x g))))")
a(5,W,"liber-extra.against-conscience","X 5.39.44","U",0.7,
  "Whatever is done against conscience builds toward hell.",
  "(forall (x a) (if (actsAgainst x (conscienceOf x) a) (Sin a)))",
  "Decretal and locator uncertain.")
a(5,W,"sext.peccatum-non-dimittitur","VI 5.12 reg. 4","S",0.9,
  "Sin is not remitted unless what was taken is restored.",
  "(forall (x y g) (if (and (took x y g) (not (restores x y g))) (not (forgiven x))))")
a(5,W,"sext.quod-omnes-tangit","VI 5.12 reg. 29","S",0.9,
  "What touches all ought to be approved by all.",
  "(forall (m) (if (touchesAll m) (requiresApprovalOf m all)))")

W = "bartolus-baldus-commentaria"
a(5,W,"bartolus.statutes-conflict","Bartolus, Comm. on C. 1.1.1 (Cunctos populos)","L",0.8,
  "Bartolus's statute theory: a city's statutes bind its own subjects; statutes about things follow where the thing lies.",
  "(forall (s r) (if (and (StatuteAbout s r) (RealThing r)) (governedBy r (lawOf (situsOf r)))))")
a(5,W,"bartolus.civitas-sibi-princeps","Bartolus, Comm. on D. (locator uncertain)","U",0.7,
  "A city that recognises no superior is its own prince.",
  "(forall (c) (if (and (City c) (not (exists (s) (superiorOf s c)))) (= (princeOf c) c)))",
  "Doctrine is Bartolan; the lex it glosses is not recalled with confidence.")
a(5,W,"baldus.rex-imperator","Baldus, Comm. (locator uncertain)","U",0.65,
  "The king in his kingdom is emperor.",
  "(forall (k r) (if (kingOf k r) (hasPowersIn k emperor r)))",
  "The maxim is also credited to Azo and to French canonists; attribution to Baldus is uncertain.")

W = "vitoria-relectiones"
a(5,W,"vitoria.indians-true-owners","De Indis q.1, conclusion","L",0.85,
  "The Indians before the Spaniards came were true owners, publicly and privately; unbelief or sin does not destroy dominion.",
  "(forall (x) (if (and (Indian x) (Infidel x)) (holdsDominion x)))")
a(5,W,"vitoria.invalid-titles","De Indis q.2","L",0.85,
  "The emperor is not lord of the world, the pope has no temporal power over unbelievers, and discovery gives no title to lands already owned.",
  "(and (not (lordOfWorld emperor)) (forall (l) (if (ownedBy l (some people)) (not (titleByDiscovery l)))))")
a(5,W,"vitoria.ius-communicationis","De Indis q.3 a.1","L",0.85,
  "By the law of nations all peoples have a right of natural society and communication: to travel and trade, without harm.",
  "(forall (x y) (if (and (People x) (People y)) (permit x y (that (travelAndTrade x y)))))")
a(5,W,"vitoria.ius-gentium-gentes","De Indis q.3 a.1","L",0.8,
  "What natural reason has established among all nations is called the law of nations (gentes, where Gaius had homines).",
  "(= iusGentium (establishedAmong naturalReason nations))")
a(5,W,"vitoria.only-cause-wrong","De Iure Belli q.1 (c. §13)","L",0.85,
  "The one and only just cause of war is a wrong received.",
  "(forall (w) (if (JustWar w) (exists (i) (and (Injury i) (causeOf i w)))))")

W = "grotius-war-peace"
a(5,W,"grotius.appetitus-societatis","DJBP Prolegomena §§6-8","S",0.9,
  "Law springs from man's desire for ordered society: abstaining from another's goods, restoring them, keeping promises, repairing damage done by fault, and punishment as deserved.",
  "(forall (x y p) (if (promises x y p) (burden x y p))) (forall (x y d) (if (and (causes x d) (fault x d) (sufferedBy d y)) (burden x y (that (repair x d)))))")
a(5,W,"grotius.etiamsi-daremus","DJBP Prolegomena §11","S",0.95,
  "These things would hold even if we granted, what cannot be granted without wickedness, that there is no God.",
  "(holdsIndependentOf naturalLaw (that (exists (g) (= g God))))")
a(5,W,"grotius.right-reason","DJBP I.1.10.1","S",0.95,
  "Natural law is a dictate of right reason showing an act to be morally base or necessary by its agreement or disagreement with rational nature.",
  "(= naturalLaw (dictateOf rightReason))")
a(5,W,"grotius.immutable-even-to-god","DJBP I.1.10.5","S",0.9,
  "Natural law is so unchangeable that God cannot change it, just as he cannot make two times two not four.",
  "(forall (p) (if (precept p naturalLaw) (not (changeableBy p God))))")
a(5,W,"grotius.restore-and-enrichment","DJBP II.10.1-2","L",0.85,
  "Ownership obliges one who holds another's thing to restore it, and one enriched by another's thing to restore the gain.",
  "(forall (x y g) (if (enrichedBy x (thingOf y) g) (burden x y (that (restore x y g)))))")
a(5,W,"grotius.promises","DJBP II.11","L",0.85,
  "A perfect promise transfers a right to the promisee and must be kept.",
  "(forall (x y p) (if (perfectPromise x y p) (and (claim y x p) (burden x y p))))")
a(5,W,"grotius.equitable-interpretation","DJBP II.16.26","U",0.75,
  "Words of a compact are read by the evident intent; where the letter would lead to what the parties cannot have meant, an exception is implied.",
  "(forall (c x) (if (and (Compact c) (literalReadingAbsurd c x)) (decidesAs interpretation x (that (follow (intentOf c))))))",
  "Section number recalled loosely.")
a(5,W,"grotius.reparation-by-fault","DJBP II.17.1","L",0.85,
  "From a wrong done by fault arises by nature an obligation to repair the loss.",
  "(forall (x y d) (if (and (causes x d) (fault x d) (sufferedBy d y)) (burden x y (that (repair x d)))))")
a(5,W,"grotius.just-causes","DJBP II.1.2","L",0.85,
  "Just causes of war are defence, recovery of what is owed, and punishment.",
  "(forall (w) (if (JustWar w) (or (Defence w) (Recovery w) (Punishment w))))")

W = "vattel-law-nations"
a(5,W,"vattel.defined","Droit des gens, Prelim. §3","L",0.85,
  "The law of nations is the science of the rights that exist between nations and the obligations that answer to them.",
  "(forall (n m p) (if (and (Nation n) (Nation m) (claim n m p)) (burden m n p)))")
a(5,W,"vattel.equality","Droit des gens, Prelim. §18","S",0.9,
  "Nations are naturally equal: a dwarf is as much a man as a giant, and a small republic as much a sovereign state as the most powerful kingdom.",
  "(forall (n m) (if (and (SovereignState n) (SovereignState m)) (equalInRights n m)))")
a(5,W,"vattel.necessary-voluntary","Droit des gens, Prelim. §§7, 21","L",0.8,
  "The necessary law of nations is natural law applied to nations and binds conscience; the voluntary law is what nations must allow among themselves for the common good.",
  "(and (bindsInConscience necessaryLawOfNations nations) (binds voluntaryLawOfNations nations))")
a(5,W,"vattel.fundamental-laws","Droit des gens I.3 §§27-34","L",0.85,
  "The constitution is the fundamental law; a legislature given power to make laws cannot alter the fundamental laws unless expressly empowered.",
  "(forall (g f) (if (and (Legislature g) (FundamentalLaw f) (not (expresslyEmpowered g f))) (disability g nation (that (alter g f)))))")
a(5,W,"vattel.no-interpretation-needed","Droit des gens II.17 §263","L",0.8,
  "It is not allowable to interpret what has no need of interpretation.",
  "(forall (t) (if (unambiguous t) (embargo interpreter parties (that (interpret interpreter t)))))")
a(5,W,"vattel.faith-of-treaties","Droit des gens II.15 §§218-221","U",0.75,
  "The faith of treaties is sacred; a nation that violates it violates the law of nations.",
  "(forall (n m t) (if (and (Treaty t n m) (violates n t)) (violates n lawOfNations)))",
  "Section range recalled loosely.")

W = "malynes-lex-mercatoria"
a(5,W,"malynes.customary-not-sovereign","Lex Mercatoria, Preface; Pt I c.1","L",0.8,
  "The law merchant is customary law approved by the authority of all kingdoms, not a law established by the sovereignty of any prince.",
  "(and (CustomaryLaw lexMercatoria) (not (exists (p) (madeBy lexMercatoria p))))")
a(5,W,"malynes.summary-arbitration","Lex Mercatoria (locator uncertain)","U",0.7,
  "Merchant causes are to be decided summarily, by arbitration or by the custom of merchants, not by the technicalities of the common law.",
  "(forall (c) (if (MerchantCause c) (decidedBy c (customOf merchants))))",
  "Doctrine recalled; Chancery and Admiralty enforcement is the manifest's anchor, not a passage I can place.")
a(5,W,"malynes.bills-of-exchange","Lex Mercatoria Pt III","U",0.7,
  "Bills of exchange are the foundation of merchants' dealing and bind by their custom.",
  "(forall (b) (if (BillOfExchange b) (bindingBy b (customOf merchants))))",
  "Part number uncertain.")

W = "pothier-obligations"
a(5,W,"pothier.contract-defined","Obligations §3","L",0.8,
  "A contract is an agreement by which two parties reciprocally, or one of them, promise and bind themselves to give or do something.",
  "(forall (c) (iff (Contract c) (exists (x y p) (and (promises x y p) (burden x y p)))))")
a(5,W,"pothier.common-intention","Obligations §91","L",0.85,
  "In contracts seek the common intention of the parties rather than the grammatical sense of the words; source of Code civil art. 1156.",
  "(forall (c) (if (Contract c) (governedBy (meaningOf c) (commonIntentionOf c))))")
a(5,W,"pothier.foreseeable-damages","Obligations §§159-160","L",0.85,
  "A debtor not in bad faith answers only for the damages foreseen or foreseeable when the contract was made; cited in Hadley v Baxendale.",
  "(forall (x y d) (if (and (breaches x y) (not (malaFides x)) (not (foreseeable d))) (not (liability x y (that (pay x y d))))))")
a(5,W,"pothier.error-substance","Obligations §17","U",0.75,
  "Error about the substance of the thing contracted for annuls the agreement.",
  "(forall (x c) (if (and (contracts x c) (mistakeAsToSubstance x c)) (void c)))",
  "Section number uncertain.")
a(5,W,"pothier.natural-obligations","Obligations §§173, 191-197","U",0.7,
  "A natural obligation binds in conscience but gives no action; what is paid on it cannot be recovered.",
  "(forall (x y p) (if (naturalObligation x y p) (and (bindsInConscience p x) (not (actionFor y x p)))))",
  "Section numbers uncertain.")

W = "gentili-de-jure-belli"
a(5,W,"gentili.war-defined","De Jure Belli I.2","L",0.8,
  "War is a just contest of public arms.",
  "(forall (w) (iff (War w) (and (PublicArms w) (JustContest w))))")
a(5,W,"gentili.just-both-sides","De Jure Belli I.6","U",0.7,
  "A war may be just on both sides, as each may believe in good faith.",
  "(exists (w x y) (and (War w x y) (JustFor w x) (JustFor w y)))",
  "Chapter uncertain.")

W = "wolff-jus-gentium"
a(5,W,"wolff.civitas-maxima","Jus Gentium, Prolegomena §§7-10","U",0.7,
  "Nations together form a supreme state (civitas maxima) whose fictive ruler's will is the voluntary law of nations.",
  "(forall (n) (if (Nation n) (memberOf n civitasMaxima)))",
  "Section numbers uncertain.")
a(5,W,"wolff.equality","Jus Gentium, Prolegomena §16","U",0.7,
  "All nations are by nature equal.",
  "(forall (n m) (if (and (Nation n) (Nation m)) (equalInRights n m)))",
  "Section number uncertain.")

W = "martens-recueil-traites"
a(5,W,"martens.treaty-record","Recueil, passim","U",0.6,
  "The Recueil is a record of treaties: positive conventional law of nations between the parties, not doctrine.",
  "(forall (t) (if (recordedIn t martensRecueil) (and (Treaty t) (PositiveLaw t))))",
  "A collection, so it supplies records rather than doctrines; this atom only types its contents.")

# ---------------- TIER 4: fundamental organic compacts and sovereign prerogative ----------------
W = "magna-carta-petition-bill-of-rights"
a(4,W,"mc.church-free","Magna Carta 1215 c.1","S",0.95,
  "The English Church shall be free, with its rights whole and its liberties unimpaired.",
  "(immunity anglicanaEcclesia crown (that (impair crown (libertiesOf anglicanaEcclesia))))")
a(4,W,"mc.common-counsel","Magna Carta 1215 c.12","S",0.95,
  "No scutage or aid save the three customary aids shall be imposed except by the common counsel of the realm.",
  "(forall (t) (if (and (Scutage t) (not (customaryAid t)) (not (commonCounselGiven t))) (disability crown realm (that (levy crown t)))))")
a(4,W,"mc.c39-law-of-land","Magna Carta 1215 c.39 (1297 c.29)","S",0.95,
  "No free man shall be taken, imprisoned, disseised, outlawed, exiled or destroyed except by the lawful judgment of his peers or by the law of the land.",
  "(forall (x) (if (FreeMan x) (immunity x crown (that (imprison crown x (without (or judgmentOfPeers lexTerrae)))))))")
a(4,W,"mc.c40-justice-not-sold","Magna Carta 1215 c.40 (1297 c.29)","S",0.95,
  "To no one will we sell, to no one deny or delay right or justice.",
  "(forall (x) (and (embargo crown x (that (sellJustice crown x))) (embargo crown x (that (denyOrDelayJustice crown x)))))")
a(4,W,"mc.c61-security","Magna Carta 1215 c.61","S",0.9,
  "Twenty-five barons may distrain the king if he breaches the charter and does not amend.",
  "(forall (b) (if (and (securityBaron b) (breaches crown magnaCarta) (not (amends crown))) (power b crown (that (distrain b crown)))))")
a(4,W,"mc.confirmation-1297","25 Edw. I (1297), Confirmatio Cartarum","S",0.9,
  "The charter, confirmed as statute in 1297, binds as the common law of the land, and judgments against it are void.",
  "(forall (j) (if (and (Judgment j) (contrary j magnaCarta)) (void j)))")
a(4,W,"por.consent-to-taxes","Petition of Right 1628 (3 Car. I c.1)","S",0.95,
  "No gift, loan, benevolence or tax without common consent by Act of Parliament; no imprisonment without cause shown; no billeting; no commissions of martial law.",
  "(forall (t) (if (and (Tax t) (not (consentedByParliament t))) (disability crown subjects (that (levy crown t))))) (forall (x) (immunity x crown (that (imprison crown x (without causeShown)))))")
a(4,W,"bor.suspending-power","Bill of Rights 1689, art. 1","S",0.95,
  "The pretended power of suspending laws by regal authority without consent of Parliament is illegal.",
  "(disability crown realm (that (suspendLaws crown (without consentOfParliament))))")
a(4,W,"bor.dispensing-power","Bill of Rights 1689, art. 2","S",0.95,
  "The pretended power of dispensing with laws by regal authority, as it has been assumed and exercised of late, is illegal.",
  "(disability crown realm (that (dispenseLaws crown (asLatelyExercised))))")
a(4,W,"bor.prerogative-taxation","Bill of Rights 1689, art. 4","S",0.95,
  "Levying money for the Crown by pretence of prerogative, without grant of Parliament, is illegal.",
  "(disability crown realm (that (levyByPrerogative crown)))")
a(4,W,"bor.petition","Bill of Rights 1689, art. 5","S",0.95,
  "It is the right of subjects to petition the king.",
  "(forall (x) (permit x crown (that (petition x crown))))")
a(4,W,"bor.speech-in-parliament","Bill of Rights 1689, art. 9","S",0.95,
  "Freedom of speech and debates in Parliament ought not to be impeached or questioned in any court.",
  "(forall (c) (if (Court c) (disability c parliament (that (question c (debatesIn parliament))))))")
a(4,W,"bor.excessive-bail","Bill of Rights 1689, art. 10","S",0.95,
  "Excessive bail ought not to be required, nor excessive fines imposed, nor cruel and unusual punishments inflicted.",
  "(forall (x) (and (immunity x crown (that (excessiveBail x))) (immunity x crown (that (cruelUnusual x)))))")

W = "coke-second-institute"
a(4,W,"coke2.due-process","2 Inst. 50","L",0.85,
  "Per legem terrae means by the due process of the common law: by indictment, presentment or original writ.",
  "(= lexTerrae dueProcessOfLaw)")
a(4,W,"coke2.justice-free-full-speedy","2 Inst. 55-56","L",0.85,
  "Justice must be free, for nothing is more odious than justice to be sold; full, for it must not halt; and speedy, for delay is a kind of denial.",
  "(forall (x) (and (claim x crown (that (freeJustice x))) (claim x crown (that (speedyJustice x)))))")

W = "fortescue-de-laudibus-governance"
a(4,W,"fortescue.dominium-politicum","De Laudibus c.9","S",0.9,
  "The king of England rules by a political and royal dominion: he cannot change the laws without his subjects' assent nor burden them with impositions against their will.",
  "(and (disability king realm (that (changeLaws king (without assentOfSubjects)))) (disability king realm (that (impose king (without assentOfSubjects)))))")
a(4,W,"fortescue.body-politic","De Laudibus c.13","L",0.8,
  "A people forms a kingdom as a body politic, with the law as its sinews and the king as its head; the head cannot change the sinews.",
  "(forall (k r) (if (headOf k r) (not (canAlter k (lawOf r)))))")
a(4,W,"fortescue.regal-france","De Laudibus cc.35-36","U",0.75,
  "France is ruled by royal dominion only, and its people suffer for it; England's mixed rule is better.",
  "(and (regalOnly france) (politicalAndRegal england))",
  "Chapter numbers uncertain.")

W = "staunford-prerogative"
a(4,W,"staunford.idiots-lands","Prerogativa Regis cc.11-12, as expounded by Staunford","L",0.8,
  "The king has custody of the lands of natural fools, taking the profits and finding them necessaries; the lands of lunatics he keeps for their use and restores on recovery.",
  "(forall (x) (if (NaturalFool x) (power crown x (that (custodyOfLands crown x))))) (forall (x) (if (Lunatic x) (burden crown x (that (keepForUse crown (landsOf x))))))",
  "Chapter numbering of Prerogativa Regis varies by edition.")
a(4,W,"staunford.wardship","Prerogativa Regis cc.1-3","U",0.75,
  "The king has wardship of the lands and bodies of heirs under age of tenants in chief.",
  "(forall (h) (if (and (HeirUnderAge h) (tenantInChiefHeir h)) (power crown h (that (wardship crown h)))))",
  "Chapters uncertain.")
a(4,W,"staunford.escheat","Staunford, Exposicion (locator uncertain)","U",0.7,
  "Lands of felons escheat to the lord after the king's year, day and waste.",
  "(forall (x l) (if (and (Felon x) (landOf l x)) (escheatsAfter l yearDayAndWaste)))",
  "Locator uncertain.")

W = "hale-prerogatives-analysis"
a(4,W,"hale.analysis-scheme","Hale, Analysis of the Law","L",0.8,
  "Civil law divides into rights of persons, rights of things, and wrongs with their remedies; Blackstone followed this scheme.",
  "(forall (r) (if (CivilLawRule r) (or (aboutPersons r) (aboutThings r) (aboutWrongs r))))")
a(4,W,"hale.prerogative-by-law","Hale, Prerogatives of the King (locator uncertain)","U",0.7,
  "The king's prerogatives are given and bounded by law; he holds them as a trust for the realm's good.",
  "(forall (p) (if (Prerogative p) (and (boundedBy p law) (heldInTrustFor p realm))))",
  "Hale's divisions (dignity, power, revenue) are recalled; the passage is not placed.")

W = "chitty-prerogatives-crown"
a(4,W,"chitty.parens-patriae","Chitty, Prerogatives c.7 (approx.)","L",0.8,
  "As parens patriae the king has the care of infants, idiots, lunatics and charities, exercised through the Lord Chancellor.",
  "(forall (x) (if (or (Infant x) (Idiot x) (Lunatic x) (Charity x)) (exercisedThrough (power crown x (that (careOf crown x))) lordChancellor)))")
a(4,W,"chitty.no-wrong","Chitty, Prerogatives c.1 (approx.)","L",0.8,
  "The king can do no wrong; prerogative cannot be used to injure the subject.",
  "(forall (x) (disability crown x (that (injureByPrerogative crown x))))")

W = "us-organic-corpus"
a(4,W,"us.declaration-consent","Declaration of Independence, 1776, para. 2","S",0.95,
  "All men are created equal with unalienable rights; governments derive their just powers from the consent of the governed, and the people may alter or abolish a destructive government.",
  "(forall (g) (if (Government g) (derivesJustPowersFrom g (consentOf governed)))) (forall (g) (if (and (Government g) (destructiveOf g rights)) (power people g (that (alterOrAbolish people g)))))")
a(4,W,"us.articles-retained-sovereignty","Articles of Confederation, art. II","S",0.95,
  "Each state retains its sovereignty and every power not expressly delegated to the United States.",
  "(forall (s p) (if (and (State s) (not (expresslyDelegated p))) (retains s p)))")
a(4,W,"us.supremacy","U.S. Const. art. VI cl. 2","S",0.95,
  "The Constitution, laws made in pursuance of it, and treaties are the supreme law of the land, binding state judges.",
  "(forall (l) (if (and (StateLaw l) (contrary l usConstitution)) (overrides usConstitution l)))")
a(4,W,"us.habeas-attainder","U.S. Const. art. I §9 cl. 2-3","S",0.95,
  "The writ of habeas corpus shall not be suspended save in rebellion or invasion; no bill of attainder or ex post facto law shall be passed.",
  "(and (disability congress people (that (passAttainder congress))) (disability congress people (that (passExPostFacto congress))))")
a(4,W,"us.contracts-clause","U.S. Const. art. I §10 cl. 1","S",0.95,
  "No state shall pass any law impairing the obligation of contracts.",
  "(forall (s c) (if (and (State s) (Contract c)) (disability s people (that (impair s (obligationOf c))))))")
a(4,W,"us.law-and-equity","U.S. Const. art. III §2 cl. 1","S",0.95,
  "The judicial power extends to all cases in law and equity arising under the Constitution, laws and treaties.",
  "(forall (c) (if (or (CaseInLaw c) (CaseInEquity c)) (within c federalJudicialPower)))")
a(4,W,"us.due-process-takings","U.S. Const. amend. V","S",0.95,
  "No person shall be deprived of life, liberty or property without due process of law, nor private property taken for public use without just compensation.",
  "(forall (x) (immunity x government (that (deprive government x (without dueProcessOfLaw)))))")
a(4,W,"us.seventh-amendment","U.S. Const. amend. VII","S",0.95,
  "In suits at common law over twenty dollars the right of jury trial is preserved.",
  "(forall (s) (if (and (SuitAtCommonLaw s) (valueOver s 20)) (claim (partyTo s) court (that (juryTrial s)))))")
a(4,W,"us.ninth-tenth","U.S. Const. amends. IX-X","S",0.95,
  "Enumeration of rights does not deny others retained by the people; powers not delegated nor prohibited are reserved to the states or the people.",
  "(forall (p) (if (and (not (delegated p)) (not (prohibitedToStates p))) (reservedTo p (unionOf states people))))")
a(4,W,"us.fourteenth","U.S. Const. amend. XIV §1 (1868)","S",0.95,
  "No state shall deprive any person of life, liberty or property without due process of law, nor deny the equal protection of the laws.",
  "(forall (s x) (if (State s) (immunity x s (that (deprive s x (without dueProcessOfLaw))))))")
W = "organic-charters-us-tn"
a(4,W,"federalist.78","The Federalist No. 78","S",0.9,
  "The judiciary is the least dangerous branch; courts must declare void legislative acts contrary to the Constitution, which is fundamental law.",
  "(forall (a) (if (and (LegislativeAct a) (contrary a usConstitution)) (void a)))")

W = "tennessee-organic-corpus"
a(4,W,"tn.power-in-people","Tenn. Const. 1796 art. XI §1; 1870 art. I §1","L",0.85,
  "All power is inherent in the people; free governments are founded on their authority, and they have an unalienable right to alter, reform or abolish the government.",
  "(forall (g) (if (Government g) (power people g (that (alterOrAbolish people g)))))")
a(4,W,"tn.law-of-land","Tenn. Const. 1796 art. XI §8; 1870 art. I §8","L",0.85,
  "No man shall be taken, imprisoned or disseised but by the judgment of his peers or the law of the land.",
  "(forall (x) (immunity x tennessee (that (imprison tennessee x (without (or judgmentOfPeers lexTerrae))))))")
a(4,W,"tn.open-courts","Tenn. Const. 1796 art. XI §17; 1870 art. I §17","L",0.85,
  "Courts shall be open; every man for an injury shall have remedy by due course of law, and right and justice administered without sale, denial or delay.",
  "(forall (x i) (if (injuredBy x i) (claim x tennessee (that (remedyByDueCourse x i)))))")
a(4,W,"tn.no-retrospective","Tenn. Const. 1870 art. I §20","L",0.85,
  "No retrospective law, or law impairing the obligations of contracts, shall be made.",
  "(disability tennessee people (that (passRetrospective tennessee)))")
a(4,W,"tn.chancery-courts","Tenn. Const. 1870 art. VI §1","L",0.8,
  "Judicial power is vested in a Supreme Court and such circuit, chancery and other inferior courts as the legislature establishes.",
  "(and (holdsJudicialPower supremeCourtTN) (canEstablish generalAssemblyTN chanceryCourt))")
