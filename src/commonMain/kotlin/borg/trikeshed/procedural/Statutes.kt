package borg.trikeshed.procedural

import borg.trikeshed.lib.*
import borg.trikeshed.narsese.Modality
import borg.trikeshed.narsese.Modality.*
import borg.trikeshed.procedural.Event.*
import borg.trikeshed.procedural.Role.*
import borg.trikeshed.procedural.Subject.*

private fun statute(cite: String, from: Role, force: Modality, to: Role, subject: Subject, text: String, quote: String, given: Event? = null) =
    Term(Framework.DEONTIC, Authority.STATUTE, cite, force, from, to, subject, text, quote, given)

private fun seat(from: Role, force: Modality, to: Role, text: String, quote: String) =
    Term(Framework.DEONTIC, Authority.FIRM, "Friday filings program", force, from, to, REVIEW, text, quote)

/** Today's enactments on the subjects the charter covers, as read December 24, 2026. "OBBBA" is Pub. L. 119-21 (July 4, 2025). */
val statutes: Series<Term> = s_[
    // The public debt, and STRIPS: a security's principal and interest, held apart.
    statute("U.S. Const. amend. XIV, s. 4", PARTY, MUST_NOT, PUBLIC_CREDITOR, PAYMENT, "question the validity of the public debt that the law authorized", "The validity of the public debt of the United States, authorized by law"),
    statute("31 U.S.C. 3123(a)", PUBLIC_DEBTOR, MUST, PUBLIC_CREDITOR, PAYMENT, "pay its principal and interest in legal tender", "The faith of the United States Government is pledged to pay, in legal tender, principal and interest on the obligations of the Government"),
    statute("31 U.S.C. 3101(b), raised by OBBBA s. 72001", TREASURY, MUST_NOT, PUBLIC_CREDITOR, DEBT_LIMIT, "borrow past the debt limit, which this act raised by five trillion dollars", "is increased by \$5,000,000,000,000"),
    statute("31 C.F.R. 356.31(a), STRIPS", PUBLIC_CREDITOR, MAY, PUBLIC_DEBTOR, TRANSFER, "strip an eligible security into separate principal and interest pieces, any time before maturity", "Stripping is done at the option of the holder, and may occur at any time from issuance until maturity."),
    statute("31 C.F.R. 356.31(b), STRIPS", PUBLIC_DEBTOR, MUST, PUBLIC_CREDITOR, NOTE_ISSUE, "give the stripped principal its own CUSIP number", "They have a CUSIP number that is different from the CUSIP number of the fully constituted (unstripped) security."),
    statute("31 C.F.R. 356.31(d), STRIPS", PUBLIC_CREDITOR, MAY, PUBLIC_DEBTOR, TRANSFER, "put the stripped pieces back together", "Stripped interest and principal components may be reconstituted, that is, put back together into their fully constituted form."),

    // Money and deposits.
    statute("31 U.S.C. 5103", CREDITOR, MUST, DEBTOR, MEDIUM, "take United States coins and notes in payment", "are legal tender for all debts, public charges, taxes, and dues"),
    statute("12 U.S.C. 411", PUBLIC_DEBTOR, MUST, HOLDER, PAYMENT, "stand bound on Federal Reserve notes", "The said notes shall be obligations of the United States"),
    statute("12 U.S.C. 411", RESERVE_BANK, MUST, HOLDER, MEDIUM, "redeem its notes on demand in lawful money, not in gold", "They shall be redeemed in lawful money on demand"),
    statute("12 U.S.C. 1821(a)(1)(E)", INSURER, MUST, DEPOSITOR, INSURANCE, "cover an insured deposit up to \$250,000 if the bank fails", "the term \"standard maximum deposit insurance amount\" means \$250,000"),
    statute("12 C.F.R. 204.4", MEMBER_BANK, MAY, RESERVE_BANK, RESERVE, "hold no reserves against its deposits, because every required ratio is now zero", "Nonpersonal time deposits | 0 percent."),
    statute("12 U.S.C. 3402", SOVEREIGN, MUST_NOT, DEPOSITOR, PRIVACY, "get a customer's bank records without consent, subpoena, warrant or formal request", "may have access to or obtain copies of, or the information contained in the"),
    statute("12 U.S.C. 391", RESERVE_BANK, MUST, TREASURY, SERVICE, "act as fiscal agent of the United States when the Secretary requires it", "shall act as fiscal agents of the United States"),

    // What a chartered bank may do.
    statute("12 U.S.C. 24 (Seventh)", BANK, MAY, SOVEREIGN, BUSINESS, "do whatever is necessary to carry on the business of banking", "all such incidental powers as shall be necessary to carry on the business of banking"),
    statute("12 U.S.C. 85", LENDER, MAY, BORROWER, RATE, "charge the interest that the law of the bank's home state allows", "interest at the rate allowed by the laws of the State, Territory, or District where the bank is located"),

    // The tax collector.
    statute("26 U.S.C. 6321", TAXPAYER, MUST, TAX_COLLECTOR, TAX, "bear a lien on everything owned until the tax is paid", "shall be a lien in favor of the United States upon all property and rights to property", DEFAULT),
    statute("26 U.S.C. 6332(c)", BANK, MUST, TAX_COLLECTOR, TAX, "give up a taxpayer's deposit under a levy, but only after twenty-one days", "any deposits (including interest thereon) in such bank only after 21 days after service of"),
    statute("OBBBA s. 70604, 26 U.S.C. 4475", BANK, MUST, TAX_COLLECTOR, TAX, "collect one per cent from a sender who pays for a remittance in cash or by money order or cashier's check, and pay it over each quarter", "shall collect the amount of the tax imposed under subsection (a) with respect to such transfer from the sender"),
    statute("OBBBA s. 70435, 26 U.S.C. 139L", LENDER, MAY, TAX_COLLECTOR, TAX, "leave a quarter of the interest on a farm real-estate loan out of its income", "Gross income shall not include 25 percent of the interest received by a qualified lender on any qualified real estate loan."),
    statute("OBBBA s. 70203, 26 U.S.C. 6050AA", LENDER, MUST, TAX_COLLECTOR, STATEMENT, "report interest of \$600 or more on a new passenger-vehicle loan", "receives from any individual interest aggregating \$600 or more for any calendar year on a specified passenger vehicle loan"),
    statute("OBBBA s. 70433, 26 U.S.C. 6041(a)", PARTY, MUST, TAX_COLLECTOR, STATEMENT, "report business payments of \$2,000 or more (it was \$600)", "Section 6041(a) is amended by striking ``\$600'' and inserting ``\$2,000''."),
    statute("OBBBA s. 70204, 26 U.S.C. 530A", TRUSTEE, MUST, BENEFICIARY, STATEMENT, "report on a Trump account to the Treasury and to the beneficiary", "The trustee of a Trump account shall make such reports regarding such account to the Secretary and to the beneficiary of the account"),

    // The Securities and Exchange Commission, EDGAR, and the consumer bureau.
    statute("15 U.S.C. 78m(a)", REGISTRANT, MUST, REGULATOR, STATEMENT, "file periodic reports with the Securities and Exchange Commission", "Every issuer of a security registered pursuant to section 78l of this title shall file with the Commission"),
    statute("17 C.F.R. 240.13a-1", REGISTRANT, MUST, REGULATOR, STATEMENT, "file an annual report, Form 10-K for most companies", "shall file an annual report on the appropriate form authorized or prescribed therefor"),
    statute("17 C.F.R. 240.13a-13", REGISTRANT, MUST, REGULATOR, STATEMENT, "file a quarterly report on Form 10-Q", "shall file a quarterly report on Form 10-Q"),
    statute("17 C.F.R. 232.101(a)(1)", REGISTRANT, MUST, REGULATOR, STATEMENT, "file electronically, through EDGAR", "The following filings, including any related correspondence and supplemental information, except as otherwise provided, shall be submitted in"),
    statute("OBBBA s. 30003, 15 U.S.C. 78d", REGULATOR, MUST, TREASURY, DISTRIBUTION, "turn the Securities and Exchange Commission's reserve fund over to the Treasury", "shall be transferred to the general fund of the Treasury"),
    statute("OBBBA s. 30001, 12 U.S.C. 5497(a)", REGULATOR, MUST_NOT, RESERVE_BANK, LIMIT, "take more than 6.5 per cent of the Federal Reserve's operating expenses for the consumer bureau (it was 12)", "is amended by striking ``12'' and inserting ``6.5''."),

    // Form contracts.
    statute("U.C.C. 2-719(3)", DRAFTER, MUST_NOT, ADHERENT, RECOVERY, "shut out consequential damages in a sale of goods where that would be unconscionable", "Consequential damages may be limited or excluded unless the limitation or exclusion is unconscionable."),
]

/** The seats of the Friday filings review, each with the duty its program gives it. */
val firm: Series<Term> = s_[
    seat(COUNSEL, MUST, CLIENT, "set the order of the argument", "Set the argument order for the opposition"),
    seat(OPPOSING_COUNSEL, MUST, COUNSEL, "read the draft the way the other side will", "Read the draft the way Datacorp will"),
    seat(CITE_CHECKER, MUST, COUNSEL, "compare every quotation and citation with its source", "Compare every quotation and citation with its source"),
    seat(FILING_PARALEGAL, MUST, COUNSEL, "check the deadline, the page limit and the e-filing", "Check the deadline, the page limit and the e-filing"),
    seat(EXHIBITS_PARALEGAL, MUST, COUNSEL, "check every exhibit against the index", "Check every exhibit against the index"),
    seat(SERVICE_PARALEGAL, MUST, COUNSEL, "check the service list and the certificate of service", "Check the service list and the certificate of service"),
    seat(MANAGING_PARTNER, MUST_NOT, CLIENT, "let anything be filed or sent until a person signs it off", "Nothing is filed or sent until a person signs it off."),
]
