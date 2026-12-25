package borg.trikeshed.procedural

import borg.trikeshed.lib.*
import borg.trikeshed.procedural.Role.*
import borg.trikeshed.procedural.Subject.*

/** A side of a balance sheet. */
enum class Side { ASSET, LIABILITY }

/** One entry of a T-account: on whose [sheet], which [side], and by how many dollars it moves. */
class Posting(val sheet: Role, val side: Side, val item: String, val amount: Int)

private fun Role.asset(item: String, amount: Int) = Posting(this, Side.ASSET, item, amount)
private fun Role.liability(item: String, amount: Int) = Posting(this, Side.LIABILITY, item, amount)

/**
 * A numbered illustration of the booklet: the [cause], in our words, and the balance sheets it moves, in its figures. Every
 * dollar owed on one side is owned on the other, so each sheet's assets move by exactly what its liabilities do. Where it
 * [position] is set, the sheet shows how things stand and nothing moves.
 */
class Illustration(val number: Int, val page: Int, val cause: String, val postings: Series<Posting>, val position: Boolean = false) {
    fun sum(sheet: Role, side: Side, item: (String) -> Boolean): Int = postings.view.sumOf { if (it.sheet == sheet && it.side == side && item(it.item.lowercase())) it.amount else 0 }

    /** What the banks' reserves, as a whole, move by; a clearing balance is held apart from them. */
    val reserves: Int get() = if (position) 0 else sum(MEMBER_BANK, Side.ASSET) { ("reserve" in it || "vault cash" in it) && "clearing" !in it }

    /** What the deposits at the banks, as a whole, move by. */
    val deposits: Int get() = if (position) 0 else sum(MEMBER_BANK, Side.LIABILITY) { "deposit" in it }
}

/** One round of expansion: the reserves [required], the [excess] still free to lend on, and the [deposits] so far, in dollars. */
class Expansion(val stage: Int, val required: Double, val excess: Double, val deposits: Double)

/**
 * The booklet's page 11: new [reserves] deposited in a bank, lent on round by round against a requirement of [ratio], which has
 * to be more than nothing. With none, as since 2020, no arithmetic stops it: a bank lends for as long as it can redeem what its
 * depositors draw out (page 3).
 */
fun expansion(reserves: Double, ratio: Double, stages: Int): Series<Expansion> {
    require(ratio > 0.0 && ratio <= 1.0) { "a reserve requirement of $ratio sets no limit to work out" }
    var deposits = reserves
    val out = Array(stages + 1) { stage ->
        if (stage > 0) deposits += reserves - deposits * ratio
        Expansion(stage, deposits * ratio, reserves - deposits * ratio, deposits)
    }
    return out.size j { i: Int -> out[i] }
}

private fun statement(page: Int, from: Role, to: Role, subject: Subject, text: String) =
    Term(Framework.CAUSAL, Authority.BOOKLET, "Modern Money Mechanics (1994), p. $page", null, from, to, subject, text, "")

/**
 * Modern Money Mechanics, Federal Reserve Bank of Chicago, the February 1994 printing of the June 1992 revision: what each page
 * says moves money, in our words, for the booklet is in copyright. It explains and binds nobody.
 */
val moneyMechanics: Series<Term> = s_[
    statement(2, RESERVE_BANK, MEMBER_BANK, DUTY, "The booklet shows money as if it moved like a machine; it says itself that it does not, and that no one action has a sure effect on the quantity of money."),
    statement(2, MEMBER_BANK, DEPOSITOR, DEMAND, "Money is currency and checking deposits in the hands of the public; a dollar of either turns into the other on request."),
    statement(2, MEMBER_BANK, DEPOSITOR, DEMAND, "When a depositor takes out cash, deposits fall and currency in the hands of the public rises by the same sum."),
    statement(3, MEMBER_BANK, DEPOSITOR, MEDIUM, "Paper money and deposits are worth nothing as goods; they are taken because people trust they can trade them on for goods."),
    statement(3, RESERVE_BANK, PARTY, MEDIUM, "When money grows faster than the goods there are to buy, prices rise; when it grows more slowly, prices fall or workers and factories stand idle."),
    statement(3, MEMBER_BANK, DEPOSITOR, DEMAND, "What banks owe on checking accounts is money, so banks create money when they take deposits and when they lend."),
    statement(3, MEMBER_BANK, BORROWER, PRINCIPAL, "When a bank lends, it writes the sum into the borrower's account, and that new deposit is new money."),
    statement(3, MEMBER_BANK, DEPOSITOR, RESERVE, "With no reserve requirement, banks can go on lending for as long as they keep enough currency to pay whoever wants to withdraw."),
    statement(3, DEPOSITARY, DEPOSITOR, CUSTODY, "Goldsmiths first kept gold for safety and gave receipts, and people found it easier to pay with the receipts than with the gold."),
    statement(3, MAKER, BORROWER, NOTE_ISSUE, "Bankers then lent by handing out their own promises to pay, bank notes, so more notes went out than there was gold in the vault."),
    statement(3, MAKER, HOLDER, DEMAND, "A banker needed only enough gold to redeem the notes that were presented at any one time."),
    statement(3, MEMBER_BANK, DEPOSITOR, DEMAND, "A checking deposit is the modern form of the bank note: a book entry in place of a printed promise."),
    statement(4, MEMBER_BANK, DEPOSITOR, DEMAND, "A bank can lend only as much as leaves it ready to turn deposits into currency on demand and to pay checks presented by other banks."),
    statement(4, MEMBER_BANK, RESERVE_BANK, RESERVE, "The law made banks hold a share of their deposits as reserves, in vault cash or on account at a Reserve Bank."),
    statement(4, RESERVE_BANK, MEMBER_BANK, DEMAND, "Bank reserves are mostly what the Reserve Banks owe: a bank's reserve account is its own deposit there."),
    statement(4, RESERVE_BANK, MEMBER_BANK, RESERVE, "The central bank controls how many reserves there are, mainly by buying and selling government securities."),
    statement(4, RESERVE_BANK, MEMBER_BANK, LENDING_LIMIT, "Banks can also borrow reserves for a time from a Reserve Bank, at its discount window."),
    statement(5, MEMBER_BANK, PARTY, ACCOUNT, "Every transaction makes at least two entries, so that assets always equal liabilities."),
    statement(6, RESERVE_BANK, PARTY, BUSINESS, "When a Reserve Bank buys securities it pays by adding to a bank's reserve account, so it creates the reserves it pays with."),
    statement(6, MEMBER_BANK, DEPOSITOR, RESERVE, "At a ten per cent requirement, a new deposit ties up a tenth of the reserves that came with it, and the rest can be lent on."),
    statement(8, MEMBER_BANK, BORROWER, PRINCIPAL, "A lending bank does not expect to keep the deposit it creates: the borrower's checks carry it, and its reserves, to other banks."),
    statement(8, MEMBER_BANK, DEPOSITOR, RESERVE, "Money lent on moves from bank to bank, but the deposits and the reserves stay somewhere in the banking system."),
    statement(8, MEMBER_BANK, DEPOSITOR, RESERVE, "At a ten per cent requirement, the most deposits that new reserves can support is ten times the reserves."),
    statement(8, MEMBER_BANK, PARTY, BUSINESS, "A bank that buys securities creates a deposit for the seller, just as a loan does for a borrower."),
    statement(12, RESERVE_BANK, MEMBER_BANK, RESERVE, "When a Reserve Bank sells securities, reserves and deposits shrink, by up to ten times the sale at a ten per cent requirement."),
    statement(12, MEMBER_BANK, RESERVE_BANK, RESERVE, "A bank left short of reserves must sell securities, call in loans or borrow, and that passes the shortage on to other banks."),
    statement(14, RESERVE_BANK, MEMBER_BANK, RESERVE, "Bank reserves also move when currency, the Treasury's balance, checks being collected, gold or foreign deposits move, and the Reserve Bank can offset them."),
    statement(16, MEMBER_BANK, RESERVE_BANK, RESERVE, "When the public wants more currency, banks buy it with their reserves, so the system loses reserves dollar for dollar."),
    statement(16, TREASURY, HOLDER, MEDIUM, "Coins are what the Treasury owes; Federal Reserve notes are what the Reserve Banks owe."),
    statement(16, RESERVE_BANK, MEMBER_BANK, RESERVE, "When currency comes back, the Reserve Bank adds to the bank's reserve account and owes that much less in notes."),
    statement(18, TREASURY, RESERVE_BANK, SERVICE, "The Treasury pays its bills from its account at the Reserve Banks, and keeps the rest of its cash in accounts at banks."),
    statement(18, TREASURY, MEMBER_BANK, RESERVE, "When the Treasury calls its cash from the banks to the Reserve Banks, bank reserves fall; when it spends, they rise again."),
    statement(20, RESERVE_BANK, MEMBER_BANK, RESERVE, "Float is credit the Reserve Banks give for a check before they collect it, so it adds to bank reserves for a while."),
    statement(20, RESERVE_BANK, MEMBER_BANK, ACCOUNT, "An adjustment for an error changes what a bank is counted as holding, not the balance in its account."),
    statement(22, MEMBER_BANK, RESERVE_BANK, COMPENSATION, "Banks pay the Reserve Banks for their services, out of their reserve accounts or with credits earned on a clearing balance."),
    statement(22, MEMBER_BANK, RESERVE_BANK, RESERVE, "A bank that keeps few reserves may have to hold a clearing balance at a Reserve Bank, and earns credits on it that only pay for services."),
    statement(24, RESERVE_BANK, MEMBER_BANK, PRINCIPAL, "When a bank borrows from a Reserve Bank its reserves rise, and when it repays they fall."),
    statement(24, MEMBER_BANK, RESERVE_BANK, PRINCIPAL, "To repay, a bank must first gain reserves, by drawing deposits or selling assets."),
    statement(26, LEGISLATURE, MEMBER_BANK, RESERVE, "Congress let the Federal Reserve Board change reserve requirements, for member banks in 1933 and for all depository institutions in 1980."),
    statement(26, RESERVE_BANK, MEMBER_BANK, RESERVE, "Changing the requirement leaves total reserves as they were; it changes how many deposits those reserves can support."),
    statement(26, RESERVE_BANK, MEMBER_BANK, RESERVE, "The Board cut the requirement on checking accounts from twelve per cent to ten in April 1992, and on personal savings to zero in 1990."),
    statement(28, RESERVE_BANK, FOREIGN_CENTRAL_BANK, RESERVE, "When the Reserve Bank buys foreign currency it adds to U.S. bank reserves, and it usually offsets the change."),
    statement(28, RESERVE_BANK, TREASURY, DISTRIBUTION, "The Reserve Banks turn their net earnings over to the Treasury each week."),
    statement(29, TREASURY, RESERVE_BANK, MEDIUM, "The Treasury can raise its account at the Reserve Banks by issuing gold or SDR certificates to them."),
    statement(32, FOREIGN_CENTRAL_BANK, RESERVE_BANK, DEMAND, "Foreign central banks keep deposits at the Reserve Banks; when they pay from them, U.S. bank reserves rise."),
    statement(32, RESERVE_BANK, FOREIGN_CENTRAL_BANK, PRINCIPAL, "A swap line gives a foreign central bank dollars for its own currency, and both sides agree to swap back later."),
    statement(34, RESERVE_BANK, TREASURY, BUSINESS, "The law bars the Reserve Banks from buying securities straight from the Treasury, except to replace ones that fall due."),
    statement(34, PARTY, RESERVE_BANK, BUSINESS, "In a repurchase agreement the Reserve Bank buys securities that the dealer must buy back in days, so it adds reserves only for a time."),
    statement(35, TREASURY, HOLDER, MEDIUM, "Old silver certificates and United States notes are still what the Treasury owes, and are taken out of use as they come in."),
    statement(35, MEMBER_BANK, TREASURY, SERVICE, "New coin adds to the Treasury's account at the Reserve Banks, and reaches the banks when the Treasury spends it."),
    statement(36, MEMBER_BANK, DEPOSITOR, RESERVE, "The ten-to-one multiple is a simplification: excess reserves, currency withdrawals and unequal requirements all change it."),
    statement(37, MEMBER_BANK, RESERVE_BANK, RESERVE, "Banks lend first and find the reserves afterward, for they must hold them only on average over a two-week period."),
    statement(38, RESERVE_BANK, MEMBER_BANK, RESERVE, "One bank can always find reserves by borrowing from another; all of them together have only what the central bank supplies."),
    statement(38, RESERVE_BANK, MEMBER_BANK, RESERVE, "The Reserve Bank steers the creation of deposits by the price and the supply of reserves, over time and not day by day."),
]

/** The booklet's 41 numbered illustrations, with every figure of their T-accounts. Those with no sheet work out reserves on one that has. */
val illustrations: Series<Illustration> = s_[
    Illustration(1, 7, "The Reserve Bank buys \$10,000 of government securities from a dealer and pays by crediting the dealer's bank.", s_[RESERVE_BANK.asset("U.S. government securities", 10000), RESERVE_BANK.liability("Reserve accounts: Bank A", 10000), MEMBER_BANK.asset("Reserves with F.R. Banks", 10000), MEMBER_BANK.liability("Customer deposit", 10000)]),
    Illustration(2, 7, "The banks hold \$10,000 of new reserves and need only a tenth of it against the new deposit.", emptySeriesOf()),
    Illustration(3, 7, "The banks with excess reserves lend \$9,000 by crediting their borrowers' accounts.", s_[MEMBER_BANK.asset("Stage 1 banks: Loans", 9000), MEMBER_BANK.liability("Stage 1 banks: Borrower deposits", 9000)]),
    Illustration(4, 9, "The purchase and the first round of loans are added up over all the banks.", s_[MEMBER_BANK.asset("Reserves with F.R. Banks", 10000), MEMBER_BANK.asset("Loans", 9000), MEMBER_BANK.liability("Deposits: Initial", 10000), MEMBER_BANK.liability("Deposits: Stage 1", 9000)]),
    Illustration(5, 9, "The loans made in the first round use up \$900 more of the reserves.", emptySeriesOf()),
    Illustration(6, 9, "The borrowers write checks on the lending banks, and the payees deposit them in other banks.", s_[MEMBER_BANK.asset("Stage 1 banks: Reserves with F.R. Banks", -9000), MEMBER_BANK.liability("Stage 1 banks: Borrower deposits", -9000), RESERVE_BANK.liability("Reserve accounts: Stage 1 banks", -9000), RESERVE_BANK.liability("Reserve accounts: Other banks", 9000), MEMBER_BANK.asset("Other banks: Reserves with F.R. Banks", 9000), MEMBER_BANK.liability("Other banks: Deposits", 9000)]),
    Illustration(7, 10, "The banks that received those checks lend \$8,100 in the same way.", s_[MEMBER_BANK.asset("Stage 2 banks: Loans", 8100), MEMBER_BANK.liability("Stage 2 banks: Borrower deposits", 8100)]),
    Illustration(8, 10, "The purchase and two rounds of loans are added up over all the banks.", s_[MEMBER_BANK.asset("Reserves with F.R. Banks", 10000), MEMBER_BANK.asset("Loans: Stage 1", 9000), MEMBER_BANK.asset("Loans: Stage 2", 8100), MEMBER_BANK.liability("Deposits: Initial", 10000), MEMBER_BANK.liability("Deposits: Stage 1", 9000), MEMBER_BANK.liability("Deposits: Stage 2", 8100)]),
    Illustration(9, 10, "The loans made in the second round use up \$810 more of the reserves.", emptySeriesOf()),
    Illustration(10, 10, "Each round of lending passes the remaining excess on to other banks, until none is left.", emptySeriesOf()),
    Illustration(11, 13, "The Reserve Bank sells \$10,000 of government securities, and the buyer pays through his bank.", s_[RESERVE_BANK.asset("U.S. government securities", -10000), RESERVE_BANK.liability("Reserve accounts: Bank A", -10000), MEMBER_BANK.asset("Reserves with F.R. Banks", -10000), MEMBER_BANK.liability("Customer deposit", -10000)]),
    Illustration(12, 13, "The banks lost \$10,000 of reserves, and the fall in deposits frees only a tenth of it.", emptySeriesOf()),
    Illustration(13, 13, "The banks that are short sell \$9,000 of securities to customers of other banks.", s_[MEMBER_BANK.asset("Stage 1 banks: U.S. government securities", -9000), MEMBER_BANK.asset("Stage 1 banks: Reserves with F.R. Banks", 9000), RESERVE_BANK.liability("Reserve accounts: Stage 1 banks", 9000), RESERVE_BANK.liability("Reserve accounts: Other banks", -9000), MEMBER_BANK.asset("Other banks: Reserves with F.R. Banks", -9000), MEMBER_BANK.liability("Other banks: Deposits", -9000)]),
    Illustration(14, 13, "The sale and the first round of contraction are added up over all the banks.", s_[MEMBER_BANK.asset("Reserves with F.R. Banks", -10000), MEMBER_BANK.asset("U.S. government securities", -9000), MEMBER_BANK.liability("Deposits: Initial", -10000), MEMBER_BANK.liability("Deposits: Stage 1", -9000)]),
    Illustration(15, 17, "A depositor cashes a check for \$100.", s_[MEMBER_BANK.asset("Vault cash reserves", -100), MEMBER_BANK.liability("Deposits", -100)]),
    Illustration(16, 17, "The bank replaces \$100 of vault cash by drawing on its account at the Reserve Bank.", s_[RESERVE_BANK.liability("Reserve accounts: Bank A", -100), RESERVE_BANK.liability("F.R. notes", 100), MEMBER_BANK.asset("Vault cash", 100), MEMBER_BANK.asset("Reserves with F.R. Banks", -100)]),
    Illustration(17, 17, "Customers bring \$100 of currency back to the bank and deposit it.", s_[MEMBER_BANK.asset("Vault cash reserves", 100), MEMBER_BANK.liability("Deposits", 100)]),
    Illustration(18, 17, "The bank sends \$100 of currency back to the Reserve Bank.", s_[RESERVE_BANK.liability("Reserve accounts: Bank A", 100), RESERVE_BANK.liability("F.R. notes", -100), MEMBER_BANK.asset("Vault cash", -100), MEMBER_BANK.asset("Reserves with F.R. Banks", 100)]),
    Illustration(19, 19, "The Treasury moves \$1,000 from its accounts at banks to its account at the Reserve Bank.", s_[RESERVE_BANK.liability("Reserve accounts: Bank A", -1000), RESERVE_BANK.liability("U.S. Treasury deposits", 1000), MEMBER_BANK.asset("Reserves with F.R. Banks", -1000), MEMBER_BANK.liability("Treasury tax and loan note account", -1000)]),
    Illustration(20, 19, "The Treasury spends \$1,000 with checks that are deposited in banks.", s_[RESERVE_BANK.liability("Reserve accounts: Bank A", 1000), RESERVE_BANK.liability("U.S. Treasury deposits", -1000), MEMBER_BANK.asset("Reserves with F.R. Banks", 1000), MEMBER_BANK.liability("Private deposits", 1000)]),
    Illustration(21, 21, "A bank sends the Reserve Bank \$100 of checks drawn on other banks, to be collected.", s_[RESERVE_BANK.asset("Items in process of collection", 100), RESERVE_BANK.liability("Deferred credit items", 100), MEMBER_BANK.asset("Cash items in process of collection", 100), MEMBER_BANK.liability("Deposits", 100)]),
    Illustration(22, 21, "The Reserve Bank credits the bank for \$100 of checks before it collects from the banks that must pay.", s_[RESERVE_BANK.liability("Deferred credit items", -100), RESERVE_BANK.liability("Reserve accounts: Bank A", 100), MEMBER_BANK.asset("Cash items in process of collection", -100), MEMBER_BANK.asset("Reserves with F.R. Banks", 100)]),
    Illustration(23, 21, "The Reserve Bank collects \$100 from the banks that must pay the checks.", s_[RESERVE_BANK.asset("Items in process of collection", -100), RESERVE_BANK.liability("Reserve accounts: Bank B, Bank C, Bank D", -100), MEMBER_BANK.asset("Banks B, C, and D: Reserves with F.R. Banks", -100), MEMBER_BANK.liability("Banks B, C, and D: Deposits", -100)]),
    Illustration(24, 23, "A bank sells \$1,000 of securities to set up a required clearing balance at the Reserve Bank.", s_[RESERVE_BANK.liability("Reserve accounts: Required clearing balances: Bank A", 1000), RESERVE_BANK.liability("Reserve accounts: Reserve balances: Other banks", -1000), MEMBER_BANK.asset("U.S. government securities", -1000), MEMBER_BANK.asset("Reserve account with F.R. Banks: Required clearing balance", 1000), MEMBER_BANK.asset("Other banks: Reserve accounts with F.R. Banks: Reserve balances", -1000), MEMBER_BANK.liability("Other banks: Deposits", -1000)]),
    Illustration(25, 23, "A bank pays \$125 of Reserve Bank fees with \$100 of earnings credits and \$25 from its reserve account.", s_[RESERVE_BANK.asset("Accrued service income", -125), RESERVE_BANK.liability("Earnings credits due to depository institutions", -100), RESERVE_BANK.liability("Reserve accounts: Bank A", -25), MEMBER_BANK.asset("Earnings credits due from F.R. Banks", -100), MEMBER_BANK.asset("Reserves with F.R. Banks", -25), MEMBER_BANK.liability("Accounts payable", -125)]),
    Illustration(26, 25, "A bank with no excess reserves lends \$100.", s_[MEMBER_BANK.asset("Loans", 100), MEMBER_BANK.liability("Deposits", 100)]),
    Illustration(27, 25, "The bank borrows \$10 from the Reserve Bank to cover the shortage.", s_[RESERVE_BANK.asset("Loans to depository institutions: Bank A", 10), RESERVE_BANK.liability("Reserve accounts: Bank A", 10), MEMBER_BANK.asset("Reserves with F.R. Banks", 10), MEMBER_BANK.liability("Borrowings from F.R. Banks", 10)]),
    Illustration(28, 25, "The bank sells \$10 of securities so that it can repay the Reserve Bank.", s_[MEMBER_BANK.asset("Securities", -10), MEMBER_BANK.asset("Reserves with F.R. Banks", 10)]),
    Illustration(29, 25, "The bank repays \$10 to the Reserve Bank.", s_[RESERVE_BANK.asset("Loans to depository institutions: Bank A", -10), RESERVE_BANK.liability("Reserve accounts: Bank A", -10), MEMBER_BANK.asset("Reserves with F.R. Banks", -10), MEMBER_BANK.liability("Borrowings from F.R. Banks", -10)]),
    Illustration(30, 27, "Every \$100 of deposits needs \$10 of reserves, at a requirement of ten per cent.", s_[MEMBER_BANK.asset("Loans and investments", 90), MEMBER_BANK.asset("Reserves", 10), MEMBER_BANK.liability("Deposits", 100)], position = true),
    Illustration(31, 27, "The reserve requirement is cut from ten per cent to eight.", s_[MEMBER_BANK.asset("Loans and investments", 90), MEMBER_BANK.asset("Reserves", 10), MEMBER_BANK.liability("Deposits", 100)], position = true),
    Illustration(32, 27, "The reserve requirement is raised from ten per cent to twelve.", s_[MEMBER_BANK.asset("Loans and investments", 90), MEMBER_BANK.asset("Reserves", 10), MEMBER_BANK.liability("Deposits", 100)], position = true),
    Illustration(33, 30, "The Reserve Bank sells \$100 for foreign currency that a U.S. bank held abroad.", s_[RESERVE_BANK.asset("Deposits at Foreign Central Bank", 100), RESERVE_BANK.liability("Reserves: U.S. bank", 100), MEMBER_BANK.asset("Reserves with F.R. Banks", 100), MEMBER_BANK.asset("Deposits at foreign bank", -100), BANK.asset("Reserves with Foreign Central Bank", -100), BANK.liability("Deposits of U.S. bank", -100), FOREIGN_CENTRAL_BANK.liability("Deposits of F.R. Banks", 100), FOREIGN_CENTRAL_BANK.liability("Reserves of foreign bank", -100)]),
    Illustration(34, 30, "The Reserve Bank uses foreign currency to buy \$100 that a foreign bank held at a U.S. bank.", s_[RESERVE_BANK.asset("Deposits at foreign central bank", -100), RESERVE_BANK.liability("Reserves: U.S. bank", -100), MEMBER_BANK.asset("Reserves with F.R. Banks", -100), MEMBER_BANK.liability("Deposits of foreign bank", -100), BANK.asset("Deposits at U.S. bank", -100), BANK.asset("Reserves with Foreign Central Bank", 100), FOREIGN_CENTRAL_BANK.liability("Deposits of F.R. Banks", -100), FOREIGN_CENTRAL_BANK.liability("Reserves of foreign bank", 100)]),
    Illustration(35, 30, "The Treasury's stabilization fund sells \$100 from its account at the Reserve Bank for foreign currency a U.S. bank held abroad.", s_[TREASURY.asset("ESF: Deposits at F.R. Banks", -100), TREASURY.asset("ESF: Deposits at Foreign Central Bank", 100), RESERVE_BANK.liability("Reserves: U.S. bank", 100), RESERVE_BANK.liability("Other deposits: ESF", -100), MEMBER_BANK.asset("Reserves with F.R. Banks", 100), MEMBER_BANK.asset("Deposits at foreign bank", -100), BANK.asset("Reserves with Foreign Central Bank", -100), BANK.liability("Deposits of U.S. bank", -100), FOREIGN_CENTRAL_BANK.liability("Deposits of ESF", 100), FOREIGN_CENTRAL_BANK.liability("Reserves of foreign bank", -100)]),
    Illustration(36, 30, "The Treasury refills the stabilization fund by calling in \$100 it kept at banks.", s_[TREASURY.asset("ESF: U.S. govt. securities", -100), TREASURY.asset("ESF: Deposits at F.R. Banks", 100), TREASURY.asset("TT&L accounts", -100), TREASURY.liability("Securities issued ESF", -100), RESERVE_BANK.liability("Reserves: U.S. banks", -100), RESERVE_BANK.liability("Other deposits: ESF", 100), MEMBER_BANK.asset("Reserves with F.R. Banks", -100), MEMBER_BANK.liability("TT&L accounts", -100)]),
    Illustration(37, 30, "The Treasury refills the stabilization fund by issuing \$100 of SDR certificates to the Reserve Bank.", s_[TREASURY.asset("ESF: Deposits at F.R. Banks", 100), TREASURY.liability("ESF: SDR certificates issued to F.R. Banks", 100), RESERVE_BANK.asset("SDR certificate account", 100), RESERVE_BANK.liability("Other deposits: ESF", 100)]),
    Illustration(38, 33, "A foreign central bank pays someone \$100 from its account at the Reserve Bank, and the payee deposits it in a U.S. bank.", s_[RESERVE_BANK.liability("Reserves: U.S. bank", 100), RESERVE_BANK.liability("Foreign deposits", -100), MEMBER_BANK.asset("Reserves with F.R. Banks", 100), MEMBER_BANK.liability("Deposits", 100), FOREIGN_CENTRAL_BANK.asset("Deposits at F.R. Banks", -100), FOREIGN_CENTRAL_BANK.liability("Accounts payable", -100)]),
    Illustration(39, 33, "A foreign central bank refills its account at the Reserve Bank by selling \$100 of securities in the market.", s_[RESERVE_BANK.liability("Reserves: U.S. bank", -100), RESERVE_BANK.liability("Foreign deposits", 100), MEMBER_BANK.asset("Reserves with F.R. Banks", -100), MEMBER_BANK.liability("Deposits of securities buyer", -100), FOREIGN_CENTRAL_BANK.asset("Deposits at F.R. Banks", 100), FOREIGN_CENTRAL_BANK.asset("U.S. govt. securities", -100)]),
    Illustration(40, 33, "A foreign central bank refills its account by selling \$100 of securities to the Reserve Bank itself.", s_[RESERVE_BANK.asset("U.S. govt. securities", 100), RESERVE_BANK.liability("Foreign deposits", 100), FOREIGN_CENTRAL_BANK.asset("Deposits at F.R. Banks", 100), FOREIGN_CENTRAL_BANK.asset("U.S. govt. securities", -100)]),
    Illustration(41, 33, "A foreign central bank draws \$100 on a swap line with the Reserve Bank, against foreign currency.", s_[RESERVE_BANK.asset("Deposits at Foreign Central Bank", 100), RESERVE_BANK.liability("Foreign deposits", 100), FOREIGN_CENTRAL_BANK.asset("Deposits at F.R. Banks", 100), FOREIGN_CENTRAL_BANK.liability("Deposits of F.R. Banks", 100)]),
]
