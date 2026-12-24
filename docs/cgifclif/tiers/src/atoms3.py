from atoms2 import A, a
# ---------------- TIER 3: reified equity / Chancery in personam ----------------
W = "selden-chancery-and-requests"
a(3,W,"selden.no-remedy-at-law","Select Cases in Chancery 1364-1471 (SS vol. 10), passim","L",0.8,
  "Early petitions to the Chancellor plead that the petitioner has no remedy at common law, from poverty, maintenance or the adversary's power, and ask relief for the love of God and in way of charity.",
  "(forall (x y p) (if (and (petitionsChancellor x p) (not (remedyAtLaw x y p))) (power chancellor y (that (relieve chancellor x p)))))")
a(3,W,"selden.requests-poor-mens-court","Select Cases in the Court of Requests (SS vol. 12), introduction","L",0.75,
  "The Court of Requests heard poor men's causes by conscience, before the Masters of Requests.",
  "(forall (c) (if (and (Cause c) (poorPetitioner c)) (decidedBy c conscience)))")
a(3,W,"selden.fair-courts-summary","Select Cases concerning the Law Merchant (SS vols 23, 46, 49)","U",0.7,
  "Fair courts (piepowder) gave summary justice between merchants by the law merchant.",
  "(forall (c) (if (FairCourtCause c) (decidedBy c lexMercatoria)))",
  "General recall of the volumes' subject, not a placed passage.")

W = "english-reports-chancery"
a(3,W,"case.earl-of-oxford","Earl of Oxford's Case (1615) 1 Rep. Ch. 1, 21 ER 485","S",0.9,
  "The Chancery corrects men's consciences for frauds, breaches of trust, wrongs and oppressions, and softens the extremity of the law; the 1616 royal decision let equity prevail over the common law.",
  "(forall (x) (if (and (judgmentAtLaw x) (againstConscience x)) (power chancery (partyTo x) (that (enjoin chancery (enforcementOf x))))))")
a(3,W,"case.penn-v-baltimore","Penn v Lord Baltimore (1750) 1 Ves. Sen. 444, 27 ER 1132","S",0.9,
  "Equity acts in personam: having the defendant before it, Chancery may decree on land outside the realm.",
  "(forall (d r) (if (and (beforeCourt d chancery) (landAbroad r)) (power chancery d (that (decreeAbout chancery d r)))))")
a(3,W,"case.keech-v-sandford","Keech v Sandford (1726) Sel. Cas. t. King 61, 25 ER 223","S",0.9,
  "A trustee who renews a lease for himself holds it on trust for the beneficiary, even if the lessor would not renew to the beneficiary.",
  "(forall (t b l) (if (and (trusteeFor t b) (renewsFor t l t)) (holdsOnTrust t l b)))")
a(3,W,"case.cook-v-fountain","Cook v Fountain (1676) 3 Swans. 585, 36 ER 984","L",0.85,
  "Nottingham classed trusts as express or implied, and held that the conscience Chancery follows is civil and political, not natural.",
  "(forall (t) (if (Trust t) (or (Express t) (Implied t)))) (= chanceryConscience civilConscience)")
a(3,W,"case.duke-of-norfolk","Duke of Norfolk's Case (1682) 3 Ch. Cas. 1, 22 ER 931","S",0.85,
  "Nottingham's decision founding the rule against perpetuities: an executory interest must vest within lives in being.",
  "(forall (i) (if (and (ExecutoryInterest i) (mayVestBeyond i livesInBeing)) (void i)))")
a(3,W,"case.cowper-equity-follows","Cowper v Cowper (1734) 2 P. Wms. 720, 24 ER 930","L",0.8,
  "Equity follows the law.",
  "(forall (r) (if (and (LegalRule r) (not (fraud r)) (not (unconscionable r))) (follows equity r)))")
a(3,W,"case.dering-clean-hands","Dering v Earl of Winchelsea (1787) 1 Cox 318, 29 ER 1184","L",0.8,
  "He who comes into equity must come with clean hands, though the misconduct must touch the matter in suit.",
  "(forall (x m) (if (and (seeksEquity x m) (misconductRelatedTo x m)) (not (relief x m))))")
a(3,W,"case.smith-v-clay-laches","Smith v Clay (1767) Amb. 645, 27 ER 419; 3 Bro. C.C. 639n","L",0.8,
  "Equity refuses its aid to stale demands; nothing calls it into activity but conscience, good faith and reasonable diligence.",
  "(forall (x m) (if (and (seeksEquity x m) (staleDemand x m)) (not (relief x m))))")
a(3,W,"case.ellison-volunteer","Ellison v Ellison (1802) 6 Ves. 656, 31 ER 1243","L",0.85,
  "Equity will not complete an imperfect gift for a volunteer, but a completely constituted trust is enforced even for volunteers.",
  "(forall (v g) (if (and (Volunteer v) (imperfectGift g v)) (not (perfects equity g))))")

W = "nottingham-prolegomena-manual"
a(3,W,"nottingham.once-a-mortgage","Howard v Harris (1683) 1 Vern. 190, 23 ER 406 (Nottingham's line)","L",0.8,
  "Once a mortgage, always a mortgage: no clog on the equity of redemption.",
  "(forall (m) (if (Mortgage m) (claim (mortgagorOf m) (mortgageeOf m) (that (redeem (mortgagorOf m) m)))))",
  "Case report attribution recalled; the Prolegomena's own wording is not.")
a(3,W,"nottingham.conscience-bounded","Prolegomena of Chancery and Equity (locator uncertain)","U",0.7,
  "Chancery equity runs by settled rules of conscience, not by the Chancellor's private discretion.",
  "(not (governedBy chanceryEquity (privateDiscretionOf chancellor)))",
  "Recalled as Nottingham's theme; not a placed passage.")

W = "tothill-cary-chancery"
a(3,W,"tothill.relief-against-penalties","Tothill, Transactions (passim)","U",0.7,
  "Chancery relieves against penalties and forfeitures on payment of principal, interest and costs.",
  "(forall (x y p) (if (and (penaltyBond p x y) (tenders x principalInterestCosts)) (power chancery y (that (relieveForfeiture chancery x p)))))",
  "Doctrine recalled from the reporters' period; no page placed.")
a(3,W,"cary.common-injunction","Cary, Reports in Chancery (passim)","U",0.7,
  "The common injunction stays proceedings at law against a party where equity has a ground to interfere.",
  "(forall (x y) (if (equitableGround x y) (power chancery y (that (stayProceedings chancery y)))))",
  "Doctrine recalled; no page placed.")

W = "gilbert-forum-romanum-lex-praetoria"
a(3,W,"gilbert.praetorian-analogy","Lex Praetoria (locator uncertain)","U",0.7,
  "English Chancery stands to the common law as the Roman praetor to the ius civile: aiding, supplying and correcting it, not supplanting it.",
  "(analogous chancery praetor)",
  "Gilbert's thesis recalled; ties to Dig. 1.1.7.1 above.")

W = "fonblanque-treatise-equity"
a(3,W,"fonblanque.three-jurisdictions","Treatise of Equity, Bk I c.1 (approx.)","L",0.75,
  "Equity jurisdiction is exclusive (trusts), concurrent (fraud, accident, account) or auxiliary (discovery, perpetuating testimony).",
  "(forall (j) (if (EquityJurisdiction j) (or (Exclusive j) (Concurrent j) (Auxiliary j))))",
  "The division is classic; that Fonblanque states it in these words is the manifest's anchor, not my recall.")

W = "story-equity-jurisprudence"
a(3,W,"story.equity-defined","Story, Equity Jurisprudence §§1-7","L",0.85,
  "Equity in the English and American sense is the body of remedial justice administered by courts of equity, distinct from natural equity at large.",
  "(not (= chanceryEquity naturalEquity))")
a(3,W,"story.fraud-accident-mistake","Story, Equity Jurisprudence §§ 109-110 (approx.)","L",0.8,
  "The old heads of concurrent equity are fraud, accident and mistake.",
  "(forall (c) (if (or (Fraud c) (Accident c) (Mistake c)) (within c equityJurisdiction)))")
a(3,W,"story.specific-performance","Story, Equity Jurisprudence §§ 714-718 (approx.)","U",0.75,
  "Specific performance lies where damages at law are not an adequate remedy, as for land.",
  "(forall (c x y) (if (and (Contract c) (breaches x y) (not (adequateRemedyAtLaw y c))) (claim y x (that (performSpecifically x c)))))",
  "Section numbers uncertain.")

W = "pomeroy-equity-jurisprudence"
a(3,W,"pomeroy.maxim-done","Pomeroy §§ 363-364 (approx.)","L",0.85,
  "Equity regards as done that which ought to be done (ground of equitable conversion).",
  "(forall (x p) (if (oughtToBeDone x p) (treatsAsDone equity p)))")
a(3,W,"pomeroy.maxim-substance","Pomeroy § 378 (approx.)","L",0.85,
  "Equity looks to the intent rather than the form.",
  "(forall (i) (if (Instrument i) (governedBy (effectOf i) (intentOf i))))")
a(3,W,"pomeroy.maxim-do-equity","Pomeroy § 385 (approx.)","L",0.85,
  "He who seeks equity must do equity.",
  "(forall (x y m) (if (seeksEquity x m) (burden x y (that (doEquity x y)))))")
a(3,W,"pomeroy.maxim-clean-hands","Pomeroy § 397 (approx.)","L",0.85,
  "He who comes into equity must come with clean hands.",
  "(forall (x m) (if (and (seeksEquity x m) (uncleanHands x m)) (not (relief x m))))")
a(3,W,"pomeroy.maxim-equality","Pomeroy § 405 (approx.)","L",0.85,
  "Equality is equity.",
  "(forall (x y f) (if (equalStanding x y f) (sharesEqually x y f)))")
a(3,W,"pomeroy.maxim-first-in-time","Pomeroy § 413 (approx.)","L",0.85,
  "Where equities are equal, the first in time prevails.",
  "(forall (e f) (if (and (EquitableInterest e) (EquitableInterest f) (equalEquities e f) (earlier e f)) (overrides e f)))")
a(3,W,"pomeroy.maxim-vigilant","Pomeroy § 418 (approx.)","L",0.85,
  "Equity aids the vigilant, not those who sleep on their rights.",
  "(forall (x m) (if (and (seeksEquity x m) (sleptOnRights x m)) (not (relief x m))))")
a(3,W,"pomeroy.maxim-no-wrong-without-remedy","Pomeroy § 423 (approx.)","L",0.85,
  "Equity will not suffer a wrong to be without a remedy.",
  "(forall (x i) (if (and (wrongedBy x i) (not (remedyAtLaw x i))) (exists (r) (equitableRemedy r x i))))")
a(3,W,"pomeroy.maxim-follows-law","Pomeroy § 425 (approx.)","L",0.85,
  "Equity follows the law.",
  "(forall (r) (if (and (LegalRule r) (not (unconscionable r))) (follows equity r)))")
a(3,W,"pomeroy.constructive-trust","Pomeroy §§ 1044-1058 (approx.)","U",0.8,
  "Where property is got by fraud or in breach of a fiduciary duty, equity makes the holder a constructive trustee for the one entitled.",
  "(forall (h g b) (if (and (holds h g) (or (gotByFraud h g b) (breachOfFiduciary h b g))) (holdsOnTrust h g b)))",
  "Section range uncertain.")

W = "chancery-nominate-reporters"
a(3,W,"nominate.resolver-role","Nominate Chancery reporters (Vern., P. Wms., Atk., Ves., Ves. Jr., Swans., Johns. Ch.)","S",0.9,
  "Nominate citations above resolve to these volumes and to English Reports vols 21-47; this atom only types them.",
  "(forall (c) (if (nominateChanceryCitation c) (resolvesTo c englishReportsChancery)))")

W = "coopers-tennessee-chancery"
a(3,W,"cooper.tn-chancery-follows-english","Cooper's Tennessee Chancery Reports, passim","U",0.65,
  "Tennessee chancery applied English equity doctrine as received, subject to the state constitution and statutes.",
  "(forall (d) (if (and (EnglishEquityDoctrine d) (not (displacedBy d tennesseeStatute))) (appliedIn d chanceryCourtTN)))",
  "General recall of the reports' character, not a placed holding.")

# ---------------- TIER 2: ministerial and ex officio duties ----------------
W = "fitzherbert-natura-brevium"
a(2,W,"fitzherbert.writs-de-cursu","Natura Brevium, passim","L",0.8,
  "Writs of course (de cursu) issue from Chancery as of right to any who ask; writs of grace (de gratia) at discretion.",
  "(forall (w x) (if (and (WritOfCourse w) (applies x w)) (burden chancery x (that (issue chancery w x))))) (forall (w x) (if (WritOfGrace w) (not (claim x chancery (that (issue chancery w x))))))")
a(2,W,"fitzherbert.writ-of-right","Natura Brevium f.1 (Breve de recto)","U",0.75,
  "The writ of right is the highest writ, for land, and opens the book.",
  "(highestWrit writOfRight)",
  "Folio recalled loosely.")

W = "coke-fourth-institute"
a(2,W,"coke4.chancery-two-powers","4 Inst. 78-79 (c.8)","L",0.85,
  "The Chancery has an ordinary power, by common law, as the officina justitiae issuing original writs, and an extraordinary power by equity.",
  "(and (ordinaryPower chancery commonLaw) (extraordinaryPower chancery equity) (issuesOriginalWrits chancery))")
a(2,W,"coke4.kings-bench-superintends","4 Inst. 71 (c.7)","U",0.75,
  "King's Bench has superintendence of inferior courts and officers, correcting errors and excesses.",
  "(forall (c) (if (InferiorCourt c) (power kingsBench c (that (correct kingsBench c)))))",
  "Page uncertain.")

W = "madox-exchequer"
a(2,W,"madox.sheriff-accounts","History of the Exchequer, passim","U",0.7,
  "Sheriffs and other accountants were bound to render account at the Exchequer, enrolled on the Pipe Roll.",
  "(forall (s) (if (Sheriff s) (burden s crown (that (renderAccount s exchequer)))))",
  "Doctrine recalled; no chapter placed.")

W = "mitford-pleadings-chancery"
a(2,W,"mitford.demurrer-admits","Mitford, Pleadings (Pt II, demurrers)","L",0.8,
  "A demurrer admits the facts well pleaded in the bill and denies that they entitle the plaintiff to relief.",
  "(forall (d b) (if (demursTo d b) (admits d (factsOf b))))")
a(2,W,"mitford.bill-parts","Mitford, Pleadings (Pt I)","U",0.7,
  "An English bill sets out the parties, the case stated, the charges, the interrogatories and the prayer for relief and process.",
  "(forall (b) (if (EnglishBill b) (and (hasPart b statingPart) (hasPart b prayer))))",
  "Count of parts and order recalled loosely.")

W = "daniell-chancery-practice"
a(2,W,"daniell.masters-references","Daniell, Chancery Practice (references to Masters)","U",0.7,
  "Accounts and inquiries are referred to a Master, whose report the court confirms or varies on exceptions.",
  "(forall (q) (if (referredTo q master) (burden master court (that (report master q)))))",
  "Volume and chapter not placed.")

W = "gibson-suits-chancery"
a(2,W,"gibson.clerk-and-master","Gibson, Suits in Chancery (Clerk and Master)","U",0.7,
  "In Tennessee the Clerk and Master performs the ministerial duties of the chancery court: process, records, accounts and sales under decree.",
  "(forall (d) (if (decreeOf d chanceryCourtTN) (burden clerkAndMasterTN chanceryCourtTN (that (execute clerkAndMasterTN d)))))",
  "Sections not placed.")

W = "high-extraordinary-remedies"
a(2,W,"high.mandamus-ministerial","High, Extraordinary Remedies §§ 1-30 (approx.)","L",0.85,
  "Mandamus lies only to compel performance of a clear, ministerial, non-discretionary duty, where the relator has a clear legal right and no other adequate remedy.",
  "(forall (o x d) (if (and (Officer o) (ministerialDuty o d) (claim x o d) (not (adequateRemedy x d))) (power court o (that (mandamus court o d)))))")
a(2,W,"high.no-mandamus-discretion","High, Extraordinary Remedies (approx.)","L",0.85,
  "Mandamus may compel an officer to act where a discretion exists, but not direct how the discretion is used.",
  "(forall (o d) (if (discretionaryDuty o d) (not (power court o (that (directOutcome court o d))))))")
a(2,W,"case.marbury-ministerial","Marbury v Madison, 5 U.S. (1 Cranch) 137, 166, 170 (1803)","S",0.9,
  "Where an officer is directed by law to do a specific act affecting individual rights, he is answerable and mandamus lies; political acts are not examinable.",
  "(forall (o d x) (if (and (lawDirects o d) (affectsRightsOf d x)) (liability o x (that (compelled o d)))))")
a(2,W,"case.kendall-v-stokes","Kendall v United States ex rel. Stokes, 37 U.S. (12 Pet.) 524 (1838)","L",0.85,
  "Mandamus may issue to a head of a department to perform a purely ministerial act the law requires.",
  "(forall (o d) (if (and (DepartmentHead o) (ministerialDuty o d)) (liability o court (that (mandamus court o d)))))")
a(2,W,"case.baggs-case","Bagg's Case (1615) 11 Co. Rep. 93b, 77 ER 1271","L",0.8,
  "King's Bench may restore a burgess wrongly removed, correcting errors and misgovernment, by what became the writ of mandamus.",
  "(forall (b) (if (wronglyRemoved b) (power kingsBench b (that (restore kingsBench b)))))")
a(2,W,"case.r-v-barker","R v Barker (1762) 3 Burr. 1265, 97 ER 823","L",0.8,
  "Mansfield: mandamus is to be used where the law has set no specific remedy and justice and good government require one.",
  "(forall (x i) (if (and (not (specificRemedy x i)) (requiredBy justice (remedyFor x i))) (power kingsBench x (that (mandamus kingsBench x i)))))")
a(2,W,"high.quo-warranto","High, Extraordinary Remedies (quo warranto)","L",0.8,
  "Quo warranto asks by what authority one holds an office or franchise, and ousts a usurper.",
  "(forall (x o) (if (and (holdsOffice x o) (not (authorityFor x o))) (liability x state (that (ousted x o)))))")
a(2,W,"high.prohibition","High, Extraordinary Remedies (prohibition)","L",0.8,
  "Prohibition restrains an inferior tribunal from exceeding its jurisdiction.",
  "(forall (t m) (if (and (InferiorTribunal t) (beyondJurisdiction t m)) (disability t parties (that (proceed t m)))))")

# ---------------- TIER 1: positive municipal law ----------------
W = "glanvill-tractatus"
a(1,W,"glanvill.unwritten-laws","Glanvill, Prologue","S",0.9,
  "It is not absurd to call English laws laws though they are unwritten.",
  "(forall (l) (if (EnglishCustomaryLaw l) (Law l)))")
a(1,W,"glanvill.writ-of-right","Glanvill I-II","L",0.8,
  "Land claims begin by writ of right; the tenant may put himself on the grand assize instead of battle.",
  "(forall (t c) (if (and (tenantIn t c) (writOfRightCase c)) (permit t crown (that (chooseGrandAssize t c)))))")

W = "bracton-de-legibus"
a(1,W,"bracton.unwritten-custom","Bracton f.1","L",0.85,
  "While nearly all lands use written law, England alone uses unwritten law and custom within its borders.",
  "(uses england (unionOf unwrittenLaw custom))")
a(1,W,"bracton.king-under-law","Bracton f.5b (and f.107)","S",0.95,
  "The king must not be under man but under God and the law, because the law makes the king.",
  "(and (subjectTo king God) (subjectTo king law) (makes law king))")
a(1,W,"bracton.writs-and-actions","Bracton (locator uncertain)","U",0.7,
  "There are as many forms of writ as there are kinds of action.",
  "(forall (a) (if (Action a) (exists (w) (and (Writ w) (formOf w a)))))",
  "Folio not placed.")

W = "littleton-tenures"
a(1,W,"littleton.fee-simple","Littleton §1","S",0.95,
  "Tenant in fee simple is he who holds lands to him and his heirs for ever.",
  "(forall (t l) (iff (feeSimple t l) (holdsTo t l (heirsOf t) forever)))")
a(1,W,"littleton.fee-tail","Littleton §§13-21","L",0.85,
  "Fee tail arises under the statute De Donis: lands given to a man and the heirs of his body.",
  "(forall (t l) (iff (feeTail t l) (holdsTo t l (heirsOfBodyOf t) forever)))")

W = "coke-upon-littleton"
a(1,W,"colitt.reason-life-of-law","Co. Litt. 97b","S",0.95,
  "Reason is the life of the law; the common law itself is nothing else but reason, an artificial perfection of reason gotten by long study.",
  "(= commonLaw (artificialReasonOf law))")
a(1,W,"colitt.equity-of-statute","Co. Litt. 24b","L",0.85,
  "Equity is a construction by which cases outside the letter of a statute, but within the same mischief, are brought within the same remedy.",
  "(forall (s c) (if (and (Statute s) (outsideLetter c s) (sameMischief c s)) (within c (remedyOf s))))")
a(1,W,"colitt.impossibilia","Co. Litt. 231b","L",0.8,
  "The law compels no one to the impossible (lex non cogit ad impossibilia).",
  "(forall (x p) (if (impossibleFor x p) (not (burden x anyone p))))")

W = "blackstone-commentaries"
a(1,W,"bl.law-of-nature-supreme","1 Bl. Comm. 41","S",0.95,
  "The law of nature, dictated by God himself, binds over all the globe at all times; no human laws are of any validity if contrary to it.",
  "(forall (h) (if (and (HumanLaw h) (contrary h naturalLaw)) (not (valid h))))")
a(1,W,"bl.municipal-law","1 Bl. Comm. 44","S",0.95,
  "Municipal law is a rule of civil conduct prescribed by the supreme power in a state, commanding what is right and prohibiting what is wrong.",
  "(forall (l) (iff (MunicipalLaw l) (and (RuleOfCivilConduct l) (prescribedBy l supremePower))))")
a(1,W,"bl.precedent","1 Bl. Comm. 69-70","S",0.9,
  "Precedents are to be followed unless flatly absurd or unjust; such a decision was not bad law but not law.",
  "(forall (p) (if (and (Precedent p) (not (flatlyAbsurdOrUnjust p))) (binding p))) (forall (p) (if (flatlyAbsurdOrUnjust p) (not (Law p))))")
a(1,W,"bl.custom-tests","1 Bl. Comm. 76-78","L",0.85,
  "A particular custom is good only if immemorial, continued, peaceable, reasonable, certain, compulsory and consistent.",
  "(forall (c) (if (and (ParticularCustom c) (Immemorial c) (Continued c) (Peaceable c) (Reasonable c) (Certain c) (Compulsory c) (Consistent c)) (valid c)))")
a(1,W,"bl.parliament-sovereign","1 Bl. Comm. 160-161","S",0.9,
  "Parliament has sovereign and uncontrollable authority; what Parliament does, no authority on earth can undo.",
  "(forall (a) (if (ActOfParliament a) (not (exists (b) (and (Authority b) (canUndo b a))))))")
a(1,W,"bl.property-dominion","2 Bl. Comm. 2","S",0.95,
  "Property is that sole and despotic dominion one claims over external things, excluding every other individual.",
  "(forall (o g) (if (owns o g) (forall (y) (if (not (= y o)) (claim o y (that (excluded y g)))))))")
a(1,W,"bl.ubi-jus","3 Bl. Comm. 23","S",0.95,
  "Where there is a legal right there is also a legal remedy by suit or action at law whenever that right is invaded.",
  "(forall (x y p) (if (and (claim x y p) (invades y p)) (exists (r) (legalRemedy r x y p))))")
a(1,W,"bl.equity-not-conscience","3 Bl. Comm. 429-433","L",0.8,
  "Equity courts are not courts of conscience at large; they are bound by precedent and rules as law courts are, and both construe statutes by their reason.",
  "(not (governedBy chanceryEquity (privateDiscretionOf chancellor)))")

W = "statutes-of-the-realm"
a(1,W,"stat.de-donis","Westminster II 1285 (13 Edw. I) c.1, De Donis","S",0.95,
  "The will of the donor expressed in the gift shall be observed: lands given to a man and the heirs of his body cannot be alienated against the issue.",
  "(forall (g) (if (conditionalGift g) (governedBy g (intentOf (donorOf g)))))")
a(1,W,"stat.in-consimili-casu","Westminster II 1285 (13 Edw. I) c.24","S",0.9,
  "Where a writ exists in one case and a like case falls under like law and needs like remedy, the Chancery clerks shall frame a writ in a like case.",
  "(forall (c d) (if (and (hasWrit c) (likeCase d c) (not (hasWrit d))) (burden chanceryClerks plaintiff (that (frameWrit chanceryClerks d)))))")
a(1,W,"stat.quia-emptores","Quia Emptores 1290 (18 Edw. I)","S",0.95,
  "Free men may sell land, but the buyer holds of the seller's lord, not of the seller: no new subinfeudation.",
  "(forall (s b l) (if (sells s b l) (holdsOf b l (lordOf s l))))")
a(1,W,"stat.uses","Statute of Uses 1535 (27 Hen. VIII c.10)","S",0.95,
  "Where one is seised to the use of another, the one with the use is deemed seised of the legal estate.",
  "(forall (f b l) (if (seisedToUseOf f l b) (seised b l)))")
a(1,W,"stat.wills","Statute of Wills 1540 (32 Hen. VIII c.1)","S",0.9,
  "Land held in socage may be devised by will, and two thirds of land held by knight service.",
  "(forall (x l) (if (holdsInSocage x l) (power x heirs (that (devise x l)))))")
a(1,W,"stat.frauds","Statute of Frauds 1677 (29 Car. II c.3)","S",0.95,
  "Certain contracts, including for land and those not to be performed within a year, are unenforceable without a signed writing.",
  "(forall (c) (if (and (or (landContract c) (notWithinYear c)) (not (signedWriting c))) (not (enforceable c))))")

W = "us-statutes-at-large"
a(1,W,"stat.judiciary-act-s16","Judiciary Act 1789, §16, 1 Stat. 73, 82","S",0.95,
  "Suits in equity shall not be sustained in federal courts where a plain, adequate and complete remedy may be had at law.",
  "(forall (x y p) (if (adequateRemedyAtLaw x y p) (not (equitySuitLies x y p))))")
a(1,W,"stat.judiciary-act-s14","Judiciary Act 1789, §14, 1 Stat. 73, 81-82","S",0.9,
  "Federal courts may issue writs of scire facias, habeas corpus and all other writs necessary for their jurisdiction and agreeable to the principles and usages of law.",
  "(forall (w) (if (necessaryForJurisdiction w) (power federalCourt parties (that (issue federalCourt w)))))")

W = "us-reports-early"
a(1,W,"case.marbury-say-what-law-is","Marbury v Madison, 5 U.S. (1 Cranch) 137, 177-178 (1803)","S",0.95,
  "It is emphatically the province of the judicial department to say what the law is; an act repugnant to the Constitution is void.",
  "(forall (a) (if (and (Act a) (repugnantTo a usConstitution)) (void a)))")
a(1,W,"case.marbury-ubi-jus","Marbury v Madison, 5 U.S. (1 Cranch) 137, 163 (1803)","S",0.9,
  "The very essence of civil liberty is the right of every individual to claim the protection of the laws whenever he receives an injury (citing Blackstone).",
  "(forall (x i) (if (injuredBy x i) (claim x government (that (protect government x)))))")
a(1,W,"case.fletcher-v-peck","Fletcher v Peck, 10 U.S. (6 Cranch) 87 (1810)","S",0.9,
  "A state's grant of land is a contract a later legislature cannot rescind without impairing the obligation of contracts.",
  "(forall (s g) (if (landGrantBy s g) (disability s (granteeOf g) (that (rescind s g)))))")
a(1,W,"case.dartmouth-college","Trustees of Dartmouth College v Woodward, 17 U.S. (4 Wheat.) 518 (1819)","S",0.9,
  "A corporate charter is a contract protected by the contracts clause.",
  "(forall (c) (if (CorporateCharter c) (Contract c)))")
a(1,W,"case.swift-v-tyson","Swift v Tyson, 41 U.S. (16 Pet.) 1 (1842)","S",0.9,
  "On questions of general commercial law federal courts apply the general law merchant, not state court decisions.",
  "(forall (q) (if (generalCommercialQuestion q) (governedBy q lexMercatoria)))")

W = "tennessee-statute-codes"
a(1,W,"tn.reception","Tennessee reception of North Carolina and English law (Code of 1858; locator uncertain)","U",0.65,
  "Tennessee received the common law and English statutes in force in North Carolina, so far as not repugnant to its constitution or laws.",
  "(forall (r) (if (and (or (CommonLawRule r) (EnglishStatute r)) (inForceIn r northCarolina) (not (repugnantTo r tennesseeLaw))) (inForceIn r tennessee)))",
  "Doctrine well known; the section that states it is not recalled.")

W = "year-books"
a(1,W,"yb.prisot-ancient-scripture","YB 34 Hen. VI f.38-40 pl.7 (1458), Prisot CJ","U",0.6,
  "Prisot's dictum on ancien scripture: the common law gives faith to the laws the church has in ancien scripture, a passage later disputed (Jefferson) as whether Christianity is part of the common law.",
  "(disputed (that (partOf christianity commonLaw)))",
  "Folio and reading are contested; recorded only as a known crux.")
a(1,W,"yb.reports-of-argument","Year Books, passim (Seipp's Index)","U",0.6,
  "The Year Books report argument in the courts, so their atoms carry attitude (argument or holding) more often than doctrine.",
  "(forall (r) (if (reportedIn r yearBooks) (hasAttitude r argument)))",
  "Typing atom, not a placed doctrine.")
