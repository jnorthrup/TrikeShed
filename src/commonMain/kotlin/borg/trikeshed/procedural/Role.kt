package borg.trikeshed.procedural

import borg.trikeshed.collections.bits.*
import borg.trikeshed.lib.*

/**
 * The three ways a matter is read, in this order. The causal sets the facts: what led to what. The deontic lays the rules on
 * them: what must, may or must not be done. Equity reads last and has the last word, where the strict rule comes out unjust.
 */
enum class Framework(val question: String) {
    CAUSAL("What caused this outcome?"),
    DEONTIC("What is the rule, duty, or right?"),
    EQUITY("What is fair in this specific case?");

    val label: String get() = name.lowercase()
}

/**
 * Whose words a row prints. Only [UNWRITTEN] law, which no legislature made (judgments, custom, the maxims of equity), can be
 * another row's [ground]: an enactment, the charter of 1816 included, can be repealed, and a booklet, a firm or a contract
 * binds nobody else.
 */
enum class Authority(val ground: Boolean) {
    UNWRITTEN(true), CONTRACT(false), CHARTER(false), STATUTE(false), BOOKLET(false), FIRM(false);

    val label: String get() = name.lowercase()
}

/**
 * A side of a legal relation. Roles come in pairs: [of] names the counterpart, declared before it, and a role with no pair of
 * its own has its parents'. A role is a case of each parent, so what a debtor owes a creditor a depositary owes a depositor.
 * A party fills roles; it is not one. BANK bundles the sides the charter of 1816 gives its corporation.
 */
enum class Role(val of: Role?, override vararg val parents: Role) : HierarchicalEnum<Role> {
    PARTY(null),

    // Debt: who promised, and who may ask for it.
    DEBTOR(null, PARTY), CREDITOR(DEBTOR, PARTY),
    MAKER(null, DEBTOR), HOLDER(MAKER, CREDITOR),
    DEPOSITARY(null, DEBTOR), DEPOSITOR(DEPOSITARY, CREDITOR),
    BORROWER(null, DEBTOR), LENDER(BORROWER, CREDITOR),
    PUBLIC_DEBTOR(null, DEBTOR), PUBLIC_CREDITOR(PUBLIC_DEBTOR, CREDITOR),
    TAXPAYER(null, DEBTOR), TAX_COLLECTOR(TAXPAYER, CREDITOR),

    // Confidence: who sways, and who relies. A family tie alone is not one.
    DOMINANT_PARTY(null, PARTY), WEAKER_PARTY(DOMINANT_PARTY, PARTY),

    // Trust: who holds or acts for another, and for whom. It is a relation of confidence of itself.
    FIDUCIARY(null, DOMINANT_PARTY), BENEFICIARY(FIDUCIARY, WEAKER_PARTY),
    TRUSTEE(null, FIDUCIARY), CESTUI_QUE_TRUST(TRUSTEE, BENEFICIARY),
    DIRECTOR(null, FIDUCIARY), STOCKHOLDER(DIRECTOR, BENEFICIARY),
    OFFICER(null, FIDUCIARY), CORPORATION(OFFICER, BENEFICIARY),
    CASHIER(null, OFFICER),
    COMMISSIONER(null, OFFICER), SUBSCRIBER(COMMISSIONER, BENEFICIARY, DEBTOR), COMPANY(SUBSCRIBER, CORPORATION, CREDITOR),

    // Grant: who charters or licenses, and who holds the grant.
    SOVEREIGN(null, PARTY), GRANTEE(SOVEREIGN, PARTY),
    LEGISLATURE(null, SOVEREIGN), SECRETARY(LEGISLATURE, SOVEREIGN, OFFICER), STATE(null, SOVEREIGN),
    REGULATOR(null, SOVEREIGN), REGISTRANT(REGULATOR, GRANTEE, CORPORATION),

    // Banks, by the sides they fill.
    BANK(null, DEPOSITARY, MAKER, LENDER, COMPANY, GRANTEE),
    RESERVE_BANK(null, DEPOSITARY, MAKER, LENDER), MEMBER_BANK(RESERVE_BANK, BANK, DEPOSITOR, BORROWER),
    FOREIGN_CENTRAL_BANK(null, DEPOSITARY, DEPOSITOR), TREASURY(null, PUBLIC_DEBTOR, DEPOSITOR), INSURER(null, DEBTOR),

    // Form: who wrote the terms, and who had to take them.
    DRAFTER(null, PARTY), ADHERENT(DRAFTER, PARTY),

    // Suit.
    COURT(null, PARTY), SUITOR(COURT, PARTY),
    COMPLAINANT(null, SUITOR), DEFENDANT(COMPLAINANT, SUITOR),

    // The firm: every seat is a solicitor's, so each owes the client what a fiduciary owes.
    SOLICITOR(null, FIDUCIARY), CLIENT(SOLICITOR, BENEFICIARY),
    COUNSEL(null, SOLICITOR), OPPOSING_COUNSEL(COUNSEL, SOLICITOR),
    CITE_CHECKER(null, SOLICITOR), FILING_PARALEGAL(null, SOLICITOR), EXHIBITS_PARALEGAL(null, SOLICITOR),
    SERVICE_PARALEGAL(null, SOLICITOR), MANAGING_PARTNER(null, SOLICITOR);

    val label: String get() = name.lowercase().replace('_', ' ')
    val cardinal: Int get() = closure.id(ordinal)

    /** The other side: this role's own pair, or its parents'. PARTY has none. */
    val counterparts: Series<Role> get() {
        val own = of ?: entries.firstOrNull { it.of == this }
        return if (own != null) s_[own] else parents.flatMap { it.counterparts.view }.distinct().toSeries()
    }

    infix fun isA(role: Role): Boolean = closure.isA(ordinal, role.ordinal)

    companion object {
        val closure: ClosureIndex = closureOf<Role>()
    }
}

/**
 * What was done or befell: the facts a row waits on. An event is a case of its parent, as a refusal to pay is a breach. Each of
 * the four marks of an adhesion contract is a case of [ADHESION], so the doubt runs to the party who had to take the form.
 */
enum class Event(val label: String, override vararg val parents: Event) : HierarchicalEnum<Event> {
    EVENT("an event"),

    DEALING("a dealing", EVENT),
    DEPOSIT("a deposit", DEALING), LOAN("a loan", DEALING), CHARTERING("the grant of a charter", DEALING), TRUST_ACCEPTED("taking on a trust", DEALING),
    OVERPAYMENT("receiving money that is another's", DEALING), WORK("work done on request", DEALING), OVERSUBSCRIPTION("subscriptions over the capital offered", DEALING), DEBT_SALE("a sale of public debt", DEALING),
    BENEFIT("a dealing that benefits the dominant party", DEALING),
    CONTRACT("a contract", DEALING), ADHESION("a contract of adhesion", CONTRACT),
    STANDARD_FORM("a standard form", ADHESION), TAKE_IT_OR_LEAVE_IT("terms offered take it or leave it", ADHESION),
    NO_BARGAIN("no realistic chance to bargain", ADHESION), NO_ALTERNATIVE("no other way to get the thing", ADHESION),

    BREACH("a breach", EVENT),
    REFUSAL("a refusal to pay", BREACH), DEFAULT("a late payment", BREACH), SELF_DEALING("dealing for oneself", BREACH), EXCESS_DEBT("debts over the charter's limit", BREACH),
    FORBIDDEN_TRADE("trading the charter forbids", BREACH), FORBIDDEN_LOAN("a loan the charter forbids", BREACH), CHARTER_VIOLATION("a suspected violation of the charter", BREACH), NOT_OPENED("failure to open in time", BREACH),

    LOSS("a loss", EVENT), DIRECT_LOSS("a direct loss", LOSS), CONSEQUENTIAL_LOSS("a consequential loss", LOSS),
    INSOLVENCY("too little to pay every creditor", EVENT);

    /** Events number after the roles, so one sorted set of cardinals holds both. */
    val cardinal: Int get() = Role.entries.size + closure.id(ordinal)

    infix fun isA(event: Event): Boolean = closure.isA(ordinal, event.ordinal)

    companion object {
        val closure: ClosureIndex = closureOf<Event>()

        /** The marks of [ADHESION] in Black's definition (6th ed.), each a case of it. */
        val adhesionMarks: Series<Event> = s_[STANDARD_FORM, TAKE_IT_OR_LEAVE_IT, NO_BARGAIN, NO_ALTERNATIVE]
    }
}

/** What is owed. A subject is a case of its parent: paying on demand is a case of paying what was promised; paying in coin is not. */
enum class Subject(override vararg val parents: Subject) : HierarchicalEnum<Subject> {
    DUTY,

    PAYMENT(DUTY), DEMAND(PAYMENT), PRINCIPAL(PAYMENT), INTEREST(PAYMENT), SHARES(PAYMENT),
    COMPENSATION(DUTY), BONUS(DUTY), RESTITUTION(DUTY), MEDIUM(DUTY), RATE(DUTY), PENALTY(DUTY), TAX(DUTY), INSURANCE(DUTY),
    PRIORITY(DUTY), EQUALITY(DUTY), DISTRIBUTION(DUTY), RESERVE(DUTY),

    LOYALTY(DUTY), CUSTODY(LOYALTY), BOND(DUTY),
    ACCOUNT(DUTY), STATEMENT(ACCOUNT), INSPECTION(DUTY), PRIVACY(DUTY),

    GRANT(DUTY), TERM(GRANT), EXCLUSIVITY(GRANT), CAPACITY(DUTY), FORFEITURE(DUTY),
    LIMIT(DUTY), DEBT_LIMIT(LIMIT), LENDING_LIMIT(LIMIT), BUSINESS(LIMIT),
    NOTE_ISSUE(DUTY), TRANSFER(DUTY), SERVICE(DUTY),
    GOVERNANCE(DUTY), ELECTION(GOVERNANCE), OFFICE(GOVERNANCE), MEETING(GOVERNANCE),

    CAUSATION(DUTY), RECOVERY(DUTY), CONSTRUCTION(DUTY), UNCONSCIONABILITY(DUTY), UNDUE_INFLUENCE(DUTY), CONSCIENCE(DUTY), HEARING(DUTY), REMEDY(DUTY), FORUM(DUTY), FORGERY(DUTY),
    REVIEW(DUTY);

    val label: String get() = name.lowercase().replace('_', ' ')

    infix fun isA(subject: Subject): Boolean = closure.isA(ordinal, subject.ordinal)

    companion object {
        val closure: ClosureIndex = closureOf<Subject>()
    }
}

/** What equity does where the strict rule comes out unjust. Some relief [stays] a right the strict rule gives; the rest gives what that rule does not. */
enum class Relief(val label: String, val stays: Boolean = false) {
    NON_ENFORCEMENT("the court will not enforce the term", true), RESCISSION("the bargain is undone", true), INJUNCTION("the act is forbidden", true), RELIEF_REFUSED("the one who asks is refused", true),
    SPECIFIC_PERFORMANCE("the promise is performed as made"), CONSTRUCTIVE_TRUST("it is held in trust for the other"), TRACING("the fund is followed into the hands that took it"),
    ACCOUNTING("an account must be given"), REFUND("the money goes back"), RATABLE_PAYMENT("each is paid in proportion"),
    HEARING_FIRST("nothing is decided until the party is heard"),
}
