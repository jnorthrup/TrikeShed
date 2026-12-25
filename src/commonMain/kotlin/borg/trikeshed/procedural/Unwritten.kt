package borg.trikeshed.procedural

import borg.trikeshed.lib.*
import borg.trikeshed.narsese.Modality
import borg.trikeshed.narsese.Modality.*
import borg.trikeshed.procedural.Event.*
import borg.trikeshed.procedural.Relief.*
import borg.trikeshed.procedural.Role.*
import borg.trikeshed.procedural.Subject.*

private fun cause(cite: String, given: Event?, from: Role, to: Role, subject: Subject, text: String, quote: String, authority: Authority = Authority.UNWRITTEN) =
    Term(Framework.CAUSAL, authority, cite, null, from, to, subject, text, quote, given)

private fun law(cite: String, from: Role, force: Modality, to: Role, subject: Subject, text: String, quote: String, given: Event? = null) =
    Term(Framework.DEONTIC, Authority.UNWRITTEN, cite, force, from, to, subject, text, quote, given)

private fun conscience(cite: String, from: Role, force: Modality, to: Role, subject: Subject, text: String, quote: String, relief: Relief? = null, given: Event? = null,
                       authority: Authority = Authority.UNWRITTEN) =
    Term(Framework.EQUITY, authority, cite, force, from, to, subject, text, quote, given, relief)

/** What gives rise to a duty, and how far back the law looks for the cause of a loss. */
val causes: Series<Term> = s_[
    cause("Thompson v. Riggs, 72 U.S. 663 (1866)", DEPOSIT, DEPOSITARY, DEPOSITOR, DEMAND,
        "When money is deposited it becomes the bank's, and the bank becomes the depositor's debtor for that sum.", "the title to the money passes to the bank, and the latter becomes the debtor of the merchant to that amount"),
    cause("Modern Money Mechanics (1994), p. 7", LOAN, DEPOSITARY, DEPOSITOR, DEMAND,
        "When a bank lends, it credits the borrower's account, so the loan makes a new deposit that the bank owes.", "crediting the borrower's deposit account", Authority.BOOKLET),
    cause("3 Blackstone, Commentaries 162 (1768)", OVERPAYMENT, PARTY, PARTY, RESTITUTION,
        "When someone receives money that belongs to another, the law treats it as a promise to give it back.", "implies that the person so receiving promised and undertook to account for it to the true proprietor"),
    cause("Dartmouth College v. Woodward, 17 U.S. 518 (1819)", CHARTERING, SOVEREIGN, GRANTEE, GRANT,
        "When a charter is granted, it is a contract between the one who grants it and the corporation.", "A grant of corporate powers and privileges is as much a contract, as a grant of land."),
    cause("Gibson, Suits in Chancery s. 57 (2d ed. 1907)", TRUST_ACCEPTED, FIDUCIARY, BENEFICIARY, LOYALTY,
        "When someone takes on a trust, the property is only theirs to manage, for the one it is meant to benefit.", "the trustee is considered as a mere manager of the trust property for the benefit of the beneficiary"),
    cause("Black's Law Dictionary (6th ed. 1990), causa proxima", null, PARTY, PARTY, CAUSATION,
        "The law looks to the near cause of a loss, not to a remote one.", "The immediate (or direct), not the remote, cause, is looked at, or considered."),
    cause("Hadley v. Baxendale, 9 Ex. 341 (1854)", BREACH, PARTY, PARTY, CAUSATION,
        "A loss that follows from the breach itself, in the usual course of things, is a direct loss.", "either arising naturally, i.e., according to the usual course of things, from such breach of contract itself"),
    cause("Black's Law Dictionary (6th ed. 1990), damages", BREACH, PARTY, PARTY, CAUSATION,
        "A loss that follows only from a later result of the breach is a consequential loss.", "does not flow directly and immediately from the act of the party, but only from some of the consequences or results of such act"),
    cause("Buraczynski v. Eyring, 919 S.W.2d 314 (Tenn. 1996)", ADHESION, DRAFTER, ADHERENT, UNCONSCIONABILITY,
        "A standard form offered take it or leave it, with no realistic chance to bargain and no other way to get the thing, is a contract of adhesion.",
        "without affording the consumer a realistic opportunity to bargain and under such conditions that the consumer cannot obtain the desired product or service except by acquiescing to the form of the contract"),
    cause("Matlock v. Simpson, 902 S.W.2d 384 (Tenn. 1995), in Lewis v. Lewis, No. E2014-00105-COA-R3-CV (Tenn. Ct. App. 2015)", BENEFIT, DOMINANT_PARTY, WEAKER_PARTY, UNDUE_INFLUENCE,
        "When a confidential relationship is followed by a dealing that benefits the dominant party, undue influence is presumed.",
        "a presumption of undue influence arises when there is a confidential relationship followed by a transaction in which the dominant party receives a benefit from the other party"),
]

/** Strict rules that no legislature made: the common law as Blackstone and the courts state it. */
val unwritten: Series<Term> = s_[
    law("3 Blackstone, Commentaries 154 (1768)", DEBTOR, MUST, CREDITOR, PAYMENT, "pay the sum promised, as it was promised",
        "to compel the performance of the contract and recover the specifical sum due"),
    law("Citizens Bank of Maryland v. Strumpf, 516 U.S. 16 (1995)", DEPOSITARY, MUST, DEPOSITOR, DEMAND, "keep its promise to pay, because an account is nothing more than that promise",
        "it consists of nothing more or less than a promise to pay, from the bank to the depositor"),
    law("3 Blackstone, Commentaries 162 (1768)", PARTY, MUST, PARTY, RESTITUTION, "give back money received that belongs to the other",
        "implies that the person so receiving promised and undertook to account for it to the true proprietor", OVERPAYMENT),
    law("3 Blackstone, Commentaries 161 (1768)", PARTY, MUST, PARTY, COMPENSATION, "pay as much as the work is worth",
        "the law implies that I undertook, or assumed to pay him so much as his labour deserved", WORK),
    law("Miller v. Race, 1 Burr. 452 (1758)", MAKER, MUST, HOLDER, TRANSFER, "honor a bank note in the hands of whoever took it honestly",
        "treated as money, as cash, in the ordinary course and transaction of business, by the general consent of mankind"),
    law("Dartmouth College v. Woodward, 17 U.S. 518 (1819)", SOVEREIGN, MUST, GRANTEE, GRANT, "keep its grant as made, for as long as it was made",
        "A grant of corporate powers and privileges is as much a contract, as a grant of land."),
    law("Dartmouth College v. Woodward, 17 U.S. 518 (1819)", SOVEREIGN, MUST_NOT, GRANTEE, GRANT, "take back or cut down what it granted while the grant lasts",
        "A grant of corporate powers and privileges is as much a contract, as a grant of land."),
    law("Charles River Bridge v. Warren Bridge, 36 U.S. 420 (1837)", GRANTEE, MUST, SOVEREIGN, CONSTRUCTION, "have doubtful words of its charter read in favor of the public",
        "any ambiguity in the terms of the contract, must operate against the adventurers, and in favor of the public"),
    law("Bagg's Case, 11 Co. Rep. 93b (1615)", SOVEREIGN, MUST, PARTY, HEARING, "give warning and hear the answer before taking away what was granted",
        "he was not reasonably warned, such removal is void, and shall not bind the party"),
    law("McCulloch v. Maryland, 17 U.S. 316 (1819)", STATE, MUST_NOT, BANK, TAX, "tax or burden the bank the United States chartered",
        "the states have no power, by taxation or otherwise, to retard, impede, burden, or in any manner control, the operations of the constitutional laws enacted by congress"),
    law("2 Blackstone, Commentaries 380 (1766)", DRAFTER, MUST, ADHERENT, CONSTRUCTION, "have doubtful words of the contract read in favor of the other side",
        "That the deed be taken most strongly against him that is the agent or contractor, and in favour of the other party."),
    law("Mastrobuono v. Shearson Lehman Hutton, 514 U.S. 52 (1995)", DRAFTER, MUST_NOT, ADHERENT, CONSTRUCTION, "claim the benefit of the doubt when the form is ambiguous",
        "drafted an ambiguous document, and they cannot now claim the benefit of the doubt"),
    law("Gibson, Suits in Chancery s. 1176 (2d ed. 1907)", SOLICITOR, MUST, CLIENT, LOYALTY, "act with the utmost good faith",
        "He is required to exhibit the utmost good faith in all his dealings with his client"),
]

/** Equity: what conscience adds to the strict rule, the relief it gives, and the line it may not cross. */
val equity: Series<Term> = s_[
    conscience("Buraczynski v. Eyring, 919 S.W.2d 314 (Tenn. 1996)", DRAFTER, MUST_NOT, ADHERENT, UNCONSCIONABILITY, "use the form to oppress the weaker side or to limit its own liability",
        "Courts will not enforce adhesion contracts which are oppressive to the weaker party or which serve to limit the obligations and liability of the stronger party", NON_ENFORCEMENT, ADHESION),
    conscience("Earl of Chesterfield v. Janssen (1751), in Hume v. United States, 132 U.S. 406 (1889)", DRAFTER, MUST_NOT, ADHERENT, UNCONSCIONABILITY, "hold the other to a bargain that no one in his senses would make and no honest man would accept",
        "such as no man in his senses and not under delusion would make on the one hand, and as no honest and fair man would accept on the other", RESCISSION),
    conscience("Carnival Cruise Lines v. Shute, 499 U.S. 585 (1991)", DRAFTER, MUST, ADHERENT, UNCONSCIONABILITY, "have the terms of the form tested for fundamental fairness",
        "forum-selection clauses contained in form passage contracts are subject to judicial scrutiny for fundamental fairness", NON_ENFORCEMENT),
    conscience("Wood v. Dummer, 30 F. Cas. 435 (1824), Story", CORPORATION, MUST, CREDITOR, PAYMENT, "hold its capital stock in trust to pay its debts",
        "the charters of our banks make the capital stock a trust fund for the payment of all the debts of the corporation", TRACING),
    conscience("Wood v. Dummer, 30 F. Cas. 435 (1824), Story", STOCKHOLDER, MUST_NOT, CREDITOR, PRIORITY, "take any of the capital until the creditors are paid",
        "the stockholders have no rights, until all the other creditors are satisfied", TRACING),
    conscience("Pomeroy, Equity Jurisprudence s. 405 (1905)", CREDITOR, MUST, CREDITOR, EQUALITY, "share equally with creditors of the same rank", "EQUALITY IS EQUITY", RATABLE_PAYMENT, INSOLVENCY),
    conscience("Lewis v. Lewis, No. E2014-00105-COA-R3-CV (Tenn. Ct. App. 2015)", DOMINANT_PARTY, MUST, WEAKER_PARTY, UNDUE_INFLUENCE, "prove by clear and convincing evidence that the dealing was fair",
        "the burden of proof shifts to the dominant party to rebut the presumption by clear and convincing evidence of the fairness of the transaction", given = BENEFIT),
    conscience("Pomeroy, Equity Jurisprudence s. 955 (1905)", DOMINANT_PARTY, MUST_NOT, WEAKER_PARTY, UNDUE_INFLUENCE, "hold the other to a dealing that undue influence brought about",
        "any contract obtained or other transaction accomplished by its means is voidable, and is set aside", RESCISSION, BENEFIT),
    conscience("Pomeroy, Equity Jurisprudence s. 1053 (1905)", DOMINANT_PARTY, MUST_NOT, WEAKER_PARTY, UNDUE_INFLUENCE, "keep what undue influence brought",
        "through undue influence, duress, taking advantage of one's weakness or necessities, or through any other similar means or under any other similar circumstances which render it unconscientious for the holder of the legal title to retain and enjoy the beneficial interest, equity impresses a constructive trust on the property thus acquired",
        CONSTRUCTIVE_TRUST, BENEFIT),
    conscience("Keech v. Sandford (1726)", FIDUCIARY, MUST_NOT, BENEFICIARY, LOYALTY, "keep what came by way of the trust",
        "the trustee is the only person of all mankind who might not have the lease", CONSTRUCTIVE_TRUST),
    conscience("Gibson, Suits in Chancery s. 57 (2d ed. 1907)", FIDUCIARY, MUST, BENEFICIARY, LOYALTY, "manage the trust property for the beneficiary alone, and answer for every breach",
        "liable to the beneficiary for any and every breach of the trust", ACCOUNTING),
    conscience("Walker v. Symonds, 3 Swans. 1 (1818), Eldon", FIDUCIARY, MUST, BENEFICIARY, ACCOUNT, "say accurately what was done with the fund",
        "accurate information of the disposition of the trust-fund", ACCOUNTING),
    conscience("Moses v. Macferlan, 2 Burr. 1005 (1760), Mansfield", PARTY, MUST, PARTY, RESTITUTION, "refund what natural justice forbids keeping",
        "If the Defendant be under an Obligation, from the Ties of natural Justice, to refund; the Law implies a Debt", REFUND, OVERPAYMENT),
    conscience("Pomeroy, Equity Jurisprudence s. 385 (1905)", COMPLAINANT, MUST, DEFENDANT, CONSCIENCE, "do equity in the same matter before asking for it", "HE WHO SEEKS EQUITY MUST DO EQUITY", RELIEF_REFUSED),
    conscience("Pomeroy, Equity Jurisprudence s. 397 (1905)", COMPLAINANT, MUST, DEFENDANT, CONSCIENCE, "come with clean hands in the matter sued on", "HE WHO COMES INTO EQUITY MUST COME WITH CLEAN HANDS", RELIEF_REFUSED),
    conscience("Pomeroy, Equity Jurisprudence s. 378 (1905)", COURT, MUST, SUITOR, CONSCIENCE, "look to what was meant rather than to the form", "EQUITY LOOKS TO THE INTENT RATHER THAN TO THE FORM"),
    conscience("Pomeroy, Equity Jurisprudence s. 364 (1905)", COURT, MUST, SUITOR, REMEDY, "treat as done what ought to have been done", "Equity regards as done what ought to be done", SPECIFIC_PERFORMANCE),
    conscience("Pomeroy, Equity Jurisprudence s. 423 (1905)", COURT, MUST_NOT, SUITOR, REMEDY, "leave a wrong without a remedy", "EQUITY WILL NOT SUFFER A WRONG WITHOUT A REMEDY", INJUNCTION),
    conscience("Gibson, Suits in Chancery s. 60 (2d ed. 1907)", COURT, MUST, SUITOR, HEARING, "hear a party before deciding against that party", "no man can be proceeded against in Court without notice", HEARING_FIRST),
    conscience("Gibson, Suits in Chancery s. 44 (2d ed. 1907)", COURT, MUST, SUITOR, CONSCIENCE, "give the benefit of the doubt where an act can be read kindly", "it will be presumed that he intended to do right rather than wrong"),
    conscience("Hedges v. Dixon County, 150 U.S. 182 (1893)", COURT, MUST_NOT, SUITOR, REVIEW, "set aside a statute or the constitution in the name of equity",
        "Courts of equity can no more disregard statutory and constitutional requirements and provisions than can courts of law."),
    conscience("10 Del. C. s. 341", COURT, MUST, SUITOR, FORUM, "hear a matter of equity in the Court of Chancery, if in Delaware", "The Court of Chancery shall have jurisdiction to hear and determine all matters and causes in equity.", authority = Authority.STATUTE),
    conscience("10 Del. C. s. 342", COURT, MUST_NOT, SUITOR, FORUM, "hear it in the Delaware Court of Chancery when a court of law can give a sufficient remedy",
        "shall not have jurisdiction to determine any matter wherein sufficient remedy may be had by common law, or statute, before any other court", authority = Authority.STATUTE),
    conscience("N.Y. C.P.L.R. 103(a)", COURT, MUST, SUITOR, FORUM, "hear law and equity in one civil action, if in New York", "There is only one form of civil action.", authority = Authority.STATUTE),
]
