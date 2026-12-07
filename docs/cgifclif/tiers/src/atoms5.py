from atoms4 import A, a
# ---------------- Review pass (2026-12-07) ----------------
# Locators checked against online copies are marked "checked" in the locator; their
# provenance stays recall, so the scans still revise them.

def fix(i, loc=None, band=None, unsure=False):
    for n, x in enumerate(A):
        if x[2] == i:
            t, w, _, l, b, f, g, form, u = x
            A[n] = (t, w, i, loc or l, band or b, f, g, form, (u if unsure is False else unsure))
            return
    raise SystemExit('fix: no atom ' + i)

fix("pomeroy.maxim-clean-hands", "Pomeroy, Equity Jurisprudence (4th ed.) § 397; checked as quoted in Keystone Driller Co v General Excavator Co, 290 U.S. 240, 244-245 (1933)", "S")
fix("pomeroy.maxim-done", "Pomeroy, Equity Jurisprudence § 365 (cited for this maxim in Godwin v Erwin Cotton Mills, 147 N.C. 227 (1908)); discussion near §§ 364-365", "L")
fix("tn.law-of-land", "Tenn. Const. 1796 art. XI §8 (checked); 1870 art. I §8", "S")
fix("tn.open-courts", "Tenn. Const. 1796 art. XI §17 (checked); 1870 art. I §17", "S")
fix("tn.reception", unsure="The Code of 1858 section is not recalled; the 1796 constitution's continuity clause (tn.continuity-1796) is the checked anchor.")

W = "tennessee-organic-corpus"
a(4,W,"tn.continuity-1796","Tenn. Const. 1796 art. X §2 (checked)","S",0.9,
  "All laws and ordinances in force and use in the Territory, not inconsistent with the constitution, continue in force in the State until they expire or the legislature alters or repeals them.",
  "(forall (l) (if (and (inForceInTerritory l) (not (inconsistentWith l tnConstitution1796))) (and (inForceInState l) (power tnLegislature tennessee (that (repeal tnLegislature l))))))")

W = "tennessee-early-reporters"
a(1,W,"case.vanzant-v-waddel","Vanzant v Waddel, 10 Tenn. (2 Yer.) 260, 270 (1829), Catron J. (checked)","S",0.9,
  "The clause law of the land means a general and public law, equally binding on every member of the community, so a partial law aimed at some is not law of the land.",
  "(forall (l) (if (lawOfTheLand l) (and (general l) (public l) (forall (x) (if (memberOf x community) (bindsEqually l x))))))")

W = "statutes-of-the-realm"
a(1,W,"sr.prerogativa-regis-fools","Prerogativa Regis, Statutes of the Realm vol. 1 (cc.11-12 in the common numbering)","L",0.85,
  "The king has custody of the lands of natural fools, taking the profits without waste and finding them necessaries, and keeps the lands of those not of sound mind for them, to be restored on recovery.",
  "(forall (x) (if (or (naturalFool x) (nonComposMentis x)) (and (burden king x (that (custody king (landsOf x)))) (burden king x (that (findNecessaries king x))) (embargo king x (that (waste king (landsOf x)))))))",
  "Chapter numbers and date (Edward I or II) vary by edition; it is not an enacted statute in the ordinary sense.")

W = "english-reports-chancery"
a(3,W,"case.eyre-v-shaftsbury","Eyre v Countess of Shaftsbury (1722) 2 P. Wms. 103, 24 ER 659","L",0.85,
  "Chancery's care of infants comes from the Crown as parens patriae, delegated to the Chancellor, so the court may control even a guardian named under statute.",
  "(forall (x g) (if (and (Infant x) (guardianOf g x)) (power chancery g (that (control chancery g x)))))",
  "English Reports page recalled, not checked.")
