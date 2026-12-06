from atoms3 import A, a
# ---------------- TIER 2 additions (2026-12-06, second pass) ----------------
W = "high-extraordinary-remedies"
a(2,W,"case.decatur-v-paulding","Decatur v Paulding, 39 U.S. (14 Pet.) 497 (1840)","S",0.9,
  "Mandamus will not lie to control a department head's judgment where the law leaves him a discretion, here the Secretary of the Navy deciding a widow's pension claims.",
  "(forall (o d) (if (and (DepartmentHead o) (discretionaryDuty o d)) (not (power court o (that (mandamus court o d))))))")
a(2,W,"case.kentucky-v-dennison","Kentucky v Dennison, 65 U.S. (24 How.) 66 (1861)","S",0.85,
  "The governor's duty to surrender a fugitive is declared by the Constitution, but it is a moral duty no federal court can compel by mandamus.",
  "(and (burden governor demandingState (that (surrender governor fugitive))) (not (power federalCourt governor (that (mandamus federalCourt governor surrender)))))")
a(2,W,"case.mississippi-v-johnson","Mississippi v Johnson, 71 U.S. (4 Wall.) 475, 498-499 (1867)","S",0.85,
  "A ministerial duty is simple and definite, leaving nothing to discretion; the President's duty to execute the laws is executive and political, so no injunction lies against him.",
  "(forall (o d) (iff (ministerialDuty o d) (and (imposedByLaw d) (definite d) (not (leavesDiscretion d)))))")
a(2,W,"high.discretionary-grant","High, Extraordinary Remedies (mandamus, grant discretionary)","L",0.8,
  "Though mandamus compels a ministerial duty, the court grants the writ itself in its discretion, refusing it where it would be useless or the right doubtful.",
  "(forall (x d) (if (or (futile d) (doubtfulRight x d)) (not (claim x court (that (mandamus court x d))))))")
a(2,W,"high.no-mandamus-to-illegal-act","High, Extraordinary Remedies (mandamus)","U",0.75,
  "Mandamus will not compel an officer to do an act that is itself unlawful or beyond his authority.",
  "(forall (o d) (if (or (unlawful d) (beyondAuthority o d)) (not (power court o (that (mandamus court o d))))))",
  "Doctrine standard; not placed in High's sections.")

W = "fitzherbert-natura-brevium"
a(2,W,"fitzherbert.procedendo","Natura Brevium, procedendo","L",0.8,
  "The writ of procedendo commands an inferior court that has delayed justice to proceed to judgment.",
  "(forall (c m) (if (and (InferiorCourt c) (delaysJudgment c m)) (burden c parties (that (proceedToJudgment c m)))))")
a(2,W,"fitzherbert.magistralia","Natura Brevium; Register of Writs (brevia magistralia)","U",0.7,
  "Writs of course follow fixed forms in the Register; magisterial writs are framed by the Masters in Chancery for new cases.",
  "(forall (w) (if (OriginalWrit w) (or (WritOfCourse w) (MagisterialWrit w))))",
  "Distinction recalled; its place in Fitzherbert not placed.")

W = "madox-exchequer"
a(2,W,"madox.two-exchequers","History of the Exchequer; Dialogus de Scaccario (printed by Madox)","U",0.7,
  "The Exchequer was two: the lower Exchequer of Receipt took in money and the upper Exchequer of Account audited it and judged the King's revenue causes.",
  "(and (partOf exchequerOfReceipt exchequer) (partOf exchequerOfAccount exchequer))",
  "Recalled from the Dialogus tradition that Madox follows; chapter not placed.")

W = "mitford-pleadings-chancery"
a(2,W,"mitford.plea-single-point","Mitford, Pleadings (pleas)","L",0.8,
  "A plea reduces the defence to a single point, a fact outside the bill, which if true bars the suit.",
  "(forall (p b) (if (pleadsTo p b) (exists (f) (and (singleIssue p f) (if (true f) (barred b))))))")

W = "daniell-chancery-practice"
a(2,W,"daniell.pro-confesso","Daniell, Chancery Practice (bills taken pro confesso)","L",0.75,
  "Where a defendant fails to answer after process, the bill may be taken as confessed and a decree made on it.",
  "(forall (d b) (if (and (defendantTo d b) (failsToAnswer d b)) (power court d (that (decreeProConfesso court b)))))")

W = "coke-fourth-institute"
a(2,W,"coke4.masters-in-chancery","4 Inst. c.8 (Chancery officers)","U",0.7,
  "The Masters in Chancery are the Chancellor's assistants, taking references, affidavits and accounts as officers of the court.",
  "(forall (m) (if (MasterInChancery m) (officerOf m chancery)))",
  "Page not placed.")
