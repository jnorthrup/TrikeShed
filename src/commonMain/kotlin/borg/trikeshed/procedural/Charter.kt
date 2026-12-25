package borg.trikeshed.procedural

import borg.trikeshed.lib.*
import borg.trikeshed.narsese.Modality
import borg.trikeshed.narsese.Modality.*
import borg.trikeshed.procedural.Event.*
import borg.trikeshed.procedural.Role.*
import borg.trikeshed.procedural.Subject.*

private fun act(section: String, from: Role, force: Modality, to: Role, subject: Subject, text: String, quote: String, given: Event? = null) =
    Term(Framework.DEONTIC, Authority.CHARTER, "Bank of the United States Act 1816, s. $section", force, from, to, subject, text, quote, given)

/**
 * The charter of the Bank of the United States, "An Act to incorporate the subscribers to the Bank of the United States",
 * April 10, 1816, 3 Stat. 266: the one in force in 1820, and expired by its own seventh section on March 3, 1836. Every section
 * and every fundamental article of section 11 has a row; the act itself, whole, is docs/cgifclif/charter/act-1816-04-10.txt.
 */
val charter: Series<Term> = s_[
    act("1", SOVEREIGN, MUST, COMPANY, SHARES, "subscribe and pay for 70,000 of the 350,000 shares", "part of the capital of the said bank, shall be subscribed and paid for by the United States"),
    act("1", SUBSCRIBER, MUST, COMPANY, SHARES, "pay for the shares subscribed", "shall be subscribed and paid for by individuals, companies, or corporations"),

    act("2", COMMISSIONER, MUST, SUBSCRIBER, SERVICE, "keep the subscriptions open for twenty days", "for the term of twenty days, exclusive of Sundays"),
    act("2", COMMISSIONER, MUST, SECRETARY, STATEMENT, "send a copy of the subscriptions", "one of which they shall send to the Secretary of the Treasury"),
    act("2", COMMISSIONER, MUST, SUBSCRIBER, LIMIT, "take the excess from the largest subscriptions first", "shall deduct the amount of such excess from the largest subscriptions", OVERSUBSCRIPTION),
    act("2", COMMISSIONER, MUST, SUBSCRIBER, ACCOUNT, "send lists that show the shares each one has", "that the subscribers may thereby ascertain the number of shares to them respectively apportioned as aforesaid", OVERSUBSCRIPTION),

    act("3", SUBSCRIBER, MUST_NOT, COMPANY, LIMIT, "take more than 3,000 shares", "not exceeding three thousand shares"),
    act("3", SUBSCRIBER, MUST, COMPANY, MEDIUM, "pay in gold or silver coin, or in part with the funded debt of the United States", "in like gold or silver coin, or in the funded debt of the United States contracted at the time of the subscriptions respectively"),
    act("3", SUBSCRIBER, MUST, COMPANY, SHARES, "pay on subscribing, after six months and after twelve", "the payments of the said subscriptions shall be made and completed by the subscribers, respectively, at the times and in the manner following"),

    act("4", SUBSCRIBER, MUST, COMMISSIONER, SERVICE, "hand over the coin and the debt certificates, with a power to transfer them", "together with a power of attorney, authorizing the said commissioners"),
    act("4", COMMISSIONER, MUST, SUBSCRIBER, RESTITUTION, "give back whatever was paid beyond the price of the shares allotted", "return the surplus thereof, on application for the same, to the subscribers lawfully entitled thereto", OVERPAYMENT),
    act("4", COMMISSIONER, MUST, COMPANY, CUSTODY, "keep the coin and certificates safe and deliver the very same", "in some place of secure and safe keeping"),
    act("4", COMPANY, MUST, COMMISSIONER, COMPENSATION, "pay reasonably for the service and its expenses", "shall receive a reasonable compensation for their services respectively", WORK),

    act("5", PUBLIC_DEBTOR, MAY, PUBLIC_CREDITOR, PRINCIPAL, "redeem the funded debt at the agreed rates", "it shall be lawful for the United States to pay and redeem the funded debt subscribed to the capital of the said bank at the rates aforesaid"),
    act("5", BANK, MUST_NOT, SOVEREIGN, BUSINESS, "sell more than two million dollars of the public debt in a year", "they shall not sell more thereof than the sum of two millions of dollars in any one year", DEBT_SALE),
    act("5", BANK, MUST, SECRETARY, STATEMENT, "offer the debt to the United States first, for fifteen days", "offering the same to the United States for the period of fifteen days, at least, at the current price", DEBT_SALE),

    act("6", SECRETARY, MUST, COMPANY, SHARES, "subscribe seven million dollars for the United States", "the Secretary of the Treasury shall subscribe, or cause to be subscribed, on behalf of the United States"),
    act("6", PUBLIC_DEBTOR, MUST, PUBLIC_CREDITOR, INTEREST, "pay the interest on its stock every quarter", "the said interest shall be payable quarterly"),

    act("7", SOVEREIGN, MUST, GRANTEE, TERM, "let the corporation continue until March 3, 1836", "shall so continue until the third day of March, in the year one thousand eight hundred and thirty-six"),
    act("7", GRANTEE, MAY, PARTY, CAPACITY, "sue and be sued, and hold and sell property, in its own name", "to sue and be sued, plead and be impleaded, answer and be answered, defend and be defended"),
    act("7", GRANTEE, MUST_NOT, SOVEREIGN, LIMIT, "hold more than fifty-five million dollars of property", "not exceeding, in the whole, fifty-five millions of dollars"),
    act("7", GRANTEE, MUST_NOT, SOVEREIGN, GOVERNANCE, "make by-laws contrary to its constitution or to the laws of the United States", "not being contrary to the Constitution thereof, or to the laws of the United States"),

    act("8", SOVEREIGN, MAY, COMPANY, ELECTION, "appoint five of the twenty-five directors", "five of whom, being stockholders, shall be annually appointed by the President of the United States"),
    act("8", STOCKHOLDER, MAY, COMPANY, ELECTION, "elect the other twenty directors each January", "twenty of whom shall be annually elected at the banking house in the city of Philadelphia"),
    act("8", DIRECTOR, MUST_NOT, COMPANY, OFFICE, "be a director of any other bank", "being a director in the bank of the United States, or any of its branches, shall be a director of any other bank"),
    act("8", DIRECTOR, MUST, COMPANY, ELECTION, "elect one of their number president each year", "shall proceed to elect one of the directors to be president of the corporation"),
    act("8", SOVEREIGN, MAY, DIRECTOR, OFFICE, "remove the directors it appointed, and only those", "the President of the United States alone shall have power to remove any of the directors appointed by him as aforesaid"),

    act("9", COMMISSIONER, MUST, SUBSCRIBER, MEETING, "announce the first election at least thirty days ahead", "at the distance of at least thirty days from the time of such notification"),

    act("10", DIRECTOR, MAY, COMPANY, OFFICE, "appoint the officers, clerks and servants the business needs", "shall have power to appoint such officers, clerks, and servants, under them as shall be necessary"),
    act("10", COMPANY, MUST, OFFICER, COMPENSATION, "pay what the services are reasonably worth", "to allow them such compensation for their services, respectively, as shall be reasonable", WORK),

    act("11 art. 1", STOCKHOLDER, MUST_NOT, COMPANY, ELECTION, "cast more than thirty votes", "shall be entitled to a greater number than thirty votes"),
    act("11 art. 2", DIRECTOR, MUST_NOT, COMPANY, OFFICE, "serve more than three years out of four in a row", "no director shall hold his office more than three years out of four in succession"),
    act("11 art. 3", DIRECTOR, MUST_NOT, COMPANY, COMPENSATION, "take any pay or profit from the office", "nor shall a director be entitled to any emoluments"),
    act("11 art. 4", DIRECTOR, MUST_NOT, COMPANY, MEETING, "do business with fewer than seven directors present", "Not less than seven directors shall constitute a board for the transaction of business"),
    act("11 art. 5", STOCKHOLDER, MAY, DIRECTOR, MEETING, "call a general meeting, when sixty of them hold a thousand shares", "shall have power at any time to call a general meeting of the stockholders"),
    act("11 art. 6", CASHIER, MUST, COMPANY, BOND, "give a bond of at least fifty thousand dollars before starting", "in a sum not less than fifty thousand dollars"),
    act("11 art. 6", CASHIER, MUST, COMPANY, LOYALTY, "perform the duties faithfully", "the faithful performance of his duties to the corporation"),
    act("11 art. 7", BANK, MUST_NOT, SOVEREIGN, BUSINESS, "hold land beyond its own needs and what secured its debts", "shall be only such as shall be requisite for its immediate accommodation"),
    act("11 art. 8", BANK, MUST_NOT, CREDITOR, DEBT_LIMIT, "owe more than thirty-five million dollars beyond its deposits", "shall not exceed the sum of thirty-five millions of dollars"),
    act("11 art. 8", DIRECTOR, MUST, CREDITOR, PENALTY, "answer personally for the excess", "shall be liable for the same in their natural and private capacities", EXCESS_DEBT),
    act("11 art. 8", BANK, MUST, CREDITOR, PAYMENT, "pay the excess as well as its directors", "this provision shall not be construed to exempt the said corporation", EXCESS_DEBT),
    act("11 art. 8", DIRECTOR, MAY, STOCKHOLDER, ACCOUNT, "be cleared by prompt notice of absence or dissent", "by forthwith giving notice of the fact, and of their absence or dissent", EXCESS_DEBT),
    act("11 art. 9", BANK, MUST_NOT, SOVEREIGN, BUSINESS, "trade in anything but bills of exchange, bullion and forfeited pledges", "deal or trade in any thing except bills of exchange, gold or silver bullion"),
    act("11 art. 9", BANK, MUST_NOT, SOVEREIGN, BUSINESS, "buy any public debt", "It shall not be at liberty to purchase any public debt whatsoever"),
    act("11 art. 9", LENDER, MUST_NOT, BORROWER, RATE, "take more than six per cent a year on a loan", "nor shall it take more than at the rate of six per centum per annum for or upon its loans or discounts"),
    act("11 art. 10", BANK, MUST_NOT, SOVEREIGN, LENDING_LIMIT, "lend the United States over \$500,000, or a state over \$50,000, unless a law allows it", "to an amount exceeding five hundred thousand dollars"),
    act("11 art. 11", STOCKHOLDER, MAY, COMPANY, TRANSFER, "assign the stock to another", "The stock of the said corporation shall be assignable and transferable"),
    act("11 art. 12", MAKER, MUST, HOLDER, PAYMENT, "stand bound by its notes as any private person would", "shall be binding and obligatory upon the same, in like manner, and with like force and effect, as upon any private person or persons"),
    act("11 art. 12", MAKER, MUST, HOLDER, TRANSFER, "honor its bearer notes in the hands of whoever holds them", "those which are payable to bearer shall be assignable and negotiable by delivery only"),
    act("11 art. 12", HOLDER, MAY, MAKER, REMEDY, "sue on an assigned bill without joining whoever assigned it", "to maintain an action thereupon in his, her, or their own name or names"),
    act("11 art. 12", MAKER, MUST, HOLDER, NOTE_ISSUE, "make its notes payable on demand", "shall be made payable on demand"),
    act("11 art. 13", DIRECTOR, MUST, STOCKHOLDER, DISTRIBUTION, "pay dividends out of profits every half year", "Half yearly dividends shall be made of so much of the profits of the bank as shall appear to the directors advisable"),
    act("11 art. 13", DIRECTOR, MUST, STOCKHOLDER, STATEMENT, "lay an exact statement of unpaid debts and surplus before them every three years", "an exact and particular statement of the debts which shall have remained unpaid"),
    act("11 art. 13", SUBSCRIBER, MUST, COMPANY, PENALTY, "lose the dividend for as long as the payment is late", "the party failing shall lose the benefit of any dividend", DEFAULT),
    act("11 art. 14", DIRECTOR, MUST, SOVEREIGN, SERVICE, "open an office in the District of Columbia when a law requires it", "shall establish a competent office of discount and deposit in the District of Columbia"),
    act("11 art. 15", BANK, MUST, SECRETARY, STATEMENT, "send statements of its stock, debts, deposits, notes and coin, as often as weekly", "with statements of the amount of the capital stock of the said corporation and of the debts due to the same"),
    act("11 art. 15", SECRETARY, MUST_NOT, DEPOSITOR, PRIVACY, "inspect a private person's account", "this shall not be construed to imply a right of inspecting the account of any private individual or individuals with the bank"),
    act("11 art. 16", STOCKHOLDER, MUST_NOT, COMPANY, ELECTION, "vote for directors without being a citizen", "No stockholder, unless he be a citizen of the United States, shall vote in the choice of directors"),
    act("11 art. 17", MAKER, MUST_NOT, HOLDER, NOTE_ISSUE, "issue a note for less than five dollars", "No note shall be issued of less amount than five dollars"),

    act("12", OFFICER, MUST, SOVEREIGN, PENALTY, "forfeit three times the value of the goods, half of it to the informer", "shall forfeit and lose treble the value of the goods", FORBIDDEN_TRADE),
    act("13", OFFICER, MUST, SOVEREIGN, PENALTY, "forfeit three times the sum lent, a fifth of it to the informer", "treble the value or amount of the sum or sums which have been so unlawfully advanced or lent", FORBIDDEN_LOAN),
    act("14", TAX_COLLECTOR, MUST, HOLDER, MEDIUM, "take the bank's demand notes in every payment to the United States", "shall be receivable in all payments to the United States"),
    act("15", BANK, MUST, SOVEREIGN, SERVICE, "move the public funds and pay the public creditors without charge", "without charging commissions or claiming allowance on account of difference of exchange"),
    act("16", SECRETARY, MUST, BANK, SERVICE, "keep the public money in the bank unless an order says otherwise", "shall be made in said bank or branches thereof, unless the Secretary of the Treasury shall at any time otherwise order and direct"),
    act("16", SECRETARY, MUST, LEGISLATURE, STATEMENT, "give Congress the reasons at once for keeping it anywhere else", "the reasons of such order or direction"),

    act("17", DEPOSITARY, MUST, DEPOSITOR, DEMAND, "pay the money deposited whenever it is asked for", "refuse to pay on demand any moneys received in said bank, or in any of its offices aforesaid, on deposit, to the person or persons entitled to receive the same"),
    act("17", MAKER, MUST, HOLDER, DEMAND, "pay its notes whenever they are presented, as they promise", "refuse or neglect to pay on demand any bill, note or obligation issued by the corporation, according to the contract, promise or undertaking therein expressed"),
    act("17", BANK, MUST, CREDITOR, MEDIUM, "pay in gold and silver", "shall not at any time suspend or refuse payment in gold and silver, of any of its notes, bills or obligations"),
    act("17", BANK, MUST, CREDITOR, PENALTY, "pay twelve per cent a year from the demand until it pays", "at the rate of twelve per centum per annum from the time of such demand as aforesaid", REFUSAL),
    act("17", LEGISLATURE, MAY, CREDITOR, REMEDY, "give any court of law or equity power to enforce the debt", "vesting jurisdiction for that purpose in any courts, either of law or equity"),

    act("18", PARTY, MUST_NOT, MAKER, FORGERY, "forge its notes or checks, or knowingly pass a forged one", "shall be deemed and adjudged guilty of felony"),
    act("19", PARTY, MUST_NOT, MAKER, FORGERY, "keep a plate or paper meant for forging its notes", "with intent to use such plate"),
    act("20", BANK, MUST, SOVEREIGN, BONUS, "pay \$1,500,000 for its privileges, in three payments", "the sum of one million and five hundred thousand dollars, in three equal payments"),
    act("21", SOVEREIGN, MUST_NOT, GRANTEE, EXCLUSIVITY, "charter another bank while this one lasts", "no other bank shall be established by any future law of the United States during the continuance of the corporation hereby created"),
    act("21", GRANTEE, MAY, CREDITOR, CAPACITY, "use its name for two years after the term, only to settle its affairs", "for the final settlement and liquidation of the affairs and accounts of the corporation"),
    act("22", LEGISLATURE, MAY, GRANTEE, FORFEITURE, "declare the act void", "declare, by law, this act null and void", NOT_OPENED),
    act("23", GRANTEE, MUST, SOVEREIGN, INSPECTION, "open its books to a committee of either house of Congress", "to inspect the books, and to examine into the proceedings of the corporation hereby created"),
    act("23", SOVEREIGN, MAY, GRANTEE, FORFEITURE, "sue to have the charter forfeited", "to pronounce and adjudge that the said charter is forfeited and annulled", CHARTER_VIOLATION),
    act("23", SOVEREIGN, MUST, GRANTEE, HEARING, "call it to answer first, and have a jury try every disputed fact", "Every issue of fact which may be joined between the United States and the corporation aforesaid, shall be tried by a jury", CHARTER_VIOLATION),
]
