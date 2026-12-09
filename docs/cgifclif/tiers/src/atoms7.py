from atoms6 import A, a, fix
# ---------------- History pass, part 2 (2026-12-08) ----------------
# Sources added at the user's request: Bacon's Chancery ordinances (seed 44), Coke's Reports
# (seed 45), Francis' Maxims of Equity (seed 46), and the North Carolina reception acts as
# printed in Scott's Revisal (tennessee-statute-codes). "checked" means the passage was read
# this session; provenance stays recall, so scans still revise.

# --- Tier 2: Bacon's ordinances (text read in the 1642 printing) ---
W = "bacon-chancery-ordinances"
a(2,W,"bacon.demurrer-plea","Bacon's Ordinances (1618), Ord. 58; also 57, 60 (checked, 1642 printing)","S",0.9,
  "A demurrer goes to matter defective in the bill itself; a plea sets up foreign matter, such as a former dismissal, outlawry or another suit, to discharge or stay the suit. Demurrers and pleas that would end the suit are heard first.",
  "(forall (d b) (if (demursTo d b) (objectsTo d (defectOnFaceOf b)))) (forall (p b) (if (pleadsTo p b) (exists (f) (and (foreignTo f b) (if (true f) (barred b))))))")
a(2,W,"bacon.answer-admitted","Bacon's Ordinances (1618), Ord. 64 (checked, 1642 printing)","S",0.9,
  "If a hearing is prayed on bill and answer, the answer is admitted true in all points and a decree follows on it.",
  "(forall (x b) (if (heardOnBillAndAnswer x b) (admits x (factsOf (answerTo b)))))")
a(2,W,"bacon.contempt-process","Bacon's Ordinances (1618), Ord. 9, 77 (checked, 1642 printing)","S",0.9,
  "Disobedience to a decree is pursued by process of contempt to a commission of rebellion and the serjeant at arms, then injunction and a commission to give possession; contempt by force or scandal is punished by commitment at once.",
  "(forall (d x) (if (failsToPerformDecree d x) (and (power court d (that (contemptProcess court d))) (power court d (that (commitUntilPerformed court d x))))))")
a(2,W,"bacon.sequestration","Bacon's Ordinances (1618), Ord. 27, 29, 30 (checked, 1642 printing)","S",0.9,
  "Where a defendant sits out all process of contempt and cannot be found, the land in question is sequestered; sequestration reaches only the lands, leases or goods in question, or land charged by the decree.",
  "(forall (d x) (if (and (failsToPerformDecree d x) (cannotBeFound d)) (power court d (that (sequester court (landInQuestion x))))))",
  "Narrower than the Tennessee Code of 1858 § 4487, which reaches the delinquent's estate generally; both are kept.")
a(2,W,"bacon.contemnor-not-heard","Bacon's Ordinances (1618), Ord. 78 (checked, 1642 printing)","S",0.9,
  "One in contempt, above all under a proclamation of rebellion, is not heard in that suit or any other until the contempt is cleared, except by special grace of the court.",
  "(forall (d) (if (inContempt d) (disability d court (that (beHeard d)))))")
a(2,W,"bacon.suits-after-judgment","Bacon's Ordinances (1618), Ord. 33-34 (checked, 1642 printing)","S",0.9,
  "Suits after judgment at law are admitted by the ancient custom of Chancery, but the decree may not void or weaken the judgment; it works on the party's conscience and orders restitution or other acts.",
  "(forall (x j) (if (suitAfterJudgment x j) (and (embargo chancery x (that (voidJudgment chancery j))) (power chancery (partyTo j) (that (correctConscience chancery (partyTo j)))))))")
a(2,W,"bacon.bill-of-review","Bacon's Ordinances (1618), Ord. 1, 3, 5 (Ord. 1 opening checked, 1642 printing)","L",0.85,
  "No bill of review is admitted unless it shows error in law on the face of the decree or new matter arisen since, and the party must first perform the decree and give security.",
  "(forall (b d) (if (and (billOfReview b d) (not (or (errorOfLawOnFace d) (newMatterSince d)))) (not (admitted b))))",
  "Only the opening words of Ord. 1 were read; the new-matter limb and the security rule are recalled.")
a(2,W,"bacon.references-two-masters","Bacon's Ordinances (1618), Ord. 45, 47, 51 (checked, 1642 printing)","S",0.9,
  "No reference is made on a demurrer or a question of jurisdiction; references of weight go to two Masters at the least, not to one.",
  "(forall (r) (if (referenceOfWeight r) (exists (m n) (and (Master m) (Master n) (not (= m n)) (referredTo r m) (referredTo r n)))))")

# --- Tier 3: older roots of the pro confesso rule ---
W = "gilbert-forum-romanum-lex-praetoria"
a(3,W,"gilbert.pro-confesso","Gilbert, Forum Romanum (1758) p. 86 (cited for this in Neale v Hagthrop, 3 Bland 574, Md. Ch.)","L",0.8,
  "A defendant who has appeared and departs in despite of the court has the bill taken pro confesso.",
  "(forall (d b) (if (and (appearedTo d b) (departsInContempt d b)) (power complainant d (that (takenProConfesso b)))))",
  "Taken from a later report's citation; Gilbert's page not read.")
W = "chancery-nominate-reporters"
a(3,W,"case.johnson-v-desmineere","Johnson v Desmineere (1683) 1 Vern. 223 (cited in Neale v Hagthrop, 3 Bland 574 n.)","U",0.7,
  "Where a bill is taken pro confesso, the court may still direct proof of the facts before it decrees.",
  "(forall (b) (if (takenProConfesso b) (power court complainant (that (requireProof court (factsOf b))))))",
  "Holding inferred from a footnote citing the case; the report was not read.")

# --- Tier 1: Coke's Reports ---
W = "coke-reports"
a(1,W,"case.calvins-case","Calvin's Case (1608) 7 Co. Rep. 1a, 17b-18a, 77 ER 377 (checked, Fraser ed. transcription)","S",0.9,
  "When a king conquers a Christian kingdom, its ancient laws remain until he alters them; the laws of an infidel kingdom are abrogated at once.",
  "(forall (k c) (if (and (conquers k c) (ChristianKingdom c)) (forall (l) (if (lawOf l c) (inForceUntil l (alteredBy k l))))))")
a(1,W,"case.calvins-natural-law","Calvin's Case (1608) 7 Co. Rep. 4b, 12b-14b (checked at 4b and 14b, Fraser ed. transcription)","S",0.9,
  "The law of nature is part of the laws of England, was before any judicial or municipal law, and is immutable.",
  "(forall (p) (if (precept p naturalLaw) (and (partOf p lawOfEngland) (immutable p))))")
a(1,W,"case.bonhams-case","Dr Bonham's Case (1610) 8 Co. Rep. 113b, 118a, 77 ER 646","L",0.85,
  "When an act of Parliament is against common right and reason, or repugnant, or impossible to be performed, the common law will control it and adjudge it void.",
  "(forall (s) (if (and (ActOfParliament s) (or (againstCommonRightAndReason s) (repugnant s) (impossible s))) (not (valid s))))",
  "Folio recalled, not read; how far Coke meant to void statutes is disputed.")

# --- Tier 1: North Carolina reception acts (in force in Tennessee, printed in Scott's Revisal) ---
W = "tennessee-statute-codes"
a(1,W,"nc.reception-1778","N.C. Acts 1778 ch. 5 (Potter's Revisal ch. 133) § 2, from 1715 ch. 5 §§ 2-3; printed in Scott's Revisal (1821) vol. 1; now N.C. Gen. Stat. § 4-1 (derivation checked)","S",0.9,
  "All such parts of the common law, and of the English statutes, as were in force and use within the State, not destructive of or repugnant to its freedom and independence and form of government, and not otherwise provided for, abrogated, repealed or obsolete, are in full force.",
  "(forall (l) (if (and (inForceAndUseBefore l northCarolina) (not (repugnantTo l (freedomAndIndependenceOf northCarolina))) (not (abrogated l))) (inForce l northCarolina)))",
  "Wording checked against the present N.C. Gen. Stat. § 4-1; the 1778 text and its Scott's Revisal page were not read.")

# --- Tier 3: Francis' Maxims of Equity ---
W = "francis-maxims-equity"
a(3,W,"francis.do-equity","Francis, Maxims of Equity (1728), Max. I","L",0.85,
  "He that will have equity done to him must do it to the same person.",
  "(forall (x y m) (if (seeksEquity x m) (burden x y (that (doEquity x y)))))",
  "Maxim number recalled; the 1791 and 1823 printings were not read.")
a(3,W,"francis.clean-hands","Francis, Maxims of Equity (1728), Max. II","L",0.85,
  "He that hath committed iniquity shall not have equity.",
  "(forall (x m) (if (and (seeksEquity x m) (uncleanHands x m)) (not (relief x m))))",
  "Maxim number recalled; the 1791 and 1823 printings were not read.")
a(3,W,"francis.equality","Francis, Maxims of Equity (1728), Max. III","L",0.85,
  "Equality is equity.",
  "(forall (x y f) (if (equalStanding x y f) (sharesEqually x y f)))",
  "Maxim number recalled; the 1791 and 1823 printings were not read.")
a(3,W,"francis.substance","Francis, Maxims of Equity (1728), the maxim that equity regards substance","U",0.7,
  "Equity regards not the circumstance but the substance of the act.",
  "(forall (i) (if (Instrument i) (governedBy (effectOf i) (intentOf i))))",
  "Placement among the fourteen maxims not recalled.")
