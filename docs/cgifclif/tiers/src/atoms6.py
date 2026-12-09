from atoms5 import A, a, fix
# ---------------- History pass (2026-12-08) ----------------
# Chancery practice sources (seed 44) and older authority for atoms that rested only on a
# recent statement. "checked" in a locator means the section number and derivation were
# read in a source this session; provenance stays recall, so scans still revise.

fix("tn.no-retrospective", "Tenn. Const. 1796 art. XI §20 (checked); 1834 and 1870 art. I §20", "S")

# --- Tier 2: Tennessee Code 1858, chancery chapters (derivations from T.C.A. history notes) ---
W = "tennessee-code-1858-chancery"
a(2,W,"tncode.pro-confesso","Code of Tennessee (1858) § 4360, from Acts 1801 ch. 6 § 15 (now Tenn. Code Ann. § 21-1-301; derivation checked)","S",0.9,
  "If a defendant served with process fails to appear and defend in time, the bill may be taken for confessed, or the complainant may proceed by contempt to compel an answer.",
  "(forall (d b) (if (and (servedOn d b) (failsToAppear d b)) (and (power complainant d (that (takenProConfesso b))) (power complainant d (that (contemptProcess court d))))))")
a(2,W,"tncode.contempt-as-confessed","Code of Tennessee (1858) §§ 4366-4367, from Acts 1801 ch. 6 §§ 15, 20 (now § 21-1-304; derivation checked)","S",0.9,
  "If the defendant is committed for contempt in not answering, the complainant may proceed as if the bill were taken for confessed, its allegations being taken as true.",
  "(forall (d b) (if (committedForContempt d b) (power complainant d (that (takenProConfesso b)))))")
a(2,W,"tncode.references","Code of Tennessee (1858) § 4414, from Acts 1835-36 ch. 4 § 12 (now § 21-1-104; derivation checked)","S",0.9,
  "The chancellor may appoint referees or commissioners to take accounts where the clerk and master is interested or unable to attend, or where it is expedient.",
  "(forall (c) (if (Chancellor c) (power c court (that (appointReferee c takeAccounts)))))")
a(2,W,"tncode.master-office-controlled","Code of Tennessee (1858) § 4416, from Acts 1801 ch. 6 § 41 (now § 21-1-106; derivation checked)","S",0.9,
  "The chancellor regulates and controls all proceedings in the master's office and may for good cause set aside, modify or alter them.",
  "(forall (c p) (if (and (Chancellor c) (inMastersOffice p)) (power c p (that (setAsideOrModify c p)))))")
a(2,W,"tncode.clerk-master-is-master","Code of Tennessee (1858) § 4086 (now § 18-5-103; derivation checked)","S",0.9,
  "The clerk and master administers oaths and performs all the functions of masters in chancery unless restrained by law.",
  "(forall (m) (if (ClerkAndMaster m) (and (officerOf m chancery) (power m parties (that (performMasterFunctions m))))))")
a(2,W,"tncode.clerk-master-duties","Code of Tennessee (1858) § 4085, from Acts 1801 ch. 6 §§ 44, 46 and 1835-36 ch. 20 § 3 (now § 18-5-102; derivation checked)","S",0.9,
  "The clerk and master must keep a rule docket of parties, solicitors and proceedings, among other records of the court.",
  "(forall (m) (if (ClerkAndMaster m) (burden m court (that (keepRuleDocket m)))))")
a(2,W,"tncode.clerk-master-office-powers","Code of Tennessee (1858) § 4420, from N.C. Acts 1787 ch. 22 § 1 and Tenn. Acts 1845-46 ch. 122 (now § 21-1-701; derivation checked)","S",0.9,
  "At his office the clerk and master may revive suits on a party's death, order publication against absent defendants and take other rules in the cause.",
  "(forall (m) (if (ClerkAndMaster m) (power m parties (that (enterRulesAtOffice m)))))")
a(2,W,"tncode.equity-powers","Code of Tennessee (1858) § 4279, from Acts 1835-36 ch. 4 § 1 (now § 16-11-101; derivation checked)","S",0.9,
  "The chancery court has all the powers, privileges and jurisdiction properly and rightfully incident to a court of equity.",
  "(forall (p) (if (incidentToCourtOfEquity p) (power tnChancery parties (that p))))")
a(2,W,"tncode.decree-in-personam","Code of Tennessee (1858) §§ 4478, 4481, from Acts 1801 ch. 6 § 23 (now §§ 21-1-804, 21-1-807; derivation checked)","S",0.9,
  "Chancery enforces its decrees by process against the person in default or his property; one attached for not performing a decree is committed without bail until he performs it.",
  "(forall (d x) (if (failsToPerformDecree d x) (and (power court d (that (attachPerson court d))) (power court d (that (commitUntilPerformed court d x))))))")
a(2,W,"tncode.sequestration","Code of Tennessee (1858) § 4487 (now § 21-1-801; derivation checked)","S",0.9,
  "Where the delinquent cannot be found, a writ of sequestration may issue against his estate to compel obedience to the decree.",
  "(forall (d x) (if (and (failsToPerformDecree d x) (cannotBeFound d)) (power court d (that (sequester court (estateOf d))))))")

# --- Tier 2: Register of Writs and Dialogus de Scaccario ---
W = "registrum-brevium"
a(2,W,"registrum.writ-of-right-first","Registrum Brevium (ed. 1687), f.1, Breve de recto","L",0.85,
  "The Register of Writs opens with the writ of right, the highest original writ, for land.",
  "(forall (w) (if (WritOfRight w) (and (OriginalWrit w) (concerns w land))))",
  "Folio recalled, not checked against the 1687 edition.")
a(2,W,"registrum.original-and-judicial","Registrum Brevium tam originalium quam judicialium (title, checked)","S",0.9,
  "The Register is the Chancery's book of the forms of original writs, which begin actions, and judicial writs, which issue from the courts in them.",
  "(forall (w) (if (InRegister w) (or (OriginalWrit w) (JudicialWrit w))))")

W = "dialogus-de-scaccario"
a(2,W,"dialogus.two-exchequers","Dialogus de Scaccario, Book I (lower and upper Exchequer)","L",0.85,
  "The Exchequer has a lower part, where money is received and counted, and an upper part, where the barons hear the accounts and judge.",
  "(and (partOf exchequerOfReceipt exchequer) (partOf exchequerOfAccount exchequer) (forall (b) (if (BaronOfExchequer b) (sitsIn b exchequerOfAccount))))",
  "Chapters within Book I not placed.")
a(2,W,"dialogus.sheriff-account","Dialogus de Scaccario, Book II (summons and the sheriff's account)","L",0.85,
  "Each sheriff is summoned to account at the Exchequer for the farm of his shire and the debts in his charge.",
  "(forall (s) (if (Sheriff s) (burden s exchequer (that (renderAccount s exchequer)))))",
  "Chapters within Book II not placed.")

W = "coke-fourth-institute"
a(2,W,"coke4.covin-accident-confidence","4 Inst. 84 (c.8, Chancery)","L",0.85,
  "Three things are helped in the court of conscience: covin, accident and breach of confidence.",
  "(forall (m) (if (or (covin m) (accident m) (breachOfConfidence m)) (power chancery parties (that (relieve chancery m)))))",
  "Page recalled; the rhyme is older than Coke.")

# --- Tier 1 ---
W = "statutes-of-the-realm"
a(1,W,"sr.in-consimili-casu","Statute of Westminster II, 13 Edw. I c.24 (1285), Statutes of the Realm vol. 1","S",0.9,
  "Where a writ exists for one case and a like case arises under like law with no writ, the clerks of Chancery shall make a new writ, or refer it to Parliament.",
  "(forall (c d) (if (and (hasWrit c) (likeCase d c) (not (hasWrit d))) (power chanceryClerks parties (that (frameWrit chanceryClerks d)))))")
a(1,W,"sr.habeas-corpus-1679","Habeas Corpus Act, 31 Cha. II c.2 (1679), Statutes of the Realm vol. 5","S",0.9,
  "A person committed for a crime, except treason or felony plainly expressed, shall have the writ of habeas corpus and be bailed or tried without delay.",
  "(forall (x) (if (committedForCrime x) (claim x court (that (habeasCorpus court x)))))")
W = "bracton-de-legibus"
a(1,W,"bracton.like-cases","Bracton f.1b","L",0.85,
  "If new and unaccustomed things arise, and the like has happened before, they are to be judged by the like.",
  "(forall (c d) (if (and (newCase c) (likeCase c d) (decided d)) (decideLike c d)))")
W = "coke-upon-littleton"
a(1,W,"colitt.aequitas-aequalitas","Co. Litt. (aequitas est quasi aequalitas)","U",0.75,
  "Equity is a kind of equality.",
  "(forall (x) (if (Equitable x) (Equal x)))",
  "Folio not placed.")

# --- Tier 3 ---
W = "english-reports-chancery"
a(3,W,"case.fletcher-v-ashburner","Fletcher v Ashburner (1779) 1 Bro. C.C. 497, 28 ER 1259","L",0.85,
  "Money directed to be laid out in land, and land directed to be sold, are treated as the kind of property they are to be turned into.",
  "(forall (p k) (if (directedToBeConvertedInto p k) (treatsAs equity p k)))",
  "English Reports page recalled, not checked.")

# --- Tier 4: Tennessee 1796 ---
W = "tennessee-organic-corpus"
a(4,W,"tn.courts-law-equity-1796","Tenn. Const. 1796 art. V §1 (checked)","S",0.9,
  "The judicial power is vested in superior and inferior courts of law and equity.",
  "(and (vestedIn judicialPower courtsOfLaw) (vestedIn judicialPower courtsOfEquity))")
a(4,W,"tn.jury-1796","Tenn. Const. 1796 art. XI §6 (checked)","S",0.9,
  "The right of trial by jury shall remain inviolate.",
  "(forall (x) (immunity x tennessee (that (denyJuryTrial tennessee x))))")
a(4,W,"tn.ex-post-facto-1796","Tenn. Const. 1796 art. XI §11 (checked)","S",0.9,
  "No ex post facto law shall be made.",
  "(forall (l) (if (exPostFacto l) (embargo tnLegislature people (that (enact tnLegislature l)))))")

# --- Tier 5 ---
W = "corpus-juris-civilis"
a(5,W,"digest.all-equal-by-nature","Dig. 50.17.32 (Ulpian)","S",0.9,
  "As far as natural law is concerned, all men are equal.",
  "(forall (x y) (if (and (Person x) (Person y)) (equalUnder x y naturalLaw)))")
a(5,W,"digest.intent-over-words","Dig. 50.16.219 (Papinian)","S",0.9,
  "In agreements the will of the parties is to be regarded rather than their words.",
  "(forall (c) (if (Agreement c) (prevails (intentOf c) (wordsOf c))))")
a(5,W,"digest.no-ambiguity","Dig. 32.25.1 (Paul)","L",0.85,
  "Where the words have no ambiguity, no question of intention is to be admitted.",
  "(forall (t) (if (not (ambiguous t)) (not (admitIntentInquiry t))))")
a(5,W,"institutes.obligatio-defined","Inst. 3.13 pr.","S",0.9,
  "An obligation is a bond of law by which we are bound by necessity to perform something according to the laws of our state.",
  "(forall (o) (iff (Obligation o) (exists (x p) (and (boundBy x o) (burden x creditor (that p))))))")
a(5,W,"digest.error-in-substantia","Dig. 18.1.9.2 (Ulpian)","L",0.85,
  "A sale fails where the parties err about the substance of the thing, as vinegar sold for wine.",
  "(forall (s) (if (and (Sale s) (errorInSubstance s)) (not (valid s))))")
a(5,W,"digest.natural-obligation","Dig. 46.1.16.4 (Julian); Dig. 12.6.13","L",0.8,
  "A natural obligation gives no action, but what is paid on it cannot be recovered.",
  "(forall (o x) (if (and (NaturalObligation o) (paidOn x o)) (and (not (actionOn o)) (not (recoverable x)))))",
  "Second locator recalled loosely.")
a(5,W,"code.no-retroactivity","Cod. 1.14.7 (Theodosius and Valentinian, 440)","L",0.85,
  "Laws give form to future dealings and are not recalled to past acts, unless they expressly provide for past and pending matters.",
  "(forall (l) (if (and (Law l) (not (expresslyRetroactive l))) (appliesOnlyTo l futureActs)))")
a(5,W,"code.damages-double-value","Cod. 7.47.1 (Justinian, 531)","L",0.8,
  "In fixed-value cases damages for interest shall not exceed double the value of the thing.",
  "(forall (c) (if (fixedValueCase c) (lessOrEqual (damagesIn c) (times 2 (valueIn c)))))",
  "Pothier's reliance on this constitution recalled, not placed in his text.")
W = "corpus-juris-canonici"
a(5,W,"sext.prior-tempore","VI 5.12 reg. 54","L",0.85,
  "He who is first in time is stronger in right.",
  "(forall (x y r) (if (and (claimsIn x r) (claimsIn y r) (earlier x y)) (prevails x y)))")
W = "bartolus-baldus-commentaria"
a(5,W,"bartolus.dominium","Bartolus on Dig. 41.2.17.1","L",0.75,
  "Ownership is the right of fully disposing of a corporeal thing unless the law forbids.",
  "(forall (x t) (iff (owns x t) (and (Corporeal t) (power x t (that (dispose x t))))))",
  "The lex on which Bartolus gives the definition is recalled, not checked.")
W = "grotius-war-peace"
a(5,W,"grotius.voluntary-ius-gentium","DJBP I.1.14","L",0.85,
  "Besides natural law there is a voluntary law of nations, which has received its obligatory force from the will of all or many nations.",
  "(forall (l) (if (VoluntaryLawOfNations l) (exists (n) (and (Nations n) (willed n l)))))")

# --- Tiers 7 and 6 ---
W = "hooker-ecclesiastical-polity"
a(7,W,"hooker.natural-equality","Laws I.8.7","L",0.85,
  "From the natural equality of men it follows that each owes to others the same love he would have of them.",
  "(forall (x y) (if (and (Person x) (Person y)) (burden x y (that (loveAsSelf x y)))))")
W = "pufendorf-law-nature-nations"
a(6,W,"pufendorf.natural-equality","De Jure Naturae III.2","L",0.85,
  "Every man is to treat every other as his natural equal, as much a man as himself.",
  "(forall (x y) (if (and (Person x) (Person y)) (burden x y (that (treatAsEqual x y)))))")
