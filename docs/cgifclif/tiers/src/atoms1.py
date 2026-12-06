# Tier atoms, part 1: tiers 7 and 6.  Tuple: (tier, work_key, id, locator, band, f, gloss, formula, unsure)
# band: S = doctrine and locator recalled firmly; L = doctrine firm, locator approximate; U = unsure.
A = []
def a(t, w, i, loc, band, f, gloss, form, unsure=None):
    A.append((t, w, i, loc, band, f, gloss, form, unsure))

# ---------------- TIER 7: eternal and divine / revealed law ----------------
W = "aquinas-summa-law"
a(7,W,"aquinas.law-defined","ST I-II q.90 a.4 corp.","S",0.95,
  "Law is an ordinance of reason for the common good, made by whoever has care of the community, and promulgated.",
  "(forall (l) (iff (Law l) (exists (c m) (and (OrdinanceOfReason l) (orderedTo l (commonGood c)) (hasCareOf m c) (madeBy l m) (promulgated l)))))")
a(7,W,"aquinas.law-rule-measure","ST I-II q.90 a.1","S",0.9,
  "Law is a rule and measure of acts and so belongs to reason.",
  "(forall (l) (if (Law l) (and (ruleAndMeasureOfActs l) (pertainsTo l reason))))")
a(7,W,"aquinas.lawmaking-belongs-to-community","ST I-II q.90 a.3","S",0.9,
  "Making law belongs to the whole people or to the public person who has care of them.",
  "(forall (l c) (if (and (Law l) (governs l c)) (or (madeBy l c) (exists (m) (and (publicPerson m) (hasCareOf m c) (madeBy l m))))))")
a(7,W,"aquinas.eternal-law","ST I-II q.91 a.1; q.93 a.1","S",0.95,
  "Eternal law is the type of divine wisdom governing every act and movement in the universe.",
  "(and (Law eternalLaw) (forall (x) (if (Creature x) (governs eternalLaw x))) (= eternalLaw (rationOfGovernmentIn God)))")
a(7,W,"aquinas.natural-law-participation","ST I-II q.91 a.2","S",0.95,
  "Natural law is the rational creature's participation in the eternal law.",
  "(= naturalLaw (participationIn rationalCreature eternalLaw))")
a(7,W,"aquinas.human-law-from-natural","ST I-II q.91 a.3","S",0.9,
  "Human law consists of particular determinations reason draws from the precepts of natural law.",
  "(forall (h) (if (HumanLaw h) (exists (p) (and (precept p naturalLaw) (derivedBy h p reason)))))")
a(7,W,"aquinas.divine-law-needed","ST I-II q.91 a.4-5","S",0.9,
  "Divine law (Old and New) is needed because man is ordered to a supernatural end, human judgment is uncertain, interior acts escape human law, and human law cannot punish every evil.",
  "(and (Law divineLaw) (= divineLaw (unionOf oldLaw newLaw)) (forall (a) (if (InteriorAct a) (not (judges humanLaw a)))))")
a(7,W,"aquinas.all-law-from-eternal","ST I-II q.93 a.3 and ad 2","S",0.9,
  "Every law derives from eternal law insofar as it shares in right reason; a law at odds with reason is not law but violence.",
  "(forall (l) (if (Law l) (derivesFrom l eternalLaw))) (forall (l) (if (and (Enactment l) (contrary l rightReason)) (and (not (Law l)) (Violence l))))")
a(7,W,"aquinas.first-precept","ST I-II q.94 a.2","S",0.95,
  "The first precept of natural law: good is to be done and pursued, and evil avoided.",
  "(forall (x) (if (RationalAgent x) (and (burden x God (that (pursue x good))) (embargo x God (that (do x evil))))))")
a(7,W,"aquinas.order-of-inclinations","ST I-II q.94 a.2","S",0.9,
  "Precepts follow natural inclinations in order: self-preservation; procreation and education of offspring; knowing truth about God and living in society.",
  "(and (precept (that (preserveBeing self)) naturalLaw) (precept (that (educate parent offspring)) naturalLaw) (precept (that (liveInSociety self)) naturalLaw) (precept (that (knowTruthAbout self God)) naturalLaw))")
a(7,W,"aquinas.deposit-exception","ST I-II q.94 a.4","S",0.9,
  "Natural law is the same for all in its first principles, but particular conclusions can fail: deposits should be returned, yet not to one who would use them against the country.",
  "(forall (d x) (if (and (Deposit d x) (not (wouldMisuse x d))) (burden holder x (that (return d x))))) (exists (d x) (and (Deposit d x) (wouldMisuse x d) (not (burden holder x (that (return d x))))))")
a(7,W,"aquinas.change-by-addition","ST I-II q.94 a.5","S",0.85,
  "Natural law can change by addition but not by subtraction as to its first principles.",
  "(forall (p) (if (firstPrinciple p naturalLaw) (not (abrogable p))))")
a(7,W,"aquinas.not-blotted-out","ST I-II q.94 a.6","S",0.85,
  "The general principles of natural law cannot be blotted out of the heart; secondary precepts can be, through custom or passion.",
  "(forall (x p) (if (and (Human x) (firstPrinciple p naturalLaw)) (knows x p)))")
a(7,W,"aquinas.conclusion-and-determination","ST I-II q.95 a.2","S",0.95,
  "Human law derives from natural law in two ways: as a conclusion (do not kill, from do harm to no one) and as a determination (the particular penalty). A human law at odds with natural law is a perversion of law.",
  "(forall (h) (if (HumanLaw h) (or (conclusionFrom h naturalLaw) (determinationOf h naturalLaw)))) (forall (h) (if (and (HumanLaw h) (contrary h naturalLaw)) (perversionOfLaw h)))")
a(7,W,"aquinas.ius-gentium-by-conclusion","ST I-II q.95 a.4","L",0.8,
  "The law of nations holds what derives from natural law as conclusions; civil law holds what derives as determinations.",
  "(forall (h) (if (conclusionFrom h naturalLaw) (partOf h iusGentium))) (forall (h) (if (determinationOf h naturalLaw) (partOf h iusCivile)))")
a(7,W,"aquinas.not-all-vices","ST I-II q.96 a.2","S",0.85,
  "Human law does not forbid every vice, only the graver ones that harm others and without which society cannot be kept.",
  "(forall (v) (if (and (Vice v) (not (harmsOthers v))) (not (forbids humanLaw v))))")
a(7,W,"aquinas.unjust-law-binding","ST I-II q.96 a.4","S",0.9,
  "Unjust laws do not bind in conscience, except to avoid scandal; laws against the divine good must never be obeyed.",
  "(forall (l x) (if (UnjustLaw l) (not (bindsInConscience l x)))) (forall (l x) (if (contrary l divineLaw) (embargo x God (that (obey x l)))))")
a(7,W,"aquinas.letter-and-necessity","ST I-II q.96 a.6","S",0.9,
  "Where keeping the letter of a law would harm the common good in sudden danger, one may act outside the words, as in opening a besieged city's gate; otherwise the ruler interprets.",
  "(forall (l x a) (if (and (Law l) (literalCompliance a l) (harms a commonGood) (suddenDanger a)) (permit x community (that (departFrom x (letterOf l))))))")
a(7,W,"aquinas.custom-force-of-law","ST I-II q.97 a.3","S",0.9,
  "Custom has the force of law, can abolish law, and interprets law.",
  "(forall (c) (if (Custom c) (and (hasForceOfLaw c) (canAbrogate c humanLaw) (interprets c humanLaw))))")
a(7,W,"aquinas.dispensation","ST I-II q.97 a.4","S",0.85,
  "The ruler may dispense from human law in a particular case where the law fails, for the common good.",
  "(forall (r l x) (if (and (Ruler r) (HumanLaw l) (failsInCase l x)) (power r x (that (dispense r x l)))))")
a(7,W,"aquinas.old-law-precepts","ST I-II q.99 a.4; q.100 a.1","S",0.9,
  "The Old Law holds moral, ceremonial and judicial precepts; the moral ones belong to natural law.",
  "(forall (p) (if (precept p oldLaw) (or (Moral p) (Ceremonial p) (Judicial p)))) (forall (p) (if (and (precept p oldLaw) (Moral p)) (precept p naturalLaw)))")
a(7,W,"aquinas.judicial-precepts-ceased","ST I-II q.104 a.1, a.3","S",0.85,
  "Judicial precepts determined justice among men under the Old Law; they ceased to bind by that law at Christ, though a ruler may enact them anew.",
  "(forall (p) (if (and (precept p oldLaw) (Judicial p)) (and (not (bindsAfter p advent)) (canReenact humanLaw p))))")
a(7,W,"aquinas.new-law-grace","ST I-II q.106 a.1","S",0.9,
  "The New Law is chiefly the grace of the Holy Spirit, written in the heart.",
  "(= (principalPartOf newLaw) (graceOf HolySpirit))")
a(7,W,"aquinas.epikeia-virtue","ST II-II q.120 a.1-2","S",0.9,
  "Epikeia is a virtue, a part of justice, that sets aside the letter of a law to follow justice and the common good where the letter fails.",
  "(and (Virtue epikeia) (partOf epikeia justice) (forall (l x) (if (and (Law l) (failsInCase l x)) (directs epikeia (that (follow (intentOf l)))))))",
  "II-II q.120 lies outside the seed volume (I-II qq. 90-114); recalled, not seeded.")

W = "hooker-ecclesiastical-polity"
a(7,W,"hooker.god-works-by-law","Laws I.2.2","L",0.9,
  "God works by law: the being of God is a kind of law to his working.",
  "(forall (a) (if (actOf a God) (conformsTo a (lawOfBeing God))))")
a(7,W,"hooker.first-and-second-eternal","Laws I.3.1","S",0.9,
  "The first law eternal is what God set for himself; the second law eternal is what he set for his creatures, divided into nature's law, celestial law, the law of reason, divine law and human law.",
  "(and (Law firstEternalLaw) (Law secondEternalLaw) (partOf natureLaw secondEternalLaw) (partOf celestialLaw secondEternalLaw) (partOf lawOfReason secondEternalLaw) (partOf divineLaw secondEternalLaw) (partOf humanLaw secondEternalLaw))")
a(7,W,"hooker.law-of-reason-general-voice","Laws I.8.3","L",0.85,
  "The law of reason is found by reason; the general and perpetual voice of men is as the sentence of God himself.",
  "(forall (p) (if (generalAndPerpetualAssent p) (evidenceFor p lawOfReason)))")
a(7,W,"hooker.consent-makes-law","Laws I.10.8","L",0.85,
  "Lawful power to make laws for whole political societies belongs to those societies; laws they are not which public approbation has not made so.",
  "(forall (l s) (if (and (HumanLaw l) (governs l s) (not (approvedBy l s))) (not (Law l))))")
a(7,W,"hooker.law-of-nations","Laws I.10.12-13","U",0.75,
  "Beside the laws of each society there is a law of nations, between political bodies, partly primary (from nature) and partly secondary (from agreement).",
  "(and (Law lawOfNations) (forall (s t) (if (and (PoliticalBody s) (PoliticalBody t)) (governsBetween lawOfNations s t))))",
  "Chapter and section within I.10 recalled loosely.")
a(7,W,"hooker.seat-bosom-of-god","Laws I.16.8","S",0.9,
  "Law's seat is the bosom of God, her voice the harmony of the world; all things in heaven and earth do her homage.",
  "(forall (x) (if (Creature x) (subjectTo x law)))")

W = "augustine-civitate-dei"
a(7,W,"augustine.unjust-law-not-law","De Lib. Arb. I.5.11","L",0.9,
  "A law that is not just does not seem to be a law.",
  "(forall (l) (if (and (Enactment l) (not (Just l))) (not (Law l))))")
a(7,W,"augustine.eternal-law-defined","De Lib. Arb. I.6.15","L",0.9,
  "Eternal law is that by which it is just that all things be most perfectly ordered.",
  "(forall (x) (if (Thing x) (ordersJustly eternalLaw x)))")
a(7,W,"augustine.temporal-law-changeable","De Lib. Arb. I.6.14-15","L",0.85,
  "Temporal law can justly be changed with the times, and whatever is just in it derives from the eternal law.",
  "(forall (l) (if (TemporalLaw l) (and (justlyChangeable l) (derivesJusticeFrom l eternalLaw))))")
a(7,W,"augustine.peace-tranquility-of-order","Civ. Dei XIX.13","S",0.95,
  "Peace is the tranquility of order; order is the disposition of equal and unequal things, giving each its place.",
  "(= peace (tranquilityOf order))")
a(7,W,"augustine.no-justice-no-commonwealth","Civ. Dei XIX.21","S",0.9,
  "On Scipio's definition (from Cicero) there is no commonwealth where there is no true justice.",
  "(forall (s) (if (not (hasTrueJustice s)) (not (Commonwealth s))))")
a(7,W,"augustine.people-by-common-love","Civ. Dei XIX.24","S",0.9,
  "A people is a multitude of rational beings united by agreement on the things they love.",
  "(forall (p) (iff (People p) (exists (o) (and (MultitudeOfRational p) (agreeInLoving p o)))))")
a(7,W,"augustine.no-natural-dominion","Civ. Dei XIX.15","L",0.85,
  "God did not make rational man lord over rational man by nature; servitude came from sin.",
  "(forall (x y) (if (and (Human x) (Human y)) (not (naturalDominion x y))))")
a(7,W,"augustine.kingdoms-robberies","Civ. Dei IV.4","S",0.95,
  "Justice removed, what are kingdoms but great robberies?",
  "(forall (k) (if (and (Kingdom k) (not (hasJustice k))) (Robbery k)))",
  "Book IV, outside the seed's emphasis on Book XIX but within the same component.")

W = "talmud-nezikin-and-mosaic-law"
a(7,W,"torah.decalogue-second-table","Ex. 20:13-17","S",0.95,
  "Do not murder, commit adultery, steal, bear false witness, or covet.",
  "(forall (x y) (and (embargo x God (that (murder x y))) (embargo x God (that (steal x y))) (embargo x God (that (falseWitness x y)))))")
a(7,W,"torah.talion","Ex. 21:23-25","S",0.95,
  "Life for life, eye for eye, tooth for tooth.",
  "(forall (x y h) (if (injures x y h) (liability x community (that (sufferLike x h)))))")
a(7,W,"talmud.talion-as-money","BK 83b-84a","L",0.85,
  "The Talmud reads eye for eye as monetary compensation, not mutilation.",
  "(forall (x y h) (if (injures x y h) (burden x y (that (pay x y (valueOf h))))))")
a(7,W,"torah.goring-ox","Ex. 21:28-29","S",0.95,
  "An owner whose ox was known to gore and was not kept in is liable; otherwise the ox is stoned and the owner is quit.",
  "(forall (o x y) (if (and (owns o x) (gores x y) (forewarned o x) (not (guarded o x))) (liability o y (that (compensate o y)))))")
a(7,W,"mishnah.four-primary-damages","M. BK 1:1","S",0.9,
  "There are four primary causes of damage: the ox, the pit, the grazing beast (maveh), and fire.",
  "(forall (d) (if (PrimaryDamageCause d) (or (= d ox) (= d pit) (= d maveh) (= d fire))))")
a(7,W,"torah.theft-multiple-restitution","Ex. 22:1 (21:37 Heb.)","S",0.9,
  "A thief who slaughters or sells a stolen ox restores five oxen; a sheep, four sheep.",
  "(forall (x y o) (if (and (steals x y o) (Ox o) (sellsOrSlaughters x o)) (burden x y (that (restore x y (times 5 o))))))")
a(7,W,"torah.fire-and-grazing","Ex. 22:5-6 (22:4-5 Heb.)","S",0.9,
  "One whose beast grazes another's field, or whose fire spreads to another's stacks, makes restitution.",
  "(forall (x y d) (if (and (causes x d) (or (grazingDamage d) (spreadingFire d)) (sufferedBy d y)) (burden x y (that (restitute x y d)))))")
a(7,W,"torah.bailment","Ex. 22:7-15 (22:6-14 Heb.)","S",0.9,
  "A bailee who keeps goods for another is liable or excused by oath according to the kind of keeping; a borrower bears loss when the owner is absent.",
  "(forall (b o g) (if (and (bailee b o g) (borrower b o g) (not (present o))) (liability b o (that (payLoss b o g)))))")
a(7,W,"mishnah.four-guardians","M. Shevuot 8:1; M. BM 7:8","L",0.85,
  "There are four kinds of bailee: the unpaid keeper, the borrower, the paid keeper and the renter, each with its own liability.",
  "(forall (b) (if (Bailee b) (or (UnpaidKeeper b) (Borrower b) (PaidKeeper b) (Renter b))))")
a(7,W,"torah.just-judgment","Lev. 19:15; Deut. 16:18-20","S",0.95,
  "Judge in righteousness without favouring the poor or honouring the mighty; take no bribe; justice, justice you shall pursue.",
  "(forall (j x) (if (Judge j) (and (embargo j God (that (respectPersons j x))) (embargo j God (that (takeBribe j))) (burden j God (that (pursue j justice))))))")
a(7,W,"torah.landmark","Deut. 19:14","S",0.95,
  "Do not remove your neighbour's landmark.",
  "(forall (x y m) (if (landmarkOf m y) (embargo x y (that (remove x m)))))")
a(7,W,"torah.wages-same-day","Lev. 19:13; Deut. 24:14-15","S",0.95,
  "Pay the hired labourer his wage the same day; do not hold it overnight.",
  "(forall (e w) (if (hires e w) (burden e w (that (paySameDay e w)))))")
a(7,W,"torah.just-weights","Lev. 19:35-36; Deut. 25:13-16","S",0.95,
  "Keep just weights and measures.",
  "(forall (x y) (burden x y (that (useJustMeasures x))))")
a(7,W,"torah.land-is-mine","Lev. 25:10, 23","S",0.9,
  "Land shall not be sold in perpetuity, for the land is the Lord's; it returns at the jubilee.",
  "(forall (l x) (if (and (Land l) (sells x l)) (not (perpetualTitle (buyerOf x l) l))))")
a(7,W,"torah.king-under-law","Deut. 17:18-20","S",0.9,
  "The king writes a copy of the law, reads it all his days, and does not lift himself above his brethren.",
  "(forall (k) (if (King k) (and (subjectTo k divineLaw) (burden k God (that (readLaw k))))))")
a(7,W,"mishnah.onaah","M. BM 4:3","L",0.8,
  "Overreaching (ona'ah) of a sixth or more in a sale gives the wronged party a remedy.",
  "(forall (s b x) (if (and (sale s x) (overchargeRatio s (atLeast 1/6))) (claim (wronged s) (other s) (that (remedy s)))))")
a(7,W,"talmud.beyond-the-line","BT BM 30b","L",0.8,
  "Jerusalem was destroyed because its judges ruled by the strict letter of Torah law and did not go beyond the line of the law (lifnim mishurat hadin).",
  "(forall (j) (if (Judge j) (directs divineLaw (that (actBeyondStrictLaw j)))))")
a(7,W,"talmud.law-of-kingdom","BT BB 54b; Ned. 28a; BK 113a","L",0.8,
  "The law of the kingdom is law (dina d'malkhuta dina).",
  "(forall (l) (if (and (LawOfKingdom l) (legitimate l)) (binding l)))")

# ---------------- TIER 6: natural law and synderesis ----------------
W = "aristotle-ethics-rhetoric"
a(6,W,"aristotle.epieikeia-corrects-law","Nic. Eth. V.10, 1137b11-27","S",0.95,
  "Equity is just, and better than one kind of justice: it corrects legal justice where the law errs by being universal, saying what the legislator would have said had he been present.",
  "(forall (l x) (if (and (Law l) (errsByUniversality l x)) (corrects epieikeia l x))) (forall (l x) (if (corrects epieikeia l x) (decidesAs epieikeia x (that (wouldHaveSaid (legislatorOf l) x)))))")
a(6,W,"aristotle.lesbian-rule","Nic. Eth. V.10, 1137b29-32","S",0.9,
  "Where a thing is indefinite the rule is indefinite too, like the leaden rule of Lesbian builders that bends to the stone; so a decree fits the facts.",
  "(forall (x) (if (indefinite x) (fitsTo decree x)))")
a(6,W,"aristotle.equitable-man","Nic. Eth. V.10, 1137b34-1138a3","S",0.9,
  "The equitable man is not a stickler for his rights in a bad sense but takes less, though the law is on his side.",
  "(forall (x y p) (if (and (Equitable x) (claim x y p)) (permit x y (that (waive x p)))))")
a(6,W,"aristotle.natural-and-legal-justice","Nic. Eth. V.7, 1134b18-24","S",0.95,
  "Political justice is part natural, with the same force everywhere, and part legal, indifferent until laid down.",
  "(forall (j) (if (PoliticalJustice j) (or (NaturalJustice j) (LegalJustice j)))) (forall (j) (if (NaturalJustice j) (sameForceEverywhere j)))")
a(6,W,"aristotle.distributive","Nic. Eth. V.3, 1131a10-b24","S",0.95,
  "Distributive justice divides common goods by geometrical proportion according to merit.",
  "(forall (d) (if (Distribution d) (iff (Just d) (geometricalProportion d merit))))")
a(6,W,"aristotle.corrective","Nic. Eth. V.4, 1131b25-1132b20","S",0.95,
  "Corrective justice restores arithmetical equality in transactions; the judge takes away the gain and makes good the loss.",
  "(forall (x y g) (if (and (transaction x y) (gainAtExpenseOf x y g)) (burden x y (that (restore x y g)))))")
a(6,W,"aristotle.reciprocity-money","Nic. Eth. V.5, 1132b21-1133b28","L",0.85,
  "Exchange holds the city together by proportionate reciprocity; money is the common measure.",
  "(= measureOfExchange money)")
a(6,W,"aristotle.common-law-by-nature","Rhet. I.13, 1373b1-18","S",0.95,
  "Law is particular or common; common law is according to nature, binding on all even without association or covenant, as Antigone pleads.",
  "(forall (l) (if (CommonLaw l) (and (accordingToNature l) (forall (x) (binds l x)))))")
a(6,W,"aristotle.equity-intention","Rhet. I.13, 1374a26-b23","S",0.95,
  "Equity looks not to the law but to the legislator, not to the letter but to the intention, not to the act but to the purpose; it prefers arbitration, for the arbitrator looks to equity and the judge to law.",
  "(forall (l x) (if (decidesInEquity x l) (follows x (intentOf l)))) (forall (a j) (if (and (Arbitrator a) (Judge j)) (and (looksTo a equity) (looksTo j law))))")

W = "cicero-de-legibus-de-officiis"
a(6,W,"cicero.law-highest-reason","De Leg. I.6.18-19","S",0.95,
  "Law is the highest reason, implanted in nature, commanding what ought to be done and forbidding the opposite.",
  "(= law (highestReasonIn nature)) (forall (x p) (if (ought x p) (burden x nature p)))")
a(6,W,"cicero.decrees-not-justice","De Leg. I.15.42-16.44","L",0.9,
  "Not everything in the decrees and laws of peoples is just; if justice were made by decree, robbery and adultery could be made just by vote.",
  "(not (forall (d) (if (PopularDecree d) (Just d))))")
a(6,W,"cicero.law-eternal-not-made","De Leg. II.4.8-10","L",0.9,
  "Law was not thought up by men nor is it any decree of peoples, but something eternal ruling the world by wisdom.",
  "(not (exists (m) (and (Human m) (madeBy trueLaw m))))")
a(6,W,"cicero.pernicious-decrees","De Leg. II.5.11-13","L",0.85,
  "Pernicious decrees no more deserve the name of law than a robber band's agreements.",
  "(forall (d) (if (and (Decree d) (Pernicious d)) (not (Law d))))")
a(6,W,"cicero.magistrate-speaking-law","De Leg. III.1.2","S",0.9,
  "The magistrate is a speaking law, and law a silent magistrate.",
  "(forall (m) (if (Magistrate m) (speaksFor m law)))")
a(6,W,"cicero.salus-populi","De Leg. III.3.8","S",0.95,
  "Let the safety of the people be the supreme law.",
  "(= supremeLaw (that (safe people)))")
a(6,W,"cicero.justice-first-office","De Off. I.7.20-23","S",0.95,
  "Justice first forbids harming anyone unless provoked by wrong, and uses common things as common and private as private; its foundation is good faith.",
  "(forall (x y) (if (not (wrongedBy x y)) (embargo x y (that (harm x y))))) (= (foundationOf justice) fides)")
a(6,W,"cicero.summum-ius","De Off. I.10.33","S",0.95,
  "The highest right is the highest wrong (summum ius summa iniuria): clever and malicious reading of the law.",
  "(forall (x l) (if (exploitsLetter x l) (Injustice (actOf x))))")
a(6,W,"cicero.promise-deposit-change","De Off. I.10.31-32; III.25.95","L",0.85,
  "Duties change with circumstances: promises harmful to the one they are made to need not be kept, and a sword deposited is not returned to a man gone mad.",
  "(forall (x y d) (if (and (Deposit d y) (insane y) (Weapon d)) (not (burden x y (that (return d y))))))",
  "Which of I.10 or III.25 holds the madman's sword is not settled in memory; both cited.")
a(6,W,"cicero.no-gain-from-another","De Off. III.5.21-23","S",0.9,
  "To take from another or profit by his loss is more against nature than death or pain; the law of nature forbids it.",
  "(forall (x y g) (if (gainAtExpenseOf x y g) (embargo x y (that (take x g)))))")
a(6,W,"cicero.seller-disclosure","De Off. III.12.50-17.72","L",0.85,
  "A seller must not conceal defects he knows of; good faith (ex fide bona) governs sales, as Scaevola held.",
  "(forall (s b d) (if (and (sells s b) (knowsDefect s d)) (burden s b (that (disclose s d)))))")

W = "st-german-doctor-student"
a(6,W,"stgerman.six-grounds","Doctor and Student, Dial. I cc.5-11","S",0.9,
  "The law of England rests on six grounds: the law of reason, the law of God, general customs, maxims, particular customs, and statutes.",
  "(forall (g) (if (groundOf g lawOfEngland) (or (= g lawOfReason) (= g lawOfGod) (= g generalCustom) (= g maxims) (= g particularCustom) (= g statute))))")
a(6,W,"stgerman.reason-primary-secondary","Doctor and Student, Dial. I c.5","L",0.8,
  "The law of reason is primary (do no murder) or secondary (rules that follow once property exists).",
  "(forall (p) (if (precept p lawOfReason) (or (Primary p) (Secondary p))))")
a(6,W,"stgerman.synderesis","Doctor and Student, Dial. I c.13","L",0.85,
  "Synderesis is a natural power of the soul, set in its highest part, moving it to good and away from evil; it cannot err in universals.",
  "(forall (x) (if (Human x) (exists (s) (and (synderesisOf s x) (inclinesTo s good) (forall (p) (if (UniversalPrinciple p) (not (errsOn s p))))))))")
a(6,W,"stgerman.conscience-applies","Doctor and Student, Dial. I c.15","L",0.8,
  "Conscience applies the knowledge of synderesis and reason to a particular act.",
  "(forall (x a) (if (judgesAct (conscienceOf x) a) (applies (conscienceOf x) (synderesisOf x) a)))")
a(6,W,"stgerman.equity-defined","Doctor and Student, Dial. I c.16","S",0.9,
  "Equity is a righteousness that considers all the particular circumstances of the deed, tempered with the sweetness of mercy; it follows the intent of the law where general words fail.",
  "(forall (l x) (if (and (Law l) (failsInCase l x)) (decidesAs equity x (that (follow (intentOf l))))))")
a(6,W,"stgerman.subpoena-for-conscience","Doctor and Student, Dial. I c.17-18; Dial. II","U",0.75,
  "Where the common law gives no remedy but conscience requires one, as with uses, the subpoena in Chancery lies.",
  "(forall (x y p) (if (and (requiresInConscience p) (not (remedyAtLaw x y p))) (power chancery y (that (subpoena chancery y)))))",
  "Chapter numbers for the subpoena discussion recalled loosely; may sit in Dialogue II.")

W = "suarez-de-legibus"
a(6,W,"suarez.law-defined","De Legibus I.12","L",0.85,
  "Law is a common precept, just and stable, sufficiently promulgated.",
  "(forall (l) (iff (Law l) (and (CommonPrecept l) (Just l) (Stable l) (promulgated l))))")
a(6,W,"suarez.natural-law-preceptive","De Legibus II.6","L",0.85,
  "Natural law is not only indicative of good and evil but preceptive, carrying God's will to bind.",
  "(and (indicates naturalLaw good) (commandedBy naturalLaw God))")
a(6,W,"suarez.no-dispensation","De Legibus II.13-15","L",0.8,
  "Natural law is immutable in itself; not even God dispenses from it, though its matter can change.",
  "(forall (p) (if (precept p naturalLaw) (not (dispensable p))))")
a(6,W,"suarez.ius-gentium-human","De Legibus II.17-20; II.19.9","L",0.85,
  "The law of nations is human and positive, made by the custom of all or nearly all nations; mankind, though divided into peoples, keeps a certain moral unity.",
  "(and (HumanLaw iusGentium) (PositiveLaw iusGentium) (madeBy iusGentium (customOf nations)))")
a(6,W,"suarez.power-in-community","De Legibus III.2-4","L",0.85,
  "Civil power to legislate resides first in the community and is transferred by it to the prince.",
  "(forall (p) (if (Prince p) (exists (c) (and (Community c) (transfers c p legislativePower)))))")
a(6,W,"suarez.epikeia-natural-law","De Legibus II.16","U",0.7,
  "Epikeia does not apply to natural law itself, only to the interpretation of its words or of human laws that state it.",
  "(not (appliesTo epikeia naturalLaw))",
  "Recalled position; the chapter and the exact scope are uncertain.")

W = "pufendorf-law-nature-nations"
a(6,W,"pufendorf.law-defined","De Jure Naturae I.6.4","L",0.8,
  "Law is a decree by which a superior obliges a subject to conform his actions to its command.",
  "(forall (l) (iff (Law l) (exists (s u) (and (Superior s u) (obliges l s u)))))")
a(6,W,"pufendorf.sociality","De Jure Naturae II.3.15","L",0.85,
  "The fundamental law of nature: each must cultivate and preserve sociability toward others.",
  "(forall (x y) (if (and (Human x) (Human y)) (burden x y (that (cultivateSociality x)))))")
a(6,W,"pufendorf.no-harm-reparation","De Jure Naturae III.1","L",0.85,
  "No one is to harm another, and whoever causes harm must repair it.",
  "(forall (x y d) (if (and (causes x d) (sufferedBy d y)) (burden x y (that (repair x d)))))")
a(6,W,"pufendorf.pacts-kept","De Jure Naturae III.4","L",0.85,
  "Every man must keep his word and perform his agreements.",
  "(forall (x y p) (if (promises x y p) (burden x y p)))")
a(6,W,"pufendorf.mistake","De Jure Naturae III.6","U",0.7,
  "A mistake about the substance of what is agreed, or about a condition that moved the party, vitiates consent.",
  "(forall (x c) (if (and (contracts x c) (mistakeAsToSubstance x c)) (not (bindingOn c x))))",
  "Chapter III.6 recalled; Pufendorf's exact line on motive versus substance is not certain.")
a(6,W,"pufendorf.restitution","De Jure Naturae IV.13","U",0.7,
  "Whoever holds another's thing must restore it, and one enriched from another's thing without title must restore the gain.",
  "(forall (x y g) (if (and (holdsThingOf x y g) (not (title x g))) (burden x y (that (restore x y g)))))",
  "Book and chapter for restitution recalled loosely.")

W = "domat-civil-law"
a(6,W,"domat.two-first-laws","Traite des Lois cc.1-4","L",0.85,
  "The two first laws are love of God and love of neighbour; all other laws flow from them.",
  "(forall (l) (if (Law l) (derivesFrom l (unionOf loveOfGod loveOfNeighbour))))")
a(6,W,"domat.immutable-and-arbitrary","Traite des Lois c.11","L",0.85,
  "Laws are either immutable (natural, the same everywhere) or arbitrary (made by legislators and changeable).",
  "(forall (l) (if (Law l) (or (Immutable l) (Arbitrary l))))")
a(6,W,"domat.payment-not-due","Lois civiles Pt I, Liv. II, Tit. VII","L",0.85,
  "One who receives what is not due to him must restore it.",
  "(forall (x y g) (if (and (receivesFrom x y g) (not (due g x))) (burden x y (that (restore x y g)))))")
a(6,W,"domat.fault-damages","Lois civiles Pt I, Liv. II, Tit. VIII","L",0.85,
  "Every loss caused by another's imprudence, fault or ignorance of what he should know must be repaired by him; the source of Code civil art. 1382.",
  "(forall (x y d) (if (and (causes x d) (fault x d) (sufferedBy d y)) (burden x y (that (repair x d)))))")
a(6,W,"domat.negotiorum-gestio","Lois civiles Pt I, Liv. II, Tit. IV","U",0.75,
  "One who manages another's affairs without his knowledge must account for them and is reimbursed what he usefully spent.",
  "(forall (g o) (if (managesUnbidden g o) (and (burden g o (that (account g o))) (claim g o (that (reimburse o g))))))",
  "Title number recalled loosely.")

W = "finch-law-discourse"
a(6,W,"finch.positive-against-reason-void","Law, or a Discourse thereof, Bk I cc.3-6","U",0.7,
  "Positive laws contrary to the law of nature and reason are no laws; English rules descend deductively from reason.",
  "(forall (l) (if (and (PositiveLaw l) (contrary l lawOfReason)) (not (Law l))))",
  "First-list seed, absent from the revised list; chapter numbers uncertain.")

W = "code-of-hammurabi"
a(6,W,"hammurabi.prologue-justice","CH Prologue","S",0.9,
  "Hammurabi was called to make justice appear in the land, destroy the wicked, and keep the strong from oppressing the weak.",
  "(forall (s w) (if (and (Strong s) (Weak w)) (embargo s king (that (oppress s w)))))")
a(6,W,"hammurabi.false-accusation","CH §1","S",0.9,
  "One who accuses another of murder and cannot prove it is put to death.",
  "(forall (x y) (if (and (accusesOfMurder x y) (not (proves x))) (liability x community (that (executed x)))))")
a(6,W,"hammurabi.dike-negligence","CH §§53-54","L",0.8,
  "One who neglects his dike so that it breaks and floods the fields pays for the grain destroyed.",
  "(forall (x d y) (if (and (neglects x d) (floods d y)) (burden x y (that (replaceGrain x y)))))")
a(6,W,"hammurabi.debt-service-limit","CH §117","L",0.8,
  "A person sold or bound for debt serves three years and is freed in the fourth.",
  "(forall (x c) (if (boundForDebt x c) (claim x c (that (freedAfter x 3)))))")
a(6,W,"hammurabi.talion","CH §§196-197","S",0.9,
  "If a man destroys the eye or breaks the bone of an equal, his eye is destroyed or his bone broken.",
  "(forall (x y h) (if (and (Equal x y) (injures x y h)) (liability x community (that (sufferLike x h)))))")
a(6,W,"hammurabi.builder","CH §§229-230","S",0.9,
  "A builder whose house collapses and kills its owner is put to death.",
  "(forall (b o h) (if (and (builds b h) (owns o h) (collapsesKilling h o)) (liability b community (that (executed b)))))")
a(6,W,"hammurabi.epilogue-stele","CH Epilogue","L",0.8,
  "The wronged man is to come before the stele, read the words, and have his case made clear.",
  "(forall (x) (if (Wronged x) (permit x king (that (consult x stele)))))")

W = "laws-of-manu"
a(6,W,"manu.sources-of-dharma","Manu II.6, II.12","S",0.85,
  "The sources of dharma are the Veda, the tradition, the conduct of the virtuous, and one's own satisfaction.",
  "(forall (s) (if (sourceOf s dharma) (or (= s veda) (= s smriti) (= s conductOfVirtuous) (= s selfSatisfaction))))")
a(6,W,"manu.danda-governs","Manu VII.18","L",0.8,
  "Punishment alone governs and protects all created beings.",
  "(governs danda people)")
a(6,W,"manu.eighteen-titles","Manu VIII.4-7","S",0.85,
  "Litigation falls under eighteen titles, beginning with non-payment of debts and deposits.",
  "(= (cardinality titlesOfLaw) 18)")
a(6,W,"manu.justice-protects","Manu VIII.15","S",0.85,
  "Justice, violated, destroys; justice, preserved, preserves.",
  "(forall (s) (if (violates s justice) (destroyedBy s justice)))")

W = "twelve-tables"
a(6,W,"xii.summons","XII Tab. I.1","S",0.9,
  "If he summons to court, let him go.",
  "(forall (x y) (if (summons x y) (burden y x (that (appear y)))))",
  None)
a(6,W,"xii.talio","XII Tab. VIII.2 (Crawford I.13)","S",0.9,
  "If one breaks a limb and does not settle, let there be retaliation.",
  "(forall (x y h) (if (and (breaksLimb x y h) (not (settles x y))) (liability x y (that (sufferLike x h)))))",
  "Table numbering differs between editions; reconstruction, not a surviving text.")
a(6,W,"xii.uti-lingua","XII Tab. VI.1","L",0.85,
  "When one makes a nexum or mancipium, as the tongue has pronounced, so let it be law.",
  "(forall (x p) (if (formallyDeclares x p) (binding p)))")
a(6,W,"xii.privilegia","XII Tab. IX.1-2","L",0.8,
  "Laws are not to be passed against individuals (privilegia ne inroganto).",
  "(forall (l x) (if (and (Law l) (targetsIndividual l x)) (not (valid l))))")
a(6,W,"xii.last-word-law","XII Tab. XII.5 (Livy VII.17.12)","L",0.85,
  "Whatever the people last ordained is law (lex posterior).",
  "(forall (l m) (if (and (popularLaw l) (popularLaw m) (later l m) (conflicts l m)) (overrides l m)))")
