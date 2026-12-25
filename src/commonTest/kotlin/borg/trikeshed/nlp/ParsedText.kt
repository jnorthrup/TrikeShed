package borg.trikeshed.nlp

import borg.trikeshed.lib.*

/**
 * A parse written out as CoreNLP draws it, so a test reads the parser's own answer without the parser: each sentence is its
 * `word/lemma/TAG` tokens (`word/lemma/TAG/NER` where the entity tag is not `O`) and its `governor>dependent>relation` edges.
 */
fun parsed(vararg sentences: Pair<String, String>, apart: String = " "): NlpDocument {
    val text = StringBuilder()
    val read = sentences.mapIndexed { index, (words, edges) ->
        if (text.isNotEmpty()) text.append(apart)
        val begin = text.length
        val tokens = words.split(' ').mapIndexed { i, token ->
            val parts = token.split('/')
            if (i > 0) text.append(' ')
            NlpToken(i + 1, text.length, text.length + parts[0].length, parts[0], parts[1], parts[2], parts.getOrElse(3) { "O" }).also { text.append(parts[0]) }
        }
        val drawn = edges.split(' ').map { edge -> edge.split('>').let { NlpDependency(it[0].toInt(), it[1].toInt(), it[2]) } }
        NlpSentence(index, begin, text.length, tokens.toSeries(), drawn.toSeries())
    }
    return NlpDocument(text.toString(), read.toSeries())
}

/** CoreNLP 4.6's readings of sentences a record or a rule is made of. */
object RecordSentences {
    val SERVED = "The/the/DT defendant/defendant/NN was/be/VBD served/serve/VBN with/with/IN process/process/NN but/but/CC did/do/VBD not/not/RB appear/appear/VB ././." to
        "0>4>root 2>1>det 4>2>nsubj:pass 10>2>nsubj 4>3>aux:pass 6>5>case 4>6>obl:with 10>7>cc 10>8>aux 10>9>advmod 4>10>conj:but 4>11>punct"
    val DISOBEYED = "The/the/DT defendant/defendant/NN failed/fail/VBD to/to/TO perform/perform/VB the/the/DT decree/decree/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>2>nsubj:xsubj 5>4>mark 3>5>xcomp 7>6>det 5>7>obj 3>8>punct"
    val NOT_FOUND = "The/the/DT sheriff/sheriff/NN/TITLE could/could/MD not/not/RB find/find/VB the/the/DT defendant/defendant/NN ././." to
        "0>5>root 2>1>det 5>2>nsubj 5>3>aux 5>4>advmod 7>6>det 5>7>obj 5>8>punct"
    val NO_RELATIONSHIP = "The/the/DT trial/trial/NN court/court/NN found/find/VBD no/no/DT confidential/confidential/JJ relationship/relationship/NN between/between/IN the/the/DT parties/party/NNS ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 7>5>det 7>6>amod 4>7>obj 10>8>case 10>9>det 7>10>nmod:between 4>11>punct"
    val IF_FAILS = "If/if/IN the/the/DT defendant/defendant/NN fails/fail/VBZ to/to/TO appear/appear/VB ,/,/, the/the/DT bill/bill/NN may/may/MD be/be/VB taken/take/VBN for/for/IN confessed/confess/VBN ././." to
        "0>12>root 4>1>mark 3>2>det 4>3>nsubj 6>3>nsubj:xsubj 12>4>advcl:if 6>5>mark 4>6>xcomp 12>7>punct 9>8>det 12>9>nsubj:pass 12>10>aux 12>11>aux:pass 14>13>case 12>14>obl:for 12>15>punct"
    val ALLEGED = "The/the/DT plaintiff/plaintiff/NN alleged/allege/VBD that/that/IN the/the/DT defendant/defendant/NN failed/fail/VBD to/to/TO appear/appear/VB ././." to
        "0>3>root 2>1>det 3>2>nsubj 7>4>mark 6>5>det 7>6>nsubj 9>6>nsubj:xsubj 3>7>ccomp 9>8>mark 7>9>xcomp 3>10>punct"
    val ALLEGED_DEBT = "The/the/DT plaintiff/plaintiff/NN alleged/allege/VBD that/that/IN the/the/DT defendant/defendant/NN owed/owe/VBN rent/rent/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 7>4>mark 6>5>det 7>6>nsubj 3>7>ccomp 7>8>obj 3>9>punct"
    val APPEARS_LIABLE = "The/the/DT defendant/defendant/NN appears/appear/VBZ to/to/TO be/be/VB liable/liable/JJ ././." to
        "0>3>root 2>1>det 3>2>nsubj 6>2>nsubj:xsubj 6>4>mark 6>5>cop 3>6>xcomp 3>7>punct"
    val SHALL_APPEAR = "The/the/DT defendant/defendant/NN shall/shall/MD appear/appear/VB within/within/IN thirty/thirty/CD/DURATION days/day/NNS/DURATION ././." to
        "0>4>root 2>1>det 4>2>nsubj 4>3>aux 7>5>case 7>6>nummod 4>7>obl:within 4>8>punct"
    val CITATION = "See/see/VB Smith/Smith/NNP/PERSON v./v./IN Clay/Clay/NNP ././." to "0>1>root 1>2>obj 4>3>case 2>4>nmod:v. 1>5>punct"
    val AFTER = "After/after/IN the/the/DT defendant/defendant/NN failed/fail/VBD to/to/TO answer/answer/VB ,/,/, the/the/DT plaintiff/plaintiff/NN moved/move/VBD for/for/IN a/a/DT default/default/NN judgment/judgment/NN ././." to
        "0>10>root 4>1>mark 3>2>det 4>3>nsubj 6>3>nsubj:xsubj 10>4>advcl:after 6>5>mark 4>6>xcomp 10>7>punct 9>8>det 10>9>nsubj 14>11>case 14>12>det 14>13>compound 10>14>obl:for 10>15>punct"
    val PRACTICE = "After/after/IN the/the/DT clerk/clerk/NN/TITLE enters/enter/VBZ the/the/DT order/order/NN ,/,/, the/the/DT master/master/NN sells/sell/VBZ the/the/DT land/land/NN ././." to
        "0>10>root 4>1>mark 3>2>det 4>3>nsubj 10>4>advcl:after 6>5>det 4>6>obj 10>7>punct 9>8>det 10>9>nsubj 12>11>det 10>12>obj 10>13>punct"
    val DENIED_MOTION = "The/the/DT trial/trial/NN court/court/NN denied/deny/VBD the/the/DT motion/motion/NN to/to/TO dismiss/dismiss/VB ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 6>5>det 4>6>obj 8>6>nsubj:xsubj 8>7>mark 4>8>xcomp 4>9>punct"
    val REPORTED_IN_MAY = "The/the/DT clerk/clerk/NN/TITLE and/and/CC master/master/NN filed/file/VBD her/she/PRP$ report/report/NN on/on/IN May/May/NNP/DATE 1/1/CD/DATE ,/,/,/DATE 2024/2024/CD/DATE ././." to
        "0>5>root 2>1>det 5>2>nsubj 4>3>cc 2>4>conj:and 5>4>nsubj 7>6>nmod:poss 5>7>obj 9>8>case 5>9>obl:on 9>10>nummod 9>11>punct 9>12>nummod 5>13>punct"
    val ANSWERED = "Dayco/Dayco/NNP/ORGANIZATION answered/answer/VBD Mr./Mr./NNP King/King/NNP/PERSON 's/'s/POS complaint/complaint/NN on/on/IN June/June/NNP/DATE 6/6/CD/DATE ,/,/,/DATE 2024/2024/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>3>compound 6>4>nmod:poss 4>5>case 2>6>obj 8>7>case 6>8>nmod:on 8>9>nummod 8>10>punct 8>11>nummod 2>12>punct"
    val LANGUAGE_APPEARS = "Much/much/JJ of/of/IN the/the/DT exculpatory/exculpatory/JJ language/language/NN appears/appear/VBZ in/in/IN bold/bold/JJ print/print/NN ././." to
        "0>6>root 6>1>nsubj 5>2>case 5>3>det 5>4>amod 1>5>nmod:of 9>7>case 9>8>amod 6>9>obl:in 6>10>punct"
    val UNTIL = "The/the/DT defendant/defendant/NN did/do/VBD not/not/RB file/file/VB an/a/DT answer/answer/NN until/until/IN June/June/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2024/2024/CD/DATE ././." to
        "0>5>root 2>1>det 5>2>nsubj 5>3>aux 5>4>advmod 7>6>det 5>7>obj 9>8>case 5>9>obl:until 9>10>nummod 9>11>punct 9>12>nummod 5>13>punct"
    val GRANTED = "The/the/DT City/City/NNP filed/file/VBD a/a/DT motion/motion/NN for/for/IN summary/summary/NN judgment/judgment/NN which/which/WDT the/the/DT circuit/circuit/NN court/court/NN granted/grant/VBD on/on/IN May/May/NNP/DATE 18/18/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 13>5>obj 8>6>case 8>7>compound 5>8>nmod:for 5>9>ref 12>10>det 12>11>compound 13>12>nsubj 5>13>acl:relcl 15>14>case 13>15>obl:on 15>16>nummod 15>17>punct 15>18>nummod 3>19>punct"
    val ALTER_IN_TIME = "Defendant/defendant/NN filed/file/VBD a/a/DT motion/motion/NN to/to/TO alter/alter/VB or/or/CC amend/amend/VB on/on/IN June/June/NNP/DATE 16/16/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>4>nsubj:xsubj 6>5>mark 2>6>xcomp 8>7>cc 2>8>xcomp 6>8>conj:or 10>9>case 6>10>obl:on 10>11>nummod 10>12>punct 10>13>nummod 2>14>punct"
    val ALTER_LATE = "Defendant/defendant/NN filed/file/VBD a/a/DT motion/motion/NN to/to/TO alter/alter/VB or/or/CC amend/amend/VB on/on/IN June/June/NNP/DATE 20/20/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>4>nsubj:xsubj 6>5>mark 2>6>xcomp 8>7>cc 2>8>xcomp 6>8>conj:or 10>9>case 6>10>obl:on 10>11>nummod 10>12>punct 10>13>nummod 2>14>punct"
    val QUOTED_TITLE = "On/on/IN May/May/NNP/DATE 18/18/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ,/,/, Plaintiff/Plaintiff/NNP filed/file/VBD a/a/DT “/“/`` Response/response/NN in/in/IN Opposition/opposition/NN to/to/IN the/the/DT Motion/motion/NN ././. ”/”/''" to
        "0>8>root 2>1>case 8>2>obl:on 2>3>nummod 2>4>punct 2>5>nummod 8>6>punct 8>7>nsubj 11>9>det 11>10>punct 8>11>obj 13>12>case 8>13>obl:in 16>14>case 16>15>det 8>16>obl:to 8>17>punct 8>18>punct"
    val FILED_AFFIDAVIT = "In/in/IN an/a/DT affidavit/affidavit/NN filed/file/VBN April/April/NNP/DATE 30/30/CD/DATE ,/,/,/DATE 2024/2024/CD/DATE ,/,/, King/King/NNP/TITLE swore/swear/VBD to/to/IN the/the/DT facts/fact/NNS ././." to
        "0>11>root 3>1>case 3>2>det 11>3>obl:in 3>4>acl 4>5>obl:tmod 5>6>nummod 5>7>punct 5>8>nummod 11>9>punct 11>10>nsubj 14>12>case 14>13>det 11>14>obl:to 11>15>punct"
    val ORDER_DENYING = "The/the/DT circuit/circuit/NN court/court/NN entered/enter/VBD an/a/DT order/order/NN denying/deny/VBG the/the/DT motion/motion/NN to/to/TO alter/alter/VB or/or/CC amend/amend/VB on/on/IN August/August/NNP/DATE 29/29/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 6>5>det 4>6>obj 6>7>acl 9>8>det 7>9>obj 11>9>nsubj:xsubj 11>10>mark 7>11>xcomp 13>12>cc 7>13>xcomp 11>13>conj:or 15>14>case 11>15>obl:on 15>16>nummod 15>17>punct 15>18>nummod 4>19>punct"
    val NOTICE_SEPTEMBER = "Defendant/defendant/NN filed/file/VBD a/a/DT notice/notice/NN of/of/IN appeal/appeal/NN on/on/IN September/September/NNP/DATE 20/20/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 4>6>nmod:of 8>7>case 2>8>obl:on 8>9>nummod 8>10>punct 8>11>nummod 2>12>punct"
    val NOTICE_OCTOBER = "Defendant/defendant/NN filed/file/VBD a/a/DT notice/notice/NN of/of/IN appeal/appeal/NN on/on/IN October/October/NNP/DATE 20/20/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 4>6>nmod:of 8>7>case 2>8>obl:on 8>9>nummod 8>10>punct 8>11>nummod 2>12>punct"
    val TRIAL_SET = "Trial/trial/NN was/be/VBD set/set/VBN for/for/IN March/March/NNP/DATE 18/18/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>3>root 3>1>nsubj:pass 3>2>aux:pass 5>4>case 3>5>obl:for 5>6>nummod 5>7>punct 5>8>nummod 3>9>punct"
    val PAID_OR_TENDERED = "The/the/DT defendant/defendant/NN paid/pay/VBN or/or/CC tendered/tender/VBN the/the/DT rent/rent/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>2>nsubj 5>4>cc 3>5>conj:or 7>6>det 3>7>obj 3>8>punct"
    /** Stanza 1.15's reading of [ANSWERED]: the day, not the month, heads the date, and it hangs on the verb. */
    val ANSWERED_STANZA = "Dayco/Dayco/NNP/ORGANIZATION answered/answer/VBD Mr./Mr./NNP King/King/NNP/PERSON ’s/'s/POS complaint/complaint/NN on/on/IN June/June/NNP/DATE 6/6/CD/DATE ,/,/,/DATE 2024/2024/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>3>nmod:desc 6>4>nmod:poss 4>5>case 2>6>obj 9>7>case 9>8>compound 2>9>obl:on 11>10>punct 9>11>nmod:unmarked 2>12>punct"
    val AMEND_COMPLAINT = "Plaintiff/plaintiff/NN filed/file/VBD a/a/DT motion/motion/NN to/to/TO amend/amend/VB his/he/PRP$ complaint/complaint/NN on/on/IN June/June/NNP/DATE 16/16/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>4>nsubj:xsubj 6>5>mark 2>6>xcomp 8>7>nmod:poss 6>8>obj 10>9>case 6>10>obl:on 10>11>nummod 10>12>punct 10>13>nummod 2>14>punct"
    val GRANTED_PARTIAL = "The/the/DT trial/trial/NN court/court/NN granted/grant/VBD the/the/DT motion/motion/NN for/for/IN partial/partial/JJ summary/summary/NN judgment/judgment/NN on/on/IN May/May/NNP/DATE 18/18/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 6>5>det 4>6>obj 10>7>case 10>8>amod 10>9>compound 6>10>nmod:for 12>11>case 6>12>nmod:on 12>13>nummod 12>14>punct 12>15>nummod 4>16>punct"
    val SCHEDULED_TRIAL = "Randolph/Randolph/NNP/PERSON did/do/VBD not/not/RB amend/amend/VB his/he/PRP$ complaint/complaint/NN before/before/IN the/the/DT scheduled/schedule/VBN trial/trial/NN on/on/IN November/November/NNP/DATE 19/19/CD/DATE ,/,/,/DATE 2009/2009/CD/DATE ././." to
        "0>4>root 4>1>nsubj 4>2>aux 4>3>advmod 6>5>nmod:poss 4>6>obj 10>7>case 10>8>det 10>9>amod 4>10>obl:before 12>11>case 10>12>nmod:on 12>13>nummod 12>14>punct 12>15>nummod 4>16>punct"
    val HEARING_HELD = "The/the/DT trial/trial/NN judge/judge/NN/TITLE denied/deny/VBD the/the/DT request/request/NN in/in/IN the/the/DT hearing/hearing/NN held/hold/VBN on/on/IN April/April/NNP/DATE 29/29/CD/DATE ,/,/,/DATE 1991/1991/CD/DATE ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 6>5>det 4>6>obj 9>7>case 9>8>det 6>9>nmod:in 9>10>acl 12>11>case 10>12>obl:on 12>13>nummod 12>14>punct 12>15>nummod 4>16>punct"
    val ORDER_OF_THE_DAY = "The/the/DT trial/trial/NN court/court/NN did/do/VBD not/not/RB make/make/VB a/a/DT specific/specific/JJ finding/finding/NN of/of/IN willfulness/willfulness/NN in/in/IN its/its/PRP$ January/January/NNP/DATE 15/15/CD/DATE ,/,/,/DATE 2010/2010/CD/DATE order/order/NN ././." to
        "0>6>root 3>1>det 3>2>compound 6>3>nsubj 6>4>aux 6>5>advmod 9>7>det 9>8>amod 6>9>obj 11>10>case 9>11>nmod:of 18>12>case 18>13>nmod:poss 18>14>compound 14>15>nummod 18>16>punct 18>17>nummod 6>18>obl:in 6>19>punct"
    val SET_FOR_HEARING = "An/a/DT agreed/agree/VBD order/order/NN was/be/VBD entered/enter/VBN setting/set/VBG the/the/DT motion/motion/NN for/for/IN hearing/hear/VBG on/on/IN May/May/NNP/DATE 4/4/CD/DATE ,/,/,/DATE 2015/2015/CD/DATE ././." to
        "0>5>root 3>1>det 3>2>amod 5>3>nsubj:pass 5>4>aux:pass 5>6>dep 8>7>det 6>8>obj 10>9>case 6>10>advcl:for 12>11>case 10>12>obl:on 12>13>nummod 12>14>punct 12>15>nummod 5>16>punct"
    val MOVED = "Howell/Howell/NNP/PERSON moved/move/VBD for/for/IN summary/summary/NN judgment/judgment/NN on/on/IN February/February/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2007/2007/CD/DATE ././." to
        "0>2>root 2>1>nsubj 5>3>case 5>4>compound 2>5>obl:for 7>6>case 2>7>obl:on 7>8>nummod 7>9>punct 7>10>nummod 2>11>punct"
    val EMBEZZLED = "Between/between/IN October/October/NNP/DATE 1973/1973/CD/DATE and/and/CC May/May/NNP/DATE 1975/1975/CD/DATE ,/,/, while/while/IN the/the/DT fidelity/fidelity/NN bond/bond/NN was/be/VBD in/in/IN force/force/NN ,/,/, Bentley/Bentley/NNP/PERSON embezzled/embezzle/VBD some/some/DT \$/\$/\$/MONEY 58,000/58000/CD/MONEY from/from/IN Haskel/Haskel/NNP/PERSON ././." to
        "0>17>root 2>1>case 17>2>obl:between 2>3>nummod 5>4>cc 2>5>conj:and 17>5>obl:between 5>6>nummod 17>7>punct 14>8>mark 11>9>det 11>10>compound 14>11>nsubj 14>12>cop 14>13>case 17>14>advcl:in 17>15>punct 17>16>nsubj 19>18>advmod 17>19>obj 19>20>nummod 22>21>case 19>22>nmod:from 17>23>punct"
    val FOUND_FRAUD = "The/the/DT jury/jury/NN found/find/VBD that/that/IN Smith/Smith/NNP/PERSON defrauded/defraud/VBD Jones/Jones/NNP/PERSON of/of/IN \$/\$/\$/MONEY 20,000/20000/CD/MONEY ././." to
        "0>3>root 2>1>det 3>2>nsubj 6>4>mark 6>5>nsubj 3>6>ccomp 6>7>obj 9>8>case 7>9>nmod:of 9>10>nummod 3>11>punct"
    val TESTIFIED_FRAUD = "Miller/Miller/NNP/PERSON testified/testify/VBD that/that/IN Smith/Smith/NNP/PERSON defrauded/defraud/VBD Jones/Jones/NNP/PERSON of/of/IN \$/\$/\$/MONEY 20,000/20000/CD/MONEY ././." to
        "0>2>root 2>1>nsubj 5>3>mark 5>4>nsubj 2>5>ccomp 5>6>obj 8>7>case 6>8>nmod:of 8>9>nummod 2>10>punct"
    val CITED_FRAUD = "In/in/IN Peeler/Peeler/NNP/PERSON v./v./CC Luther/Luther/NNP ,/,/, this/this/DT Court/Court/NNP held/hold/VBD that/that/IN Smith/Smith/NNP/PERSON defrauded/defraud/VBD Jones/Jones/NNP/PERSON of/of/IN \$/\$/\$/MONEY 20,000/20000/CD/MONEY ././." to
        "0>8>root 2>1>case 8>2>obl:in 4>3>cc 2>4>conj:v. 8>4>obl:in 8>5>punct 7>6>det 8>7>nsubj 11>9>mark 11>10>nsubj 8>11>ccomp 11>12>obj 14>13>case 12>14>nmod:of 14>15>nummod 8>16>punct"
    val RETURNED_MONEY = "Bentley/Bentley/NNP/PERSON returned/return/VBD the/the/DT money/money/NN to/to/TO Haskel/Haskel/NNP/PERSON ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 2>6>obl:to 2>7>punct"
    val RETURNED = "Bentley/Bentley/NNP/PERSON returned/return/VBD to/to/IN Haskel/Haskel/NNP/PERSON ././." to
        "0>2>root 2>1>nsubj 4>3>case 2>4>obl:to 2>5>punct"
    val BY_FRAUD = "Barnes/Barnes/NNP/PERSON obtained/obtain/VBD the/the/DT deed/deed/NN from/from/IN Miller/Miller/NNP/PERSON by/by/IN fraud/fraud/NN/CRIMINAL_CHARGE ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 4>6>nmod:from 8>7>case 2>8>obl:by 2>9>punct"
    val BY_MISTAKE = "Barnes/Barnes/NNP/PERSON obtained/obtain/VBD the/the/DT deed/deed/NN from/from/IN Miller/Miller/NNP/PERSON by/by/IN mistake/mistake/NN ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 4>6>nmod:from 8>7>case 2>8>obl:by 2>9>punct"
    val FOUND_NOT_RETURNED = "The/the/DT court/court/NN found/find/VBD that/that/IN Smith/Smith/NNP/PERSON did/do/VBD not/not/RB return/return/VB the/the/DT money/money/NN to/to/TO Jones/Jones/NNP/PERSON ././." to
        "0>3>root 2>1>det 3>2>nsubj 8>4>mark 8>5>nsubj 8>6>aux 8>7>advmod 3>8>ccomp 10>9>det 8>10>obj 12>11>case 8>12>obl:to 3>13>punct"
    val SILENT_SUSPECT = "Defendant/defendant/NN did/do/VBD not/not/RB respond/respond/VB as/as/RB to/to/IN whether/whether/IN or/or/CC not/not/RB he/he/PRP understood/understand/VBD Agent/Agent/NNP Utley/Utley/NNP ././." to
        "0>4>root 4>1>nsubj 4>2>aux 4>3>advmod 11>5>advmod 11>6>mark 11>7>mark 7>8>cc 7>9>fixed 11>10>nsubj 4>11>advcl:not 4>11>advcl:whether 13>12>compound 11>13>obj 4>14>punct"
    val NOT_ANSWERED = "The/the/DT defendant/defendant/NN did/do/VBD not/not/RB answer/answer/VB ././." to
        "0>5>root 2>1>det 5>2>nsubj 5>3>aux 5>4>advmod 5>6>punct"
    val SERVED_MAY = "The/the/DT defendant/defendant/NN was/be/VBD served/serve/VBN with/with/IN process/process/NN on/on/IN May/May/NNP/DATE 2/2/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>4>root 2>1>det 4>2>nsubj:pass 4>3>aux:pass 6>5>case 4>6>obl:with 8>7>case 4>8>obl:on 8>9>nummod 8>10>punct 8>11>nummod 4>12>punct"
    val ABSENT_FROM_TRIAL = "Mr./Mr./NNP Howell/Howell/NNP/PERSON did/do/VBD not/not/RB appear/appear/VB at/at/IN trial/trial/NN ././." to
        "0>5>root 2>1>compound 5>2>nsubj 5>3>aux 5>4>advmod 7>6>case 5>7>obl:at 5>8>punct"
    val ACCORDING_TO = "According/accord/VBG to/to/IN the/the/DT complaint/complaint/NN ,/,/, Dexter/Dexter/NNP/PERSON had/have/VBD a/a/DT vicious/vicious/JJ nature/nature/NN ././." to
        "0>7>root 4>1>case 1>2>fixed 4>3>det 7>4>obl:according_to 7>5>punct 7>6>nsubj 10>8>det 10>9>amod 7>10>obj 7>11>punct"
    val ANSWERED_NO = "The/the/DT witnesses/witness/NNS answered/answer/VBD “/“/`` No/no/DT ”/”/'' to/to/IN each/each/DT of/of/IN the/the/DT questions/question/NNS ././." to
        "0>3>root 2>1>det 3>2>nsubj 3>4>punct 3>5>obj 3>6>punct 8>7>case 3>8>obl:to 11>9>case 11>10>det 8>11>nmod:of 3>12>punct"
    val TRIED = "The/the/DT Defendants/defendant/NNS/MISC were/be/VBD tried/try/VBN on/on/IN April/April/NNP/DATE 29/29/CD/DATE ,/,/,/DATE 2002/2002/CD/DATE ,/,/, in/in/IN the/the/DT Lauderdale/Lauderdale/NNP/ORGANIZATION County/County/NNP/ORGANIZATION Circuit/Circuit/NNP/ORGANIZATION Court/Court/NNP/ORGANIZATION ././." to
        "0>4>root 2>1>det 4>2>nsubj:pass 4>3>aux:pass 6>5>case 4>6>obl:on 6>7>nummod 6>8>punct 6>9>obl:tmod 4>10>punct 16>11>case 16>12>det 14>13>compound 16>14>compound 16>15>compound 4>16>obl:in 4>17>punct"
    val AMENDED_ANSWER = "TRW/TRW/NNP/ORGANIZATION filed/file/VBD an/a/DT amended/amend/VBN answer/answer/NN on/on/IN June/June/NNP/DATE 13/13/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ././." to
        "0>2>root 2>1>nsubj 5>3>det 5>4>amod 2>5>obj 7>6>case 2>7>obl:on 7>8>nummod 7>9>punct 7>10>obl:tmod 2>11>punct"
    val AFFIRMED_BY_AGENCY = "On/on/IN February/February/NNP/DATE 24/24/CD/DATE ,/,/,/DATE 2009/2009/CD/DATE ,/,/, the/the/DT Department/Department/NNP affirmed/affirm/VBD the/the/DT order/order/NN awarding/award/VBG benefits/benefit/NNS to/to/IN Ms./Ms./NNP Doud/Doud/NNP/PERSON ././." to
        "0>9>root 2>1>case 9>2>obl:on 2>3>nummod 2>4>punct 2>5>nummod 9>6>punct 8>7>det 9>8>nsubj 11>10>det 9>11>obj 11>12>acl 12>13>obj 16>14>case 16>15>compound 13>16>nmod:to 9>17>punct"
    val CHARGE_WITH_AGENCY = "Booker/Booker/NNP/PERSON filed/file/VBD a/a/DT complaint/complaint/NN with/with/IN the/the/DT federal/federal/JJ Equal/equal/JJ/ORGANIZATION Employment/employment/NN/ORGANIZATION Opportunity/Opportunity/NNP/ORGANIZATION Commission/Commission/NNP/ORGANIZATION on/on/IN July/July/NNP/DATE 2/2/CD/DATE ,/,/,/DATE 1999/1999/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 11>5>case 11>6>det 11>7>amod 9>8>amod 10>9>compound 11>10>compound 4>11>nmod:with 13>12>case 2>13>obl:on 13>14>nummod 13>15>punct 13>16>nummod 2>17>punct"
    val BRIEF_FILED = "In/in/IN a/a/DT supplemental/supplemental/JJ brief/brief/NN filed/file/VBN October/October/NNP/DATE 31/31/CD/DATE ,/,/,/DATE 2005/2005/CD/DATE ,/,/, the/the/DT defendant/defendant/NN has/have/VBZ argued/argue/VBN that/that/IN Fleenor/Fleenor/NNP/PERSON waived/waive/VBD his/he/PRP$ privilege/privilege/NN ././." to
        "0>14>root 4>1>case 4>2>det 4>3>amod 14>4>obl:in 4>5>acl 5>6>obl:tmod 6>7>nummod 6>8>punct 6>9>nummod 14>10>punct 12>11>det 14>12>nsubj 14>13>aux 17>15>mark 17>16>nsubj 14>17>ccomp 19>18>nmod:poss 17>19>obj 14>20>punct"
    val ANOTHER_DECISION = "Our/we/PRP$ decision/decision/NN in/in/IN Womack/Womack/NNP/PERSON was/be/VBD filed/file/VBN on/on/IN November/November/NNP/DATE 29/29/CD/DATE ,/,/,/DATE 1999/1999/CD/DATE ././." to
        "0>6>root 2>1>nmod:poss 6>2>nsubj:pass 4>3>case 2>4>nmod:in 6>5>aux:pass 8>7>case 6>8>obl:on 8>9>nummod 8>10>punct 8>11>nummod 6>12>punct"
    val TO_BE_FILED_STANZA = "Appellant/Appellant/NNP/ORGANIZATION 's/'s/POS brief/brief/NN was/be/VBD to/to/TO be/be/VB filed/file/VBN on/on/IN or/or/CC before/before/IN July/July/NNP/DATE 17/17/CD/DATE ,/,/,/DATE 2012/2012/CD/DATE ././." to
        "3>1>nmod:poss 1>2>case 7>3>nsubj:pass 7>4>aux 7>5>mark 7>6>aux:pass 0>7>root 12>8>case 10>9>cc 8>10>conj:or 12>11>nmod:unmarked 7>12>obl:on 14>13>punct 12>14>nmod:unmarked 7>15>punct"
    val ON_OR_AFTER_STANZA = "The/the/DT statute/statute/NN applies/apply/VBZ to/to/IN actions/action/NNS filed/file/VBN on/on/IN or/or/CC after/after/IN July/July/NNP/DATE 1/1/CD/DATE ,/,/,/DATE 2011/2011/CD/DATE ././." to
        "2>1>det 3>2>nsubj 0>3>root 5>4>case 3>5>obl:to 5>6>acl 11>7>case 9>8>cc 7>9>conj:or 11>10>nmod:unmarked 6>11>obl:on 13>12>punct 11>13>nmod:unmarked 3>14>punct"
    val TO_BE_BUILT_STANZA = "The/the/DT building/building/NN was/be/VBD to/to/TO be/be/VB completed/complete/VBN on/on/IN or/or/CC before/before/IN December/December/NNP/DATE 15/15/CD/DATE ,/,/,/DATE 2006/2006/CD/DATE ././." to
        "2>1>det 6>2>nsubj:pass 6>3>aux 6>4>mark 6>5>aux:pass 0>6>root 11>7>case 9>8>cc 7>9>conj:or 11>10>nmod:unmarked 6>11>obl:on 13>12>punct 11>13>nmod:unmarked 6>14>punct"
    val NOT_IN_ANOTHER_PHRASE = "The/the/DT trial/trial/NN court/court/NN entered/enter/VBD an/a/DT order/order/NN on/on/IN November/November/NNP/DATE 22/22/CD/DATE ,/,/,/DATE 2010/2010/CD/DATE ,/,/, holding/hold/VBG that/that/IN the/the/DT statute/statute/NN violated/violate/VBD its/its/PRP$ procedural/procedural/JJ rights/right/NNS ,/,/, but/but/CC not/not/RB its/its/PRP$ substantive/substantive/JJ rights/right/NNS ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 6>5>det 4>6>obj 8>7>case 6>8>nmod:on 8>9>nummod 8>10>punct 8>11>nummod 4>12>punct 4>13>dep 17>14>mark 16>15>det 17>16>nsubj 13>17>ccomp 20>18>nmod:poss 20>19>amod 17>20>obj 17>21>punct 26>22>cc 26>23>advmod 26>24>nmod:poss 26>25>amod 13>26>ccomp 17>26>conj:but 4>27>punct"
    val WITHOUT_PREJUDICE = "The/the/DT plaintiff/plaintiff/NN filed/file/VBD a/a/DT notice/notice/NN of/of/IN voluntary/voluntary/JJ dismissal/dismissal/NN without/without/IN prejudice/prejudice/NN on/on/IN May/May/NNP/DATE 1/1/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 8>6>case 8>7>amod 5>8>nmod:of 10>9>case 3>10>obl:without 12>11>case 3>12>obl:on 12>13>nummod 12>14>punct 12>15>obl:tmod 3>16>punct"
    val DID_NOT_ERR_WHEN = "The/the/DT trial/trial/NN court/court/NN did/do/VBD not/not/RB err/err/VB when/when/WRB it/it/PRP granted/grant/VBD the/the/DT motion/motion/NN on/on/IN May/May/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ././." to
        "0>6>root 3>1>det 3>2>compound 6>3>nsubj 6>4>aux 6>5>advmod 9>7>advmod 9>8>nsubj 6>9>advcl 11>10>det 9>11>obj 13>12>case 9>13>obl:on 13>14>nummod 13>15>punct 13>16>obl:tmod 6>17>punct"
    val AFTER_CONDUCTING = "After/after/IN conducting/conduct/VBG a/a/DT hearing/hearing/NN on/on/IN May/May/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2004/2004/CD/DATE ,/,/, the/the/DT trial/trial/NN court/court/NN denied/deny/VBD the/the/DT motion/motion/NN ././." to
        "0>14>root 2>1>case 14>2>advcl:after 4>3>det 2>4>obj 6>5>case 4>6>nmod:on 6>7>nummod 6>8>punct 6>9>obl:tmod 14>10>punct 13>11>det 13>12>compound 14>13>nsubj 16>15>det 14>16>obj 14>17>punct"
    val ASIDE = "The/the/DT motion/motion/NN ,/,/, the/the/DT plaintiff/plaintiff/NN argued/argue/VBD ,/,/, was/be/VBD filed/file/VBN on/on/IN May/May/NNP/DATE 1/1/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ././." to
        "0>9>root 2>1>det 9>2>nsubj:pass 6>3>punct 5>4>det 6>5>nsubj 9>6>parataxis 6>7>punct 9>8>aux:pass 11>10>case 9>11>obl:on 11>12>nummod 11>13>punct 11>14>obl:tmod 9>15>punct"
    val MAY_HAVE_FILED = "The/the/DT defendant/defendant/NN may/may/MD have/have/VB filed/file/VBN and/and/CC served/serve/VBD the/the/DT motion/motion/NN on/on/IN May/May/NNP/DATE 1/1/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ././." to
        "0>5>root 2>1>det 5>2>nsubj 7>2>nsubj 5>3>aux 5>4>aux 7>6>cc 5>7>conj:and 9>8>det 5>9>obj 11>10>case 5>11>obl:on 11>12>nummod 11>13>punct 11>14>obl:tmod 5>15>punct"
    val ARRESTED_AND_CHARGED = "The/the/DT defendant/defendant/NN was/be/VBD arrested/arrest/VBN and/and/CC charged/charge/VBN on/on/IN May/May/NNP/DATE 1/1/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ././." to
        "0>4>root 2>1>det 4>2>nsubj:pass 6>2>nsubj:pass 4>3>aux:pass 6>5>cc 4>6>conj:and 8>7>case 4>8>obl:on 8>9>nummod 8>10>punct 8>11>obl:tmod 4>12>punct"
    val ARGUES_ERRED = "The/the/DT plaintiff/plaintiff/NN argues/argue/VBZ that/that/IN the/the/DT trial/trial/NN court/court/NN erred/err/VBD ././." to
        "0>3>root 2>1>det 3>2>nsubj 8>4>mark 7>5>det 7>6>compound 8>7>nsubj 3>8>ccomp 3>9>punct"
    val BEFORE_THE_NOTICE = "The/the/DT trial/trial/NN court/court/NN did/do/VBD not/not/RB rule/rule/VB on/on/IN the/the/DT motion/motion/NN before/before/IN the/the/DT plaintiff/plaintiff/NN filed/file/VBD a/a/DT notice/notice/NN of/of/IN appeal/appeal/NN ././." to
        "0>6>root 3>1>det 3>2>compound 6>3>nsubj 6>4>aux 6>5>advmod 9>7>case 9>8>det 6>9>obl:on 13>10>mark 12>11>det 13>12>nsubj 6>13>advcl:before 15>14>det 13>15>obj 17>16>case 15>17>nmod:of 6>18>punct"
    val NEITHER_FILED = "Neither/neither/CC the/the/DT plaintiff/plaintiff/NN nor/nor/CC the/the/DT defendant/defendant/NN filed/file/VBD a/a/DT brief/brief/NN ././." to
        "0>7>root 3>1>cc:preconj 3>2>det 7>3>nsubj 6>4>cc 6>5>det 3>6>conj:nor 7>6>nsubj 9>8>det 7>9>obj 7>10>punct"
    val IS_FILED = "A/a/DT notice/notice/NN of/of/IN appeal/appeal/NN is/be/VBZ filed/file/VBN with/with/IN the/the/DT clerk/clerk/NN/TITLE of/of/IN the/the/DT court/court/NN ././." to
        "0>6>root 2>1>det 6>2>nsubj:pass 4>3>case 2>4>nmod:of 6>5>aux:pass 9>7>case 9>8>det 6>9>obl:with 12>10>case 12>11>det 9>12>nmod:of 6>13>punct"
    val ALLEGEDLY_FILED = "The/the/DT defendant/defendant/NN allegedly/allegedly/RB filed/file/VBD the/the/DT motion/motion/NN on/on/IN May/May/NNP/DATE 1/1/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ././." to
        "0>4>root 2>1>det 4>2>nsubj 4>3>advmod 6>5>det 4>6>obj 8>7>case 4>8>obl:on 8>9>nummod 8>10>punct 8>11>obl:tmod 4>12>punct"
    val NOT_ONLY_GRANTED = "The/the/DT trial/trial/NN court/court/NN not/not/RB only/only/RB granted/grant/VBN the/the/DT motion/motion/NN but/but/CC dismissed/dismiss/VBD the/the/DT complaint/complaint/NN on/on/IN May/May/NNP/DATE 1/1/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ././." to
        "0>6>root 3>1>det 3>2>compound 6>3>nsubj 10>3>nsubj 5>4>advmod 6>5>cc:preconj 8>7>det 6>8>obj 10>9>cc 6>10>conj:but 12>11>det 10>12>obj 14>13>case 12>14>nmod:on 14>15>nummod 14>16>punct 14>17>obl:tmod 6>18>punct"
    val HEARING_IS_SET = "A/a/DT hearing/hearing/NN is/be/VBZ set/set/VBN for/for/IN June/June/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2026/2026/CD/DATE ././." to
        "0>4>root 2>1>det 4>2>nsubj:pass 4>3>aux:pass 6>5>case 4>6>obl:for 6>7>nummod 6>8>punct 6>9>nummod 4>10>punct"
    val NOT_UNTIL_AFTER_STANZA = "Instead/instead/RB ,/,/, Mother/mother/NNP/PERSON did/do/VBD not/not/RB raise/raise/VB this/this/DT argument/argument/NN until/until/IN over/over/RB a/a/DT/DURATION year/year/NN/DURATION after/after/IN filing/file/VBG her/her/PRP$ answer/answer/NN ,/,/, on/on/IN April/April/NNP/DATE 25/25/CD/DATE ,/,/,/DATE 2012/2012/CD/DATE ././." to
        "6>1>advmod 1>2>punct 6>3>nsubj 6>4>aux 6>5>advmod 0>6>root 8>7>det 6>8>obj 12>9>case 12>10>advmod 12>11>det 6>12>obl:until 14>13>mark 6>14>advcl:after 16>15>nmod:poss 14>16>obj 20>17>punct 20>18>case 20>19>compound 14>20>obl:on 22>21>punct 20>22>nmod:unmarked 6>23>punct"
    val BEFORE_HE_ANSWERED = "The/the/DT court/court/NN ruled/rule/VBD before/before/IN the/the/DT defendant/defendant/NN filed/file/VBD his/he/PRP$ answer/answer/NN on/on/IN May/May/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ././." to
        "0>3>root 2>1>det 3>2>nsubj 7>4>mark 6>5>det 7>6>nsubj 3>7>advcl:before 9>8>nmod:poss 7>9>obj 11>10>case 7>11>obl:on 11>12>nummod 11>13>punct 11>14>obl:tmod 3>15>punct"
    val HELD_AS_FOLLOWS = "The/the/DT trial/trial/NN court/court/NN entered/enter/VBD its/its/PRP$ order/order/NN on/on/IN May/May/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ,/,/, it/it/PRP held/hold/VBD as/as/IN follows/follow/VBZ ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 6>5>nmod:poss 4>6>obj 8>7>case 4>8>obl:on 8>9>nummod 8>10>punct 8>11>obl:tmod 4>12>punct 14>13>nsubj 4>14>parataxis 16>15>case 14>16>obl:as 4>17>punct"
    val SCHEDULED_WOULD_BE = "The/the/DT plaintiff/plaintiff/NN argued/argue/VBD that/that/IN a/a/DT hearing/hearing/NN scheduled/schedule/VBN for/for/IN May/May/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE would/would/MD be/be/VB too/too/RB late/late/JJ ././." to
        "0>3>root 2>1>det 3>2>nsubj 16>4>mark 6>5>det 16>6>nsubj 6>7>acl 9>8>case 7>9>obl:for 9>10>nummod 9>11>punct 9>12>obl:tmod 16>13>aux 16>14>cop 16>15>advmod 3>16>ccomp 3>17>punct"
    val STRAY_MARK_STANZA = "Howell/Howell/NNP/PERSON filed/file/VBD a/a/DT complaint/complaint/NN against/against/IN Smith/Smith/NNP/ORGANIZATION Inc./Inc./NNP/ORGANIZATION (/(/-LRB- “/\"/`` Smith/Smith/NNP ”/\"/'' )/)/-RRB- and/and/CC its/its/PRP$ owner/owner/NN/TITLE (/(/-LRB- ‘/'/`` the/the/DT Company/Company/NNP ,/,/, ”/\"/'' on/on/IN April/April/NNP/DATE 7/7/CD/DATE ,/,/,/DATE 2007/2007/CD/DATE ././." to
        "2>1>nsubj 0>2>root 4>3>det 2>4>obj 6>5>case 4>6>nmod:against 6>7>nmod:desc 10>8>punct 10>9>punct 6>10>appos 10>11>punct 10>12>punct 15>13>cc 15>14>nmod:poss 4>15>nmod:against 6>15>conj:and 19>16>punct 19>17>punct 19>18>det 15>19>appos 19>20>punct 19>21>punct 24>22>case 24>23>compound 15>24>nmod:on 26>25>punct 24>26>nmod:unmarked 2>27>punct"
    val NEITHER_PARTY = "Neither/neither/DT party/party/NN filed/file/VBD a/a/DT brief/brief/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 3>6>punct"
    val NOT_ONLY_GRANTED_STANZA = "The/the/DT trial/trial/NN court/court/NN not/not/RB only/only/RB granted/grant/VBD the/the/DT motion/motion/NN but/but/CC dismissed/dismiss/VBD the/the/DT complaint/complaint/NN on/on/IN May/May/NNP/DATE 1/1/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ././." to
        "3>1>det 3>2>compound 6>3>nsubj 10>3>nsubj 6>4>advmod 6>5>advmod 0>6>root 8>7>det 6>8>obj 10>9>cc 6>10>conj:but 12>11>det 10>12>obj 15>13>case 15>14>compound 10>15>obl:on 15>16>punct 15>17>nmod:unmarked 6>18>punct"
    val DID_HE_FILE = "Did/do/VBD the/the/DT defendant/defendant/NN file/file/NN a/a/DT notice/notice/NN of/of/IN appeal/appeal/NN on/on/IN May/May/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ?/?/." to
        "0>4>root 4>1>aux 3>2>det 4>3>nsubj 6>5>det 4>6>obj 8>7>case 6>8>nmod:of 10>9>case 4>10>obl:on 10>11>nummod 10>12>punct 10>13>obl:tmod 4>14>punct"
    val DID_IT_ERR_WHEN = "Did/do/VBD the/the/DT trial/trial/NN court/court/NN err/err/VB when/when/WRB it/it/PRP granted/grant/VBD the/the/DT motion/motion/NN on/on/IN May/May/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ?/?/." to
        "0>5>root 5>1>aux 4>2>det 4>3>compound 5>4>nsubj 8>6>advmod 8>7>nsubj 5>8>advcl 10>9>det 8>10>obj 12>11>case 8>12>obl:on 12>13>nummod 12>14>punct 12>15>nummod 5>16>punct"
    val NOR_DID_IT_STANZA = "No/no/DT credit/credit/NN was/be/VBD given/give/VBN ,/,/, nor/nor/CC did/do/VBD the/the/DT bank/bank/NN account/account/VB for/for/IN the/the/DT sale/sale/NN ././." to
        "2>1>det 4>2>nsubj:pass 4>3>aux:pass 0>4>root 10>5>punct 10>6>cc 10>7>aux 9>8>det 10>9>nsubj 4>10>conj:nor 13>11>case 13>12>det 10>13>obl:for 4>14>punct"
    val IN_NO_WAY = "The/the/DT rights/right/NNS of/of/IN Hartford/Hartford/NNP/CITY are/be/VBP in/in/IN no/no/DT way/way/NN diminished/diminish/VBN ././." to
        "0>9>root 2>1>det 9>2>nsubj:pass 4>3>case 2>4>nmod:of 9>5>aux:pass 8>6>case 8>7>det 9>8>obl:in 9>10>punct"
    val AT_NO_TIME = "At/at/IN no/no/DT time/time/NN did/do/VBD the/the/DT defendant/defendant/NN answer/answer/VB the/the/DT complaint/complaint/NN ././." to
        "0>7>root 3>1>case 3>2>det 7>3>obl:at 7>4>aux 6>5>det 7>6>nsubj 9>8>det 7>9>obj 7>10>punct"
    val WITH_NO_OBJECTION = "With/with/IN no/no/DT objection/objection/NN from/from/IN the/the/DT plaintiff/plaintiff/NN ,/,/, the/the/DT court/court/NN granted/grant/VBD the/the/DT motion/motion/NN ././." to
        "0>10>root 3>1>case 3>2>det 10>3>obl:with 6>4>case 6>5>det 3>6>nmod:from 10>7>punct 9>8>det 10>9>nsubj 12>11>det 10>12>obj 10>13>punct"
    val LIABLE_IF_WHEN = "An/a/DT employer/employer/NN is/be/VBZ liable/liable/JJ if/if/IN the/the/DT agent/agent/NN acted/act/VBD within/within/IN his/he/PRP$ duties/duty/NNS when/when/WRB the/the/DT injury/injury/NN occurred/occur/VBD ././." to
        "0>4>root 2>1>det 4>2>nsubj 4>3>cop 8>5>mark 7>6>det 8>7>nsubj 4>8>advcl:if 11>9>case 11>10>nmod:poss 8>11>obl:within 15>12>advmod 14>13>det 15>14>nsubj 8>15>advcl 4>16>punct"
    val PARTY_TO_WHOM = "The/the/DT party/party/NN to/to/TO whom/whom/WP the/the/DT promise/promise/NN was/be/VBD made/make/VBN must/must/MD have/have/VB been/be/VBN ignorant/ignorant/JJ of/of/IN the/the/DT truth/truth/NN ././." to
        "0>12>root 2>1>det 8>2>obl:to 12>2>nsubj 4>3>case 2>4>ref 6>5>det 8>6>nsubj:pass 8>7>aux:pass 2>8>acl:relcl 12>9>aux 12>10>aux 12>11>cop 15>13>case 15>14>det 12>15>obl:of 12>16>punct"
    val ALLEGATION_OF = "Grisoni/Grisoni/NNP/PERSON filed/file/VBD an/a/DT answer/answer/NN that/that/WDT included/include/VBD an/a/DT allegation/allegation/NN of/of/IN damages/damages/NNS suffered/suffer/VBN by/by/IN him/he/PRP ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>4>nsubj 4>5>ref 4>6>acl:relcl 8>7>det 11>8>nsubj 10>9>case 8>10>nmod:of 6>11>dep 13>12>case 11>13>obl:by 2>14>punct"
    val WHEN_DENIED = "When/when/WRB a/a/DT request/request/NN has/have/VBZ been/be/VBN denied/deny/VBN ,/,/, the/the/DT citizen/citizen/NN is/be/VBZ entitled/entitle/VBN to/to/TO review/review/VB ././." to
        "0>11>root 6>1>advmod 3>2>det 6>3>nsubj:pass 6>4>aux 6>5>aux:pass 11>6>advcl 11>7>punct 9>8>det 11>9>nsubj:pass 13>9>nsubj:xsubj 11>10>aux:pass 13>12>mark 11>13>xcomp 11>14>punct"
    val EXTENT_TO_WHICH = "The/the/DT court/court/NN considered/consider/VBD the/the/DT extent/extent/NN to/to/TO which/which/WDT the/the/DT publicity/publicity/NN had/have/VBD circulated/circulate/VBN ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 11>5>obl:to 7>6>case 5>7>ref 9>8>det 11>9>nsubj 11>10>aux 5>11>acl:relcl 3>12>punct"
    val HAD_HE_NOT_BEEN = "Other/other/JJ full/full/JJ -/-/HYPH time/time/NN Dayco/Dayco/NNP/ORGANIZATION employees/employee/NNS would/would/MD have/have/VB been/be/VBN required/require/VBN to/to/TO perform/perform/VB Mr./Mr./NNP King/King/NNP/PERSON ’s/'s/POS duties/duty/NNS had/have/VBD Mr./Mr./NNP King/King/NNP/PERSON not/not/RB been/be/VBN at/at/IN work/work/NN ././." to
        "0>23>root 6>1>amod 4>2>amod 4>3>punct 6>4>compound 6>5>compound 10>6>nsubj:pass 12>6>nsubj:xsubj 10>7>aux 10>8>aux 10>9>aux:pass 23>10>dep 12>11>mark 10>12>xcomp 14>13>compound 16>14>nmod:poss 14>15>case 12>16>obj 23>17>aux 19>18>compound 23>19>nsubj 23>20>advmod 23>21>cop 23>22>case 23>24>punct"
    val HAD_HE_NOT_BEEN_STANZA = "Other/other/JJ full/full/JJ -/-/HYPH time/time/NN Dayco/Dayco/NNP/ORGANIZATION employees/employee/NNS would/would/MD have/have/VB been/be/VBN required/require/VBN to/to/TO perform/perform/VB Mr./Mr./NNP King/King/NNP/PERSON ’s/'s/POS duties/duty/NNS had/have/VBD Mr./Mr./NNP King/King/NNP/PERSON not/not/RB been/be/VBN at/at/IN work/work/NN ././." to
        "6>1>amod 4>2>amod 2>3>punct 6>4>compound 6>5>compound 10>6>nsubj:pass 12>6>nsubj:xsubj 10>7>aux 10>8>aux 10>9>aux:pass 0>10>root 12>11>mark 10>12>xcomp 14>13>nmod:desc 16>14>nmod:poss 14>15>case 12>16>obj 23>17>aux 19>18>nmod:desc 23>19>nsubj 23>20>advmod 23>21>cop 23>22>case 12>23>advcl:at 10>24>punct"
    val INJURY_IN_A_RULE_STANZA = "The/the/DT Doctrine/Doctrine/NNP of/of/IN Respondeat/Respondeat/NNP Superior/Superior/NN/TITLE Under/under/IN the/the/DT doctrine/doctrine/NN of/of/IN respondeat/respondeat/NN superior/superior/JJ ,/,/, a/a/DT principal/principal/NN/TITLE can/can/MD be/be/VB held/hold/VBN vicariously/vicariously/RB liable/liable/JJ for/for/IN the/the/DT tortious/tortious/JJ conduct/conduct/NN of/of/IN its/its/PRP$ agent/agent/NN if/if/IN the/the/DT agent/agent/NN was/be/VBD acting/act/VBG on/on/IN the/the/DT principal/principal/NN/TITLE ’s/'s/POS business/business/NN and/and/CC within/within/IN the/the/DT scope/scope/NN of/of/IN his/his/PRP$ or/or/CC her/her/PRP$ employment/employment/NN when/when/WRB the/the/DT injury/injury/NN occurred/occur/VBD ././." to
        "2>1>det 5>2>compound 4>3>case 2>4>nmod:of 17>5>nsubj:pass 8>6>case 8>7>det 5>8>nmod:under 10>9>case 8>10>nmod:of 10>11>amod 17>12>punct 14>13>det 17>14>nsubj:pass 17>15>aux 17>16>aux:pass 0>17>root 19>18>advmod 17>19>xcomp 23>20>case 23>21>det 23>22>amod 19>23>obl:for 26>24>case 26>25>nmod:poss 23>26>nmod:of 31>27>mark 29>28>det 31>29>nsubj 31>30>aux 17>31>advcl:if 36>32>case 34>33>det 36>34>nmod:poss 34>35>case 31>36>obl:on 40>37>cc 40>38>case 40>39>det 31>40>obl:on 36>40>conj:and 45>41>case 45>42>nmod:poss 44>43>cc 42>44>conj:or 45>44>nmod:poss 40>45>nmod:of 49>46>advmod 48>47>det 49>48>nsubj 40>49>acl 17>50>punct"
    val DAMAGES_ALLEGED_STANZA = "On/on/IN July/July/NNP/DATE 15/15/CD/DATE ,/,/,/DATE 1999/1999/CD/DATE ,/,/, Grisoni/Grisoni/NNP/PERSON filed/file/VBD a/a/DT motion/motion/NN with/with/IN the/the/DT trial/trial/NN court/court/NN to/to/TO amend/amend/VB and/and/CC supplement/supplement/VB his/his/PRP$ Answer/answer/NN to/to/TO include/include/VB an/a/DT allegation/allegation/NN of/of/IN damages/damage/NNS suffered/suffer/VBN as/as/IN a/a/DT result/result/NN of/of/IN the/the/DT wrongfully/wrongfully/RB issued/issue/VBN injunction/injunction/NN ,/,/, as/as/RB well/well/RB as/as/IN a/a/DT request/request/NN for/for/IN punitive/punitive/JJ damages/damage/NNS ././." to
        "3>1>case 3>2>compound 8>3>obl:on 5>4>punct 3>5>nmod:unmarked 3>6>punct 8>7>nsubj 0>8>root 10>9>det 8>10>obj 14>11>case 14>12>det 14>13>compound 10>14>nmod:with 16>15>mark 8>16>advcl:to 18>17>cc 8>18>advcl:to 16>18>conj:and 20>19>nmod:poss 16>20>obj 22>21>mark 16>22>advcl:to 24>23>det 22>24>obj 26>25>case 24>26>nmod:of 26>27>acl 30>28>case 30>29>det 27>30>obl:as 35>31>case 35>32>det 34>33>advmod 35>34>amod 30>35>nmod:of 41>36>punct 41>37>cc 37>38>fixed 37>39>fixed 41>40>det 22>41>obj 24>41>conj:and 44>42>case 44>43>amod 41>44>nmod:for 8>45>punct"
    val REQUEST_DENIED = "When/when/WRB a/a/DT citizen/citizen/NN ’s/'s/POS records/record/NNS request/request/NN has/have/VBZ been/be/VBN denied/deny/VBN “/“/`` in/in/IN whole/whole/JJ or/or/CC in/in/IN part/part/NN [/[/-LRB- ,/,/, ]/]/-RRB- ”/”/'' the/the/DT citizen/citizen/NN is/be/VBZ entitled/entitle/VBN to/to/IN “/“/`` obtain/obtain/VB judicial/judicial/JJ review/review/NN of/of/IN the/the/DT actions/action/NNS taken/take/VBN to/to/TO deny/deny/VB the/the/DT access/access/NN ././. ”/”/''" to
        "9>1>advmod 3>2>det 6>3>nmod:poss 3>4>case 6>5>compound 9>6>nsubj:pass 9>7>aux 9>8>aux:pass 0>9>root 9>10>punct 23>11>mark 23>12>dep 15>13>cc 15>14>case 12>15>conj:or 23>15>dep 23>16>punct 23>17>punct 23>18>punct 23>19>punct 21>20>det 23>21>nsubj:pass 23>22>aux:pass 9>23>advcl:in 26>24>mark 26>25>punct 23>26>advcl:to 28>27>amod 26>28>obj 31>29>case 31>30>det 28>31>nmod:of 31>32>acl 34>33>mark 32>34>xcomp 36>35>det 34>36>obj 9>37>punct 9>38>punct"
    val REQUEST_DENIED_STANZA = "When/when/WRB a/a/DT citizen/citizen/NN ’s/'s/POS records/record/NNS request/request/NN has/have/VBZ been/be/VBN denied/deny/VBN “/\"/`` in/in/IN whole/whole/JJ or/or/CC in/in/IN part/part/NN [/[/-LRB- ,/,/, ]/]/-RRB- ”/\"/'' the/the/DT citizen/citizen/NN is/be/VBZ entitled/entitled/JJ to/to/TO “/\"/`` obtain/obtain/VB judicial/judicial/JJ review/review/NN of/of/IN the/the/DT actions/action/NNS taken/take/VBN to/to/TO deny/deny/VB the/the/DT access/access/NN ././. ”/\"/''" to
        "9>1>advmod 3>2>det 6>3>nmod:poss 3>4>case 6>5>compound 9>6>nsubj:pass 9>7>aux 9>8>aux:pass 23>9>advcl 12>10>punct 12>11>case 9>12>obl:in 14>13>cc 15>14>case 12>15>conj 17>16>punct 12>17>punct 17>18>punct 12>19>punct 21>20>det 23>21>nsubj 26>21>nsubj:xsubj 23>22>cop 0>23>root 26>24>mark 26>25>punct 23>26>xcomp 28>27>amod 26>28>obj 31>29>case 31>30>det 28>31>nmod:of 31>32>acl 34>33>mark 32>34>advcl:to 36>35>det 34>36>obj 26>37>punct 26>38>punct"
    val MAY_RECOVER_WHEN = "A/a/DT party/party/NN may/may/MD recover/recover/VB damages/damages/NNS when/when/WRB he/he/PRP relied/rely/VBD on/on/IN the/the/DT promise/promise/NN ././." to
        "0>4>root 2>1>det 4>2>nsubj 4>3>aux 4>5>obj 8>6>advmod 8>7>nsubj 4>8>advcl 11>9>case 11>10>det 8>11>obl:on 4>12>punct"
    val ORDERED_BY_A_DAY_STANZA = "Plaintiff/Plaintiff/NNP was/be/VBD ordered/order/VBN to/to/TO file/file/VB its/its/PRP$ response/response/NN by/by/IN June/June/NNP/DATE 26/26/CD/DATE ,/,/,/DATE 2015/2015/CD/DATE ,/,/, and/and/CC AllStates/AllState/NNP was/be/VBD ordered/order/VBN to/to/TO file/file/VB its/its/PRP$ reply/reply/NN no/no/RB later/late/RBR than/than/IN July/July/NNP/DATE 2/2/CD/DATE ,/,/,/DATE 2015/2015/CD/DATE ././." to
        "3>1>nsubj:pass 5>1>nsubj:xsubj 3>2>aux:pass 0>3>root 5>4>mark 3>5>xcomp 7>6>nmod:poss 5>7>obj 10>8>case 10>9>nmod:unmarked 5>10>obl:by 12>11>punct 10>12>nmod:unmarked 17>13>punct 17>14>cc 17>15>nsubj:pass 19>15>nsubj:xsubj 17>16>aux:pass 3>17>conj:and 19>18>mark 17>19>xcomp 21>20>nmod:poss 19>21>obj 23>22>advmod 19>23>advmod 26>24>case 26>25>nmod:unmarked 23>26>obl:than 28>27>punct 26>28>nmod:unmarked 3>29>punct"
    val REPLY_FILED = "However/however/RB ,/,/, the/the/DT reply/reply/NN was/be/VBD not/not/RB filed/file/VBN with/with/IN the/the/DT clerk/clerk/NN/TITLE until/until/IN July/July/NNP/DATE 6/6/CD/DATE ,/,/,/DATE 2015/2015/CD/DATE ././." to
        "0>7>root 7>1>advmod 7>2>punct 4>3>det 7>4>nsubj:pass 7>5>aux:pass 7>6>advmod 10>8>case 10>9>det 7>10>obl:with 12>11>case 7>12>obl:until 12>13>nummod 12>14>punct 12>15>nummod 7>16>punct"
    val GRANTED_UNTIL_STANZA = "The/the/DT trial/trial/NN court/court/NN filed/file/VBD an/a/DT agreed/agree/VBN order/order/NN granting/grant/VBG Defendants/defendant/NNS/MISC until/until/IN March/March/NNP/DATE 14/14/CD/DATE ,/,/,/DATE 2012/2012/CD/DATE ,/,/, to/to/TO file/file/VB their/their/PRP$ answer/answer/NN ././." to
        "3>1>det 3>2>compound 4>3>nsubj 0>4>root 7>5>det 7>6>amod 4>7>obj 7>8>acl 8>9>obj 12>10>case 12>11>compound 8>12>obl:until 14>13>punct 12>14>nmod:unmarked 17>15>punct 17>16>mark 8>17>advcl:to 19>18>nmod:poss 17>19>obj 4>20>punct"
    val TIME_EXTENDED = "The/the/DT court/court/NN extended/extend/VBD the/the/DT time/time/NN for/for/IN filing/file/VBG the/the/DT transcript/transcript/NN until/until/IN November/November/NNP/DATE 12/12/CD/DATE ,/,/,/DATE 2010/2010/CD/DATE ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 7>6>case 5>7>acl:for 9>8>det 7>9>obj 11>10>case 7>11>obl:until 11>12>nummod 11>13>punct 11>14>obl:tmod 3>15>punct"
    val REPLY_TO_BE_FILED = "Any/any/DT reply/reply/NN by/by/IN AllStates/AllStates/NNP/PERSON was/be/VBD to/to/TO be/be/VB filed/file/VBN by/by/IN July/July/NNP/DATE 2/2/CD/DATE ,/,/,/DATE 2015/2015/CD/DATE ././." to
        "0>8>root 2>1>det 8>2>nsubj:pass 4>3>case 2>4>nmod:by 8>5>cop 8>6>mark 8>7>aux:pass 10>9>case 8>10>obl:agent 10>11>nummod 10>12>punct 10>13>nummod 8>14>punct"
    val PROPOSAL = "On/on/IN September/September/NNP/DATE 18/18/CD/DATE ,/,/,/DATE 2002/2002/CD/DATE ,/,/, the/the/DT grandparents/grandparent/NNS filed/file/VBD a/a/DT proposal/proposal/NN for/for/IN contact/contact/NN ././." to
        "0>9>root 2>1>case 9>2>obl:on 2>3>nummod 2>4>punct 2>5>obl:tmod 9>6>punct 8>7>det 9>8>nsubj 11>10>det 9>11>obj 13>12>case 11>13>nmod:for 9>14>punct"
    val ASSIGNED = "On/on/IN May/May/NNP/DATE 15/15/CD/DATE ,/,/,/DATE 2008/2008/CD/DATE ,/,/, the/the/DT Chief/Chief/NNP/TITLE Justice/Justice/NNP/TITLE assigned/assign/VBD Judge/Judge/NNP/TITLE Blackwood/Blackwood/NNP/PERSON to/to/TO hear/hear/VB the/the/DT case/case/NN ././." to
        "0>10>root 2>1>case 10>2>obl:on 2>3>nummod 2>4>punct 2>5>nummod 10>6>punct 9>7>det 9>8>compound 10>9>nsubj 12>11>compound 10>12>obj 14>12>nsubj:xsubj 14>13>mark 10>14>xcomp 16>15>det 14>16>obj 10>17>punct"
    val INVITED = "On/on/IN July/July/NNP/DATE 15/15/CD/DATE ,/,/,/DATE 2011/2011/CD/DATE ,/,/, the/the/DT trial/trial/NN court/court/NN invited/invite/VBD the/the/DT defendants/defendant/NNS to/to/TO renew/renew/VB their/they/PRP$ motion/motion/NN ././." to
        "0>10>root 2>1>case 10>2>obl:on 2>3>nummod 2>4>punct 2>5>nummod 10>6>punct 9>7>det 9>8>compound 10>9>nsubj 12>11>det 10>12>obj 14>12>nsubj:xsubj 14>13>mark 10>14>xcomp 16>15>nmod:poss 14>16>obj 10>17>punct"
    val GRANT_OF_THE_DAY_STANZA = "The/the/DT court/court/NN 's/'s/POS January/January/NNP/DATE 11/11/CD/DATE ,/,/,/DATE 2010/2010/CD/DATE grant/grant/NN of/of/IN the/the/DT petition/petition/NN was/be/VBD improper/improper/JJ ././." to
        "2>1>det 8>2>nmod:poss 2>3>case 5>4>nmod:unmarked 8>5>compound 5>6>punct 5>7>nmod:unmarked 13>8>nsubj 11>9>case 11>10>det 8>11>nmod:of 13>12>cop 0>13>root 13>14>punct"
    val ANSWER_OF_THE_DAY = "In/in/IN its/its/PRP$ April/April/NNP/DATE 4/4/CD/DATE ,/,/,/DATE 2004/2004/CD/DATE answer/answer/NN ,/,/, Howell/Howell/NNP/PERSON alleged/allege/VBD fault/fault/NN against/against/IN Fulmarque/Fulmarque/NNP/PERSON ././." to
        "0>10>root 7>1>case 7>2>nmod:poss 7>3>compound 3>4>nummod 3>5>punct 3>6>obl:tmod 10>7>obl:in 10>8>punct 10>9>nsubj 10>11>obj 13>12>case 11>13>nmod:against 10>14>punct"
    val DURING_THE_HEARING = "During/during/IN the/the/DT hearing/hearing/NN on/on/IN the/the/DT motion/motion/NN for/for/IN a/a/DT restraining/restrain/VBG order/order/NN on/on/IN July/July/NNP/DATE 18/18/CD/DATE ,/,/,/DATE 2007/2007/CD/DATE ,/,/, the/the/DT plaintiff/plaintiff/NN presented/present/VBD evidence/evidence/NN ././." to
        "0>19>root 3>1>case 3>2>det 19>3>obl:during 6>4>case 6>5>det 3>6>nmod:on 10>7>case 10>8>det 10>9>amod 6>10>nmod:for 12>11>case 10>12>nmod:on 12>13>nummod 12>14>punct 12>15>nummod 19>16>punct 18>17>det 19>18>nsubj 19>20>obj 19>21>punct"
    val AT_THE_HEARING = "At/at/IN the/the/DT hearing/hearing/NN on/on/IN May/May/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ,/,/, the/the/DT trial/trial/NN court/court/NN denied/deny/VBD the/the/DT motion/motion/NN ././." to
        "0>13>root 3>1>case 3>2>det 13>3>obl:at 5>4>case 3>5>nmod:on 5>6>nummod 5>7>punct 5>8>obl:tmod 13>9>punct 12>10>det 12>11>compound 13>12>nsubj 15>14>det 13>15>obj 13>16>punct"
    val WHEREIN = "A/a/DT hearing/hearing/NN was/be/VBD held/hold/VBN on/on/IN May/May/NNP/DATE 16/16/CD/DATE ,/,/,/DATE 2011/2011/CD/DATE ,/,/, wherein/wherein/WRB the/the/DT trial/trial/NN court/court/NN denied/deny/VBD the/the/DT continuance/continuance/NN ././." to
        "0>4>root 2>1>det 4>2>nsubj:pass 4>3>aux:pass 6>5>case 4>6>obl:on 6>7>nummod 6>8>punct 6>9>nummod 6>10>punct 15>11>advmod 14>12>det 14>13>compound 15>14>nsubj 6>15>acl:relcl 17>16>det 15>17>obj 4>18>punct"
    val DAY_PUT_FIRST = "On/on/IN November/November/NNP/DATE 30/30/CD/DATE ,/,/,/DATE 2000/2000/CD/DATE ,/,/, a/a/DT preliminary/preliminary/JJ hearing/hearing/NN was/be/VBD held/hold/VBN ,/,/, and/and/CC the/the/DT trial/trial/NN court/court/NN dismissed/dismiss/VBD the/the/DT charges/charge/NNS ././." to
        "0>11>root 2>1>case 11>2>obl:on 2>3>nummod 2>4>punct 2>5>nummod 11>6>punct 9>7>det 9>8>amod 11>9>nsubj:pass 11>10>aux:pass 11>12>punct 17>13>cc 16>14>det 16>15>compound 17>16>nsubj 11>17>conj:and 19>18>det 17>19>obj 11>20>punct"
    val DISMISSED_LATER_STANZA = "On/on/IN November/November/NNP/DATE 30/30/CD/DATE ,/,/,/DATE 2000/2000/CD/DATE ,/,/, the/the/DT plaintiff/plaintiff/NN filed/file/VBD a/a/DT complaint/complaint/NN ,/,/, and/and/CC the/the/DT trial/trial/NN court/court/NN later/late/RBR dismissed/dismiss/VBD the/the/DT case/case/NN ././." to
        "3>1>case 3>2>compound 9>3>obl:on 3>4>punct 3>5>nmod:unmarked 3>6>punct 8>7>det 9>8>nsubj 0>9>root 11>10>det 9>11>obj 18>12>punct 18>13>cc 16>14>det 16>15>compound 18>16>nsubj 18>17>advmod 9>18>conj:and 20>19>det 18>20>obj 9>21>punct"
    val ANSWER_FILED_STANZA = "Howell/Howell/NNP/PERSON alleged/allege/VBD fault/fault/NN against/against/IN Baker/Baker/NNP/PERSON in/in/IN an/a/DT answer/answer/NN filed/file/VBN September/September/NNP/DATE 4/4/CD/DATE ,/,/,/DATE 1997/1997/CD/DATE ././." to
        "2>1>nsubj 0>2>root 2>3>obj 5>4>case 3>5>nmod:against 8>6>case 8>7>det 2>8>obl:in 8>9>acl 11>10>nmod:unmarked 9>11>xcomp 11>12>punct 11>13>nmod:unmarked 2>14>punct"
    val AFTER_THE_MEETING_STANZA = "The/the/DT plaintiff/plaintiff/NN filed/file/VBD this/this/DT suit/suit/NN twelve/twelve/CD/DURATION days/day/NNS/DURATION after/after/IN the/the/DT meeting/meeting/NN on/on/IN June/June/NNP/DATE 28/28/CD/DATE ,/,/,/DATE 2007/2007/CD/DATE ././." to
        "2>1>det 3>2>nsubj 0>3>root 5>4>det 3>5>obj 7>6>nummod 10>7>nmod:unmarked 10>8>case 10>9>det 3>10>obl:after 13>11>case 13>12>compound 3>13>obl:on 13>14>punct 13>15>nmod:unmarked 3>16>punct"
    val SET_OFF = "Three/three/CD/DURATION years/year/NNS/DURATION after/after/IN the/the/DT litigation/litigation/NN settled/settle/VBD ,/,/, on/on/IN May/May/NNP/DATE 2/2/CD/DATE ,/,/,/DATE 2014/2014/CD/DATE ,/,/, the/the/DT plaintiff/plaintiff/NN filed/file/VBD a/a/DT petition/petition/NN ././." to
        "0>16>root 2>1>nummod 6>2>dep 6>3>mark 5>4>det 6>5>nsubj 16>6>advcl:after 6>7>punct 9>8>case 6>9>obl:on 9>10>nummod 9>11>punct 9>12>nummod 16>13>punct 15>14>det 16>15>nsubj 18>17>det 16>18>obj 16>19>punct"
    val CITED_REPORT = "See/see/VB State/State/NNP v./v./CC Howell/Howell/NNP/PERSON ,/,/, 2007/2007/CD/DATE WL/WL/NNP 2822921/2822921/CD/NUMBER (/(/-LRB- Tenn.Crim.App./Tenn.Crim.App./NNP ,/,/, filed/file/VBD September/September/NNP/DATE 26/26/CD/DATE ,/,/,/DATE 2007/2007/CD/DATE )/)/-RRB- ././." to
        "0>1>root 1>2>obj 4>3>cc 1>4>obj 2>4>conj:v. 4>5>punct 4>6>appos 6>7>dep 7>8>nummod 10>9>punct 7>10>appos 10>11>punct 10>12>dep 12>13>obl:tmod 13>14>nummod 13>15>punct 13>16>nummod 10>17>punct 1>18>punct"
    val GRAND_JURY = "On/on/IN August/August/NNP/DATE 27/27/CD/DATE ,/,/,/DATE 2012/2012/CD/DATE ,/,/, the/the/DT defendant/defendant/NN was/be/VBD indicted/indict/VBN by/by/IN the/the/DT White/White/NNP/MISC County/County/NNP/MISC Grand/Grand/NNP/MISC Jury/Jury/NNP/MISC ././." to
        "0>10>root 2>1>case 10>2>obl:on 2>3>nummod 2>4>punct 2>5>nummod 10>6>punct 8>7>det 10>8>nsubj:pass 10>9>aux:pass 16>11>case 16>12>det 14>13>compound 16>14>compound 16>15>compound 10>16>obl:agent 10>17>punct"
    val PUBLIC_HEARING = "The/the/DT planning/planning/NN commission/commission/NN held/hold/VBD a/a/DT public/public/JJ hearing/hearing/NN on/on/IN July/July/NNP/DATE 11/11/CD/DATE ,/,/,/DATE 2006/2006/CD/DATE ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 7>5>det 7>6>amod 4>7>obj 9>8>case 4>9>obl:on 9>10>nummod 9>11>punct 9>12>obl:tmod 4>13>punct"
    val WORK_ORDER = "The/the/DT company/company/NN received/receive/VBD the/the/DT December/December/NNP/DATE 9/9/CD/DATE ,/,/,/DATE 1998/1998/CD/DATE stop/stop/NN work/work/NN order/order/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 11>4>det 11>5>compound 5>6>nummod 5>7>punct 5>8>nummod 10>9>compound 11>10>compound 3>11>obj 3>12>punct"
    val DEADLINE_WAS = "The/the/DT deadline/deadline/NN for/for/IN discovery/discovery/NN requests/request/NNS was/be/VBD May/May/NNP/DATE 1/1/CD/DATE ,/,/,/DATE 2013/2013/CD/DATE ././." to
        "0>7>root 2>1>det 7>2>nsubj 5>3>case 5>4>compound 2>5>nmod:for 7>6>cop 7>8>nummod 7>9>punct 7>10>nummod 7>11>punct"
    val NEXT_DAY_STANZA = "The/the/DT/DATE next/next/JJ/DATE day/day/NN/DATE ,/,/,/DATE February/February/NNP/DATE 22/22/CD/DATE ,/,/,/DATE 2012/2012/CD/DATE ,/,/, Howell/Howell/NNP/PERSON appeared/appear/VBD before/before/IN the/the/DT Court/Court/NNP/ORGANIZATION of/of/IN/ORGANIZATION Criminal/criminal/NNP/ORGANIZATION Appeals/appeal/NNPS/ORGANIZATION ././." to
        "3>1>det 3>2>amod 11>3>obl:unmarked 6>4>punct 6>5>compound 3>6>appos 8>7>punct 6>8>nmod:unmarked 3>9>punct 11>10>nsubj 0>11>root 14>12>case 14>13>det 11>14>obl:before 17>15>case 17>16>amod 14>17>nmod:of 11>18>punct"
    val ORDER_SETTING_STANZA = "The/the/DT trial/trial/NN court/court/NN entered/enter/VBD an/a/DT order/order/NN setting/set/VBG the/the/DT motion/motion/NN for/for/IN hearing/hearing/NN on/on/IN May/May/NNP/DATE 4/4/CD/DATE ,/,/,/DATE 2015/2015/CD/DATE ././." to
        "3>1>det 3>2>compound 4>3>nsubj 0>4>root 6>5>det 4>6>obj 6>7>acl 9>8>det 7>9>obj 11>10>case 7>11>obl:for 14>12>case 14>13>compound 7>14>obl:on 16>15>punct 14>16>nmod:unmarked 4>17>punct"
    val MOVED_TO_AMEND = "Finova/Finova/NNP/ORGANIZATION moved/move/VBD to/to/TO amend/amend/VB the/the/DT judgment/judgment/NN on/on/IN August/August/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2004/2004/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>1>nsubj:xsubj 4>3>mark 2>4>xcomp 6>5>det 4>6>obj 8>7>case 4>8>obl:on 8>9>nummod 8>10>punct 8>11>obl:tmod 2>12>punct"
    val CITED_BY_REPORTER_STANZA = "The/the/DT trial/trial/NN court/court/NN relied/rely/VBD on/on/IN 2007/2007/CD/DATE WL/WL/NNP 2822921/2822921/CD/NUMBER (/(/-LRB- Tenn.Crim.App./Tenn.Crim.App./NNP ,/,/, filed/file/VBN September/September/NNP/DATE 26/26/CD/DATE ,/,/,/DATE 2007/2007/CD/DATE )/)/-RRB- ././." to
        "3>1>det 3>2>compound 4>3>nsubj 0>4>root 6>5>case 4>6>obl:on 6>7>nmod:unmarked 7>8>flat 10>9>punct 7>10>nmod:unmarked 12>11>punct 10>12>acl 14>13>nmod:unmarked 12>14>obl:unmarked 16>15>punct 14>16>nmod:unmarked 10>17>punct 4>18>punct"
    val IN_ANOTHER_CASE = "In/in/IN Peeler/Peeler/NNP/PERSON v./v./CC Luther/Luther/NNP ,/,/, the/the/DT trial/trial/NN court/court/NN granted/grant/VBD the/the/DT motion/motion/NN on/on/IN May/May/NNP/DATE 5/5/CD/DATE ,/,/,/DATE 2003/2003/CD/DATE ././." to
        "0>9>root 2>1>case 9>2>obl:in 4>3>cc 2>4>conj:v. 9>4>obl:in 9>5>punct 8>6>det 8>7>compound 9>8>nsubj 11>10>det 9>11>obj 13>12>case 11>13>nmod:on 13>14>nummod 13>15>punct 13>16>obl:tmod 9>17>punct"
    val ANOTHER_ANSWERED = "On/on/IN November/November/NNP/DATE 30/30/CD/DATE ,/,/,/DATE 2000/2000/CD/DATE ,/,/, the/the/DT plaintiff/plaintiff/NN filed/file/VBD a/a/DT complaint/complaint/NN ,/,/, and/and/CC the/the/DT defendant/defendant/NN answered/answer/VBD the/the/DT complaint/complaint/NN ././." to
        "0>9>root 2>1>case 9>2>obl:on 2>3>nummod 2>4>punct 2>5>nummod 9>6>punct 8>7>det 9>8>nsubj 11>10>det 9>11>obj 9>12>punct 16>13>cc 15>14>det 16>15>nsubj 9>16>conj:and 18>17>det 16>18>obj 9>19>punct"
    val ORDER_FILED = "The/the/DT Final/final/JJ Order/order/NN of/of/IN the/the/DT trial/trial/NN court/court/NN ,/,/, filed/file/VBD December/December/NNP/DATE 20/20/CD/DATE ,/,/,/DATE 2005/2005/CD/DATE ,/,/, states/state/VBZ as/as/IN follows/follow/VBZ ././." to
        "0>9>root 3>1>det 3>2>amod 9>3>nsubj 7>4>case 7>5>det 7>6>compound 3>7>nmod:of 3>8>punct 9>10>obl:tmod 10>11>nummod 10>12>punct 10>13>nummod 9>14>punct 9>15>dep 17>16>case 15>17>obl:as 9>18>punct"
    val REPLY_NAMED = "AllStates/allstate/NNS filed/file/VBD a/a/DT reply/reply/NN on/on/IN July/July/NNP/DATE 6/6/CD/DATE ,/,/,/DATE 2015/2015/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 2>6>obl:on 6>7>nummod 6>8>punct 6>9>nummod 2>10>punct"
    val STRIKING_THE_NOTICE_STANZA = "The/the/DT trial/trial/NN court/court/NN erred/err/VBD in/in/IN striking/strike/VBG the/the/DT March/March/NNP/DATE 10/10/CD/DATE ,/,/,/DATE 1999/1999/CD/DATE “/\"/`` Notice/notice/NN/ORGANIZATION of/of/IN/ORGANIZATION Joinder/Joinder/NNP/ORGANIZATION ”/\"/'' of/of/IN the/the/DT company/company/NN ././." to
        "3>1>det 3>2>compound 4>3>nsubj 0>4>root 6>5>mark 4>6>advcl:in 13>7>det 9>8>nmod:unmarked 6>9>obl:unmarked 9>10>punct 9>11>nmod:unmarked 13>12>punct 6>13>obj 15>14>case 13>15>nmod:of 13>16>punct 19>17>case 19>18>det 13>19>nmod:of 4>20>punct"
    val UNPUBLISHED_OPINION_STANZA = "The/the/DT court/court/NN previously/previously/RB/DATE dealt/deal/VBD with/with/IN the/the/DT charter/charter/NN/TITLE in/in/IN Burrell/Burrell/NNP/LOCATION v./v./NNP/LOCATION City/City/NNP/LOCATION of/of/IN Memphis/Memphis/NNP/CITY ,/,/, unpublished/unpublished/VBN opinion/opinion/NN filed/file/VBN August/August/NNP/DATE 16/16/CD/DATE ,/,/,/DATE 1989/1989/CD/DATE ././." to
        "2>1>det 4>2>nsubj 4>3>advmod 0>4>root 7>5>case 7>6>det 4>7>obl:with 16>8>case 16>9>compound 9>10>flat 16>11>compound 13>12>case 11>13>nmod:of 11>14>punct 16>15>amod 7>16>nmod:in 16>17>acl 19>18>nmod:unmarked 17>19>xcomp 19>20>punct 19>21>nmod:unmarked 4>22>punct"
    val RELYING_ON_A_CASE_STANZA = "The/the/DT trial/trial/NN court/court/NN ,/,/, relying/rely/VBG on/on/IN Burrell/Burrell/NNP/PERSON v./v./NNP City/City/NNP of/of/IN Memphis/Memphis/NNP/CITY ,/,/, dismissed/dismiss/VBD the/the/DT complaint/complaint/NN filed/file/VBN on/on/IN August/August/NNP/DATE 16/16/CD/DATE ,/,/,/DATE 1989/1989/CD/DATE ././." to
        "3>1>det 3>2>compound 13>3>nsubj 5>4>punct 3>5>acl 9>6>case 9>7>compound 7>8>flat 5>9>obl:on 11>10>case 9>11>nmod:of 3>12>punct 0>13>root 15>14>det 13>15>obj 15>16>acl 19>17>case 19>18>compound 16>19>obl:on 19>20>punct 19>21>nmod:unmarked 13>22>punct"
    val ANSWERED_JULY = "The/the/DT defendant/defendant/NN answered/answer/VBD the/the/DT complaint/complaint/NN on/on/IN July/July/NNP/DATE 20/20/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 7>6>case 5>7>nmod:on 7>8>nummod 7>9>punct 7>10>nummod 3>11>punct"
    val MOVED_TO_DISMISS = "The/the/DT defendant/defendant/NN filed/file/VBD a/a/DT motion/motion/NN to/to/TO dismiss/dismiss/VB on/on/IN May/May/NNP/DATE 20/20/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 7>5>nsubj:xsubj 7>6>mark 3>7>xcomp 9>8>case 7>9>obl:on 9>10>nummod 9>11>punct 9>12>nummod 3>13>punct"
    val DISMISSAL_DENIED = "The/the/DT trial/trial/NN court/court/NN denied/deny/VBD the/the/DT motion/motion/NN to/to/TO dismiss/dismiss/VB on/on/IN July/July/NNP/DATE 8/8/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 6>5>det 4>6>obj 8>6>nsubj:xsubj 8>7>mark 4>8>xcomp 10>9>case 8>10>obl:on 10>11>nummod 10>12>punct 10>13>nummod 4>14>punct"
    val AMENDED_COMPLAINT_JULY = "The/the/DT plaintiff/plaintiff/NN filed/file/VBD an/a/DT amended/amend/VBN complaint/complaint/NN on/on/IN July/July/NNP/DATE 10/10/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>3>root 2>1>det 3>2>nsubj 6>4>det 6>5>amod 3>6>obj 8>7>case 3>8>obl:on 8>9>nummod 8>10>punct 8>11>nummod 3>12>punct"
    val DAYCO_DENIED_JULY = "The/the/DT trial/trial/NN court/court/NN denied/deny/VBD Dayco/Dayco/NNP/ORGANIZATION 's/'s/POS motion/motion/NN to/to/TO dismiss/dismiss/VB on/on/IN July/July/NNP/DATE 8/8/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 7>5>nmod:poss 5>6>case 4>7>obj 9>7>nsubj:xsubj 9>8>mark 4>9>xcomp 11>10>case 9>11>obl:on 11>12>nummod 11>13>punct 11>14>nummod 4>15>punct"
    val HOWELL_ANSWERED = "Howell/Howell/NNP/PERSON answered/answer/VBD the/the/DT complaint/complaint/NN on/on/IN September/September/NNP/DATE 20/20/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 2>6>obl:on 6>7>nummod 6>8>punct 6>9>nummod 2>10>punct"
    val DAYCO_ANSWERED_SEPTEMBER = "Dayco/Dayco/NNP/ORGANIZATION answered/answer/VBD the/the/DT complaint/complaint/NN on/on/IN September/September/NNP/DATE 20/20/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 2>6>obl:on 6>7>nummod 6>8>punct 6>9>nummod 2>10>punct"
    val KILLED = "The/the/DT defendant/defendant/NN killed/kill/VBD the/the/DT victim/victim/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 3>6>punct"
    val SHOT_BY = "Miller/Miller/NNP/PERSON was/be/VBD shot/shoot/VBN by/by/IN the/the/DT security/security/NN/TITLE guard/guard/NN/TITLE ././." to
        "0>3>root 3>1>nsubj:pass 3>2>aux:pass 7>4>case 7>5>det 7>6>compound 3>7>obl:agent 3>8>punct"
    val INJURED_BY_NEGLIGENCE = "Baker/Baker/NNP/PERSON was/be/VBD injured/injure/VBN by/by/IN Howell/Howell/NNP/PERSON 's/'s/POS negligence/negligence/NN ././." to
        "0>3>root 3>1>nsubj:pass 3>2>aux:pass 7>4>case 7>5>nmod:poss 5>6>case 3>7>obl:agent 3>8>punct"
    val DIED_OF_NEGLIGENCE = "Baker/Baker/NNP/PERSON died/die/VBD as/as/IN a/a/DT result/result/NN of/of/IN the/the/DT defendant/defendant/NN 's/'s/POS negligence/negligence/NN ././." to
        "0>2>root 2>1>nsubj 5>3>case 5>4>det 2>5>obl:as 10>6>case 8>7>det 10>8>nmod:poss 8>9>case 5>10>nmod:of 2>11>punct"
    val CONVICTED_OF_MURDER = "The/the/DT jury/jury/NN convicted/convict/VBD the/the/DT defendant/defendant/NN of/of/IN the/the/DT first/first/JJ/ORDINAL degree/degree/NN premeditated/premeditated/JJ murder/murder/NN/CRIMINAL_CHARGE of/of/IN Donald/Donald/NNP/PERSON Williams/Williams/NNP/PERSON ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 9>6>case 9>7>det 9>8>amod 5>9>nmod:of 11>10>amod 9>11>dep 14>12>case 14>13>compound 11>14>nmod:of 3>15>punct"
    val CONVICTED_OF_COUNTS = "The/the/DT defendant/defendant/NN was/be/VBD convicted/convict/VBN of/of/IN two/two/CD/CRIMINAL_CHARGE counts/count/NNS/CRIMINAL_CHARGE of/of/IN/CRIMINAL_CHARGE aggravated/aggravated/JJ/CRIMINAL_CHARGE assault/assault/NN/CRIMINAL_CHARGE ././." to
        "0>4>root 2>1>det 4>2>nsubj:pass 4>3>aux:pass 7>5>case 7>6>nummod 4>7>obl:of 10>8>case 10>9>amod 7>10>nmod:of 4>11>punct"
    val CONVICTED_OF_ATTEMPT = "The/the/DT defendant/defendant/NN was/be/VBD convicted/convict/VBN of/of/IN attempted/attempt/VBN second/second/JJ/CRIMINAL_CHARGE degree/degree/NN/CRIMINAL_CHARGE murder/murder/NN/CRIMINAL_CHARGE ././." to
        "0>4>root 2>1>det 4>2>nsubj:pass 4>3>aux:pass 9>5>case 8>6>amod 8>7>amod 9>8>compound 4>9>obl:of 4>10>punct"
    val PLED_GUILTY = "Baltrip/Baltrip/NNP/PERSON pled/plead/VBD guilty/guilty/JJ to/to/IN assault/assault/NN/CRIMINAL_CHARGE ././." to
        "0>2>root 2>1>nsubj 2>3>xcomp 5>4>case 3>5>obl:to 2>6>punct"
    val BREACHED = "The/the/DT trial/trial/NN court/court/NN found/find/VBD that/that/IN Precision/Precision/NNP had/have/VBD breached/breach/VBN its/its/PRP\$ contract/contract/NN with/with/IN Hurd/Hurd/NNP/ORGANIZATION Lock/Lock/NNP/ORGANIZATION ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 8>5>mark 8>6>nsubj 8>7>aux 4>8>ccomp 10>9>nmod:poss 8>10>obj 13>11>case 13>12>compound 10>13>nmod:with 4>14>punct"
    val AGREED_TO_PAY = "Howell/Howell/NNP/PERSON agreed/agree/VBD to/to/TO pay/pay/VB the/the/DT commission/commission/NN ././." to
        "0>2>root 2>1>nsubj 4>1>nsubj:xsubj 4>3>mark 2>4>xcomp 6>5>det 4>6>obj 2>7>punct"
    val NOT_PAID = "Howell/Howell/NNP/PERSON did/do/VBD not/not/RB pay/pay/VB the/the/DT commission/commission/NN ././." to
        "0>4>root 4>1>nsubj 4>2>aux 4>3>advmod 6>5>det 4>6>obj 4>7>punct"
    val HIRED = "Dayco/Dayco/NNP/ORGANIZATION hired/hire/VBD Howell/Howell/NNP/PERSON ././." to
        "0>2>root 2>1>nsubj 2>3>obj 2>4>punct"
    val WAGES_NOT_PAID = "Dayco/Dayco/NNP/ORGANIZATION did/do/VBD not/not/RB pay/pay/VB Howell/Howell/NNP/PERSON his/he/PRP\$ wages/wages/NNS ././." to
        "0>4>root 4>1>nsubj 4>2>aux 4>3>advmod 4>5>iobj 7>6>nmod:poss 4>7>obj 4>8>punct"
    val HIRED_ATTORNEY = "Dayco/Dayco/NNP/ORGANIZATION hired/hire/VBD an/a/DT attorney/attorney/NN/TITLE ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 2>5>punct"
    val SOLD_HOUSE = "Howell/Howell/NNP/PERSON sold/sell/VBD the/the/DT house/house/NN to/to/IN Baker/Baker/NNP/PERSON ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 2>6>obl:to 2>7>punct"
    val CONCEALED_DEFECT = "Howell/Howell/NNP/PERSON concealed/conceal/VBD the/the/DT defect/defect/NN from/from/IN Baker/Baker/NNP/PERSON ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 2>6>obl:from 2>7>punct"
    val SOUGHT_INJUNCTION = "The/the/DT plaintiff/plaintiff/NN sought/seek/VBD an/a/DT injunction/injunction/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 3>6>punct"
    val BARRED_BY_LACHES = "The/the/DT trial/trial/NN court/court/NN found/find/VBD that/that/IN the/the/DT plaintiff/plaintiff/NN 's/'s/POS claim/claim/NN was/be/VBD barred/bar/VBN by/by/IN laches/laches/NN ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 11>5>mark 7>6>det 9>7>nmod:poss 7>8>case 11>9>nsubj:pass 11>10>aux:pass 4>11>ccomp 13>12>case 11>13>obl:agent 4>14>punct"
    val ORDINANCE_VIOLATES = "The/the/DT ordinance/ordinance/NN violates/violate/VBZ the/the/DT Fourteenth/fourteenth/JJ/ORDINAL Amendment/amendment/NN to/to/IN the/the/DT United/United/NNP/COUNTRY States/States/NNP/COUNTRY Constitution/Constitution/NNP ././." to
        "0>3>root 2>1>det 3>2>nsubj 6>4>det 6>5>amod 3>6>obj 11>7>case 11>8>det 10>9>compound 11>10>compound 6>11>nmod:to 3>12>punct"
    val DEPRIVED = "The/the/DT city/city/NN deprived/deprive/VBN Howell/Howell/NNP/PERSON of/of/IN his/he/PRP\$ property/property/NN without/without/IN due/due/JJ process/process/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 3>4>obj 7>5>case 7>6>nmod:poss 4>7>nmod:of 10>8>case 10>9>amod 3>10>obl:without 3>11>punct"
    val TESTIFIED_FALSELY = "Howell/Howell/NNP/PERSON testified/testify/VBD falsely/falsely/RB against/against/IN Baker/Baker/NNP/PERSON ././." to
        "0>2>root 2>1>nsubj 2>3>advmod 5>4>case 2>5>obl:against 2>6>punct"
    val NEVER_RETURNED_STANZA = "Bentley/Bentley/NNP/PERSON never/never/RB returned/return/VBD the/the/DT \$/\$/\$/MONEY 58,000/58000/CD/MONEY ././." to
        "3>1>nsubj 3>2>advmod 0>3>root 5>4>det 3>5>obj 5>6>nummod 3>7>punct"
    val IN_STATE_V_SMITH = "In/in/IN State/state/NN v./v./IN Smith/Smith/NNP/PERSON ,/,/, the/the/DT defendant/defendant/NN was/be/VBD convicted/convict/VBN of/of/IN theft/theft/NN/CRIMINAL_CHARGE ././." to
        "0>9>root 2>1>case 9>2>obl:in 4>3>case 2>4>nmod:v. 9>5>punct 7>6>det 9>7>nsubj:pass 9>8>aux:pass 11>10>case 9>11>obl:of 9>12>punct"
    val IN_SMITH = "In/in/IN Smith/Smith/NNP/PERSON ,/,/, the/the/DT defendant/defendant/NN was/be/VBD convicted/convict/VBN of/of/IN theft/theft/NN/CRIMINAL_CHARGE ././." to
        "0>7>root 2>1>case 7>2>obl:in 7>3>punct 5>4>det 7>5>nsubj:pass 7>6>aux:pass 9>8>case 7>9>obl:of 7>10>punct"
    val IN_THIS_CASE = "In/in/IN this/this/DT case/case/NN ,/,/, the/the/DT defendant/defendant/NN was/be/VBD convicted/convict/VBN of/of/IN theft/theft/NN/CRIMINAL_CHARGE ././." to
        "0>8>root 3>1>case 3>2>det 8>3>obl:in 8>4>punct 6>5>det 8>6>nsubj:pass 8>7>aux:pass 10>9>case 8>10>obl:of 8>11>punct"
    val CONVICTED_OF_THEFT = "The/the/DT defendant/defendant/NN was/be/VBD convicted/convict/VBN of/of/IN theft/theft/NN/CRIMINAL_CHARGE ././." to
        "0>4>root 2>1>det 4>2>nsubj:pass 4>3>aux:pass 6>5>case 4>6>obl:of 4>7>punct"
    val STATE_ALLEGED_KILLED = "The/the/DT State/state/NN alleged/allege/VBD that/that/IN Howell/Howell/NNP/PERSON killed/kill/VBD Baker/Baker/NNP/PERSON ././." to
        "0>3>root 2>1>det 3>2>nsubj 6>4>mark 6>5>nsubj 3>6>ccomp 6>7>obj 3>8>punct"
    val AGREED_TO_PAY_ALLIED = "The/the/DT county/county/NN agreed/agree/VBD to/to/TO pay/pay/VB Allied/Allied/NNP a/a/DT commission/commission/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>2>nsubj:xsubj 5>4>mark 3>5>xcomp 5>6>iobj 8>7>det 5>8>obj 3>9>punct"
    val CONVICTED_OF_MURDER_STANZA = "The/the/DT jury/jury/NN convicted/convict/VBD the/the/DT defendant/defendant/NN of/of/IN the/the/DT first/first/JJ/ORDINAL degree/degree/NN premeditated/premeditate/VBN murder/murder/NN/CRIMINAL_CHARGE of/of/IN Donald/Donald/NNP/PERSON Williams/Williams/NNP/PERSON ././." to
        "2>1>det 3>2>nsubj 0>3>root 5>4>det 3>5>obj 9>6>case 9>7>det 9>8>amod 5>9>nmod:of 11>10>amod 9>11>nmod 13>12>case 11>13>nmod:of 13>14>flat 3>15>punct"
    val COMPLAINT_FILED = "The/the/DT plaintiff/plaintiff/NN filed/file/VBD a/a/DT complaint/complaint/NN on/on/IN May/May/NNP/DATE 1/1/CD/DATE ,/,/,/DATE 2022/2022/CD/DATE ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 7>6>case 3>7>obl:on 7>8>nummod 7>9>punct 7>10>nummod 3>11>punct"
    val WAGES_PAID = "Dayco/Dayco/NNP/ORGANIZATION paid/pay/VBD Howell/Howell/NNP/PERSON his/he/PRP\$ wages/wages/NNS ././." to
        "0>2>root 2>1>nsubj 2>3>iobj 5>4>nmod:poss 2>5>obj 2>6>punct"
    val AGREED_IF = "Howell/Howell/NNP/PERSON agreed/agree/VBD to/to/TO pay/pay/VB the/the/DT commission/commission/NN if/if/IN Baker/Baker/NNP/PERSON sold/sell/VBD the/the/DT house/house/NN ././." to
        "0>2>root 2>1>nsubj 4>1>nsubj:xsubj 4>3>mark 2>4>xcomp 6>5>det 4>6>obj 9>7>mark 9>8>nsubj 4>9>advcl:if 11>10>det 9>11>obj 2>12>punct"
    val AGREED_UNLESS = "Unless/unless/IN Baker/Baker/NNP/PERSON objected/object/VBD ,/,/, Howell/Howell/NNP/PERSON agreed/agree/VBD to/to/TO repair/repair/VB the/the/DT roof/roof/NN ././." to
        "0>6>root 3>1>mark 3>2>nsubj 6>3>advcl:unless 6>4>punct 6>5>nsubj 8>5>nsubj:xsubj 8>7>mark 6>8>xcomp 10>9>det 8>10>obj 6>11>punct"
    val AGREED_PROVIDED = "Howell/Howell/NNP/PERSON promised/promise/VBD to/to/TO repair/repair/VB the/the/DT roof/roof/NN provided/provide/VBD that/that/IN Baker/Baker/NNP/PERSON paid/pay/VBD him/he/PRP ././." to
        "0>2>root 2>1>nsubj 4>1>nsubj:xsubj 4>3>mark 2>4>xcomp 6>5>det 4>6>obj 4>7>dep 10>8>mark 10>9>nsubj 7>10>ccomp 10>11>obj 2>12>punct"
    val AGREED_UPON = "Howell/Howell/NNP/PERSON agreed/agree/VBD to/to/TO pay/pay/VB the/the/DT commission/commission/NN upon/upon/IN the/the/DT sale/sale/NN of/of/IN the/the/DT house/house/NN ././." to
        "0>2>root 2>1>nsubj 4>1>nsubj:xsubj 4>3>mark 2>4>xcomp 6>5>det 4>6>obj 9>7>case 9>8>det 4>9>obl:upon 12>10>case 12>11>det 9>12>nmod:of 2>13>punct"
    val MINISTERIAL_DUTY = "The/the/DT clerk/clerk/NN/TITLE had/have/VBD a/a/DT ministerial/ministerial/JJ duty/duty/NN to/to/TO file/file/VB the/the/DT complaint/complaint/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 6>4>det 6>5>amod 3>6>obj 8>7>mark 3>8>ccomp 10>9>det 8>10>obj 3>11>punct"
    val DUTY_IS_MINISTERIAL = "The/the/DT clerk/clerk/NN/TITLE 's/'s/POS duty/duty/NN to/to/TO issue/issue/VB the/the/DT summons/summons/NNS is/be/VBZ ministerial/ministerial/JJ ././." to
        "0>10>root 2>1>det 4>2>nmod:poss 2>3>case 6>4>nsubj 6>5>mark 10>6>csubj 8>7>det 6>8>obj 10>9>cop 10>11>punct"
    val WAS_THE_DUTY = "It/it/PRP was/be/VBD the/the/DT ministerial/ministerial/JJ duty/duty/NN of/of/IN the/the/DT clerk/clerk/NN/TITLE to/to/TO issue/issue/VB the/the/DT summons/summons/NNS ././." to
        "0>5>root 5>1>nsubj 5>2>cop 5>3>det 5>4>amod 8>6>case 8>7>det 5>8>nmod:of 10>9>mark 5>10>acl:to 12>11>det 10>12>obj 5>13>punct"
    val REFUSED_THE_COMPLAINT = "The/the/DT clerk/clerk/NN/TITLE refused/refuse/VBD to/to/TO file/file/VB Howell/Howell/NNP/PERSON 's/'s/POS complaint/complaint/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>2>nsubj:xsubj 5>4>mark 3>5>xcomp 8>6>nmod:poss 6>7>case 5>8>obj 3>9>punct"
    val NO_OTHER_REMEDY = "Howell/Howell/NNP/PERSON has/have/VBZ no/no/DT other/other/JJ adequate/adequate/JJ remedy/remedy/NN ././." to
        "0>2>root 2>1>nsubj 6>3>det 6>4>amod 6>5>amod 2>6>obj 2>7>punct"
    val NO_REMEDY_AT_LAW = "The/the/DT plaintiff/plaintiff/NN has/have/VBZ no/no/DT adequate/adequate/JJ remedy/remedy/NN at/at/IN law/law/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 6>4>det 6>5>amod 3>6>obj 8>7>case 6>8>nmod:at 3>9>punct"
    val CLERK_AND_MASTER = "The/the/DT clerk/clerk/NN/TITLE and/and/CC master/master/NN refused/refuse/VBD to/to/TO file/file/VB Howell/Howell/NNP/PERSON 's/'s/POS complaint/complaint/NN ././." to
        "0>5>root 2>1>det 5>2>nsubj 7>2>nsubj:xsubj 4>3>cc 2>4>conj:and 5>4>nsubj 7>4>nsubj:xsubj 7>6>mark 5>7>xcomp 10>8>nmod:poss 8>9>case 7>10>obj 5>11>punct"
    val CLEAR_AND_UNAMBIGUOUS = "The/the/DT language/language/NN of/of/IN the/the/DT agreement/agreement/NN is/be/VBZ clear/clear/JJ and/and/CC unambiguous/unambiguous/JJ ././." to
        "0>7>root 2>1>det 7>2>nsubj 9>2>nsubj 5>3>case 5>4>det 2>5>nmod:of 7>6>cop 9>8>cc 7>9>conj:and 7>10>punct"
    val WE_FIND_AMBIGUOUS = "We/we/PRP find/find/VBP the/the/DT exculpatory/exculpatory/JJ language/language/NN in/in/IN the/the/DT agreement/agreement/NN to/to/TO be/be/VB overly/overly/RB broad/broad/JJ and/and/CC ambiguous/ambiguous/JJ ././." to
        "0>2>root 2>1>nsubj 5>3>det 5>4>amod 2>5>obj 12>5>nsubj:xsubj 8>6>case 8>7>det 5>8>nmod:in 12>9>mark 12>10>cop 12>11>advmod 2>12>xcomp 14>13>cc 2>14>xcomp 12>14>conj:and 2>15>punct"
    val NOT_AMBIGUOUS = "The/the/DT lease/lease/NN is/be/VBZ not/not/RB ambiguous/ambiguous/JJ ././." to
        "0>5>root 2>1>det 5>2>nsubj 5>3>cop 5>4>advmod 5>6>punct"
    val LATENT_AMBIGUITY = "The/the/DT contract/contract/NN contained/contain/VBD a/a/DT latent/latent/JJ ambiguity/ambiguity/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 6>4>det 6>5>amod 3>6>obj 3>7>punct"
    val WE_HOLD_VOID = "We/we/PRP hold/hold/VBP that/that/IN the/the/DT ordinance/ordinance/NN violates/violate/VBZ the/the/DT Fourteenth/fourteenth/JJ/ORDINAL Amendment/amendment/NN to/to/IN the/the/DT United/United/NNP/COUNTRY States/States/NNP/COUNTRY Constitution/Constitution/NNP ././." to
        "0>2>root 2>1>nsubj 6>3>mark 5>4>det 6>5>nsubj 2>6>ccomp 9>7>det 9>8>amod 6>9>obj 14>10>case 14>11>det 13>12>compound 14>13>compound 9>14>nmod:to 2>15>punct"
    val WE_DISAGREE = "We/we/PRP disagree/disagree/VBP that/that/IN Dayco/Dayco/NNP/ORGANIZATION breached/breach/VBD the/the/DT contract/contract/NN ././." to
        "0>2>root 2>1>nsubj 5>3>mark 5>4>nsubj 2>5>ccomp 7>6>det 5>7>obj 2>8>punct"
    val WE_CONCLUDE = "We/we/PRP conclude/conclude/VBP that/that/IN Dayco/Dayco/NNP/ORGANIZATION breached/breach/VBD the/the/DT contract/contract/NN ././." to
        "0>2>root 2>1>nsubj 5>3>mark 5>4>nsubj 2>5>ccomp 7>6>det 5>7>obj 2>8>punct"
    val DENIED_JURY = "The/the/DT trial/trial/NN court/court/NN denied/deny/VBD the/the/DT defendant/defendant/NN 's/'s/POS demand/demand/NN for/for/IN a/a/DT jury/jury/NN trial/trial/NN ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 6>5>det 8>6>nmod:poss 6>7>case 4>8>obj 12>9>case 12>10>det 12>11>compound 8>12>nmod:for 4>13>punct"
    val DENIED_SPEEDY = "The/the/DT State/State/NNP/ORGANIZATION denied/deny/VBD the/the/DT defendant/defendant/NN his/he/PRP\$ right/right/NN to/to/IN a/a/DT speedy/speedy/JJ trial/trial/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>iobj 7>6>nmod:poss 3>7>obj 11>8>case 11>9>det 11>10>amod 7>11>nmod:to 3>12>punct"
    val JAILED = "The/the/DT trial/trial/NN court/court/NN jailed/jail/VBN Howell/Howell/NNP/PERSON without/without/IN a/a/DT hearing/hearing/NN ././." to
        "0>4>root 3>1>det 3>2>compound 4>3>nsubj 4>5>obj 8>6>case 8>7>det 4>8>obl:without 4>9>punct"
    val BRIBED = "The/the/DT judge/judge/NN/TITLE accepted/accept/VBD a/a/DT bribe/bribe/NN from/from/IN Baker/Baker/NNP/PERSON ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 7>6>case 3>7>obl:from 3>8>punct"
    val ORALLY_AGREED = "Howell/Howell/NNP/PERSON orally/orally/RB agreed/agree/VBD to/to/TO sell/sell/VB the/the/DT farm/farm/NN to/to/IN Baker/Baker/NNP/PERSON ././." to
        "0>3>root 3>1>nsubj 5>1>nsubj:xsubj 3>2>advmod 5>4>mark 3>5>xcomp 7>6>det 5>7>obj 9>8>case 5>9>obl:to 3>10>punct"
    val ENTERED_CONTRACT = "Howell/Howell/NNP/PERSON and/and/CC Dayco/Dayco/NNP/ORGANIZATION entered/enter/VBD into/into/IN a/a/DT contract/contract/NN ././." to
        "0>4>root 4>1>nsubj 3>2>cc 1>3>conj:and 4>3>nsubj 7>5>case 7>6>det 4>7>obl:into 4>8>punct"
    val ORAL_SALE = "Howell/Howell/NNP/PERSON and/and/CC Baker/Baker/NNP/PERSON entered/enter/VBD into/into/IN an/a/DT oral/oral/JJ agreement/agreement/NN for/for/IN the/the/DT sale/sale/NN of/of/IN the/the/DT house/house/NN ././." to
        "0>4>root 4>1>nsubj 3>2>cc 1>3>conj:and 4>3>nsubj 8>5>case 8>6>det 8>7>amod 4>8>obl:into 11>9>case 11>10>det 8>11>nmod:for 14>12>case 14>13>det 11>14>nmod:of 4>15>punct"
    val NEVER_WRITTEN = "The/the/DT contract/contract/NN was/be/VBD never/never/RB reduced/reduce/VBN to/to/IN writing/writing/NN ././." to
        "0>5>root 2>1>det 5>2>nsubj:pass 5>3>aux:pass 5>4>advmod 7>6>case 5>7>obl:to 5>8>punct"
    val REFERRED_TO_MASTER = "The/the/DT case/case/NN was/be/VBD referred/refer/VBN to/to/IN the/the/DT special/special/JJ master/master/NN ././." to
        "0>4>root 2>1>det 4>2>nsubj:pass 4>3>aux:pass 8>5>case 8>6>det 8>7>amod 4>8>obl:to 4>9>punct"
    val A_CONTRACT_IS_CLEAR = "A/a/DT contract/contract/NN is/be/VBZ clear/clear/JJ and/and/CC unambiguous/unambiguous/JJ ././." to
        "0>4>root 2>1>det 4>2>nsubj 6>2>nsubj 4>3>cop 6>5>cc 4>6>conj:and 4>7>punct"
    val DUTY_IS_DISCRETIONARY = "The/the/DT clerk/clerk/NN/TITLE 's/'s/POS duty/duty/NN to/to/TO issue/issue/VB the/the/DT summons/summons/NNS is/be/VBZ discretionary/discretionary/JJ ././." to
        "0>10>root 2>1>det 4>2>nmod:poss 2>3>case 6>4>nsubj 6>5>mark 10>6>csubj 8>7>det 6>8>obj 10>9>cop 10>11>punct"
    val EMPLOYED_KING = "Pro-Man/Pro-Man/NNP employed/employ/VBD Plaintiff/Plaintiff/NNP ////HYPH Appellant/Appellant/NNP/PERSON Keith/Keith/NNP/PERSON King/King/NNP/PERSON and/and/CC assigned/assign/VBD him/he/PRP to/to/TO work/work/VB at/at/IN Dayco/Dayco/NNP/ORGANIZATION ././." to
        "0>2>root 2>1>nsubj 9>1>nsubj 5>3>compound 5>4>punct 7>5>compound 7>6>compound 2>7>obj 9>8>cc 2>9>conj:and 9>10>obj 12>10>nsubj:xsubj 12>11>mark 9>12>xcomp 14>13>case 12>14>obl:at 2>15>punct"
    val EMPLOYED_KING_STANZA = "Pro-Man/Pro-Man/NNP employed/employ/VBD Plaintiff/Plaintiff/NNP ////, Appellant/Appellant/NNP/PERSON Keith/Keith/NNP/PERSON King/King/NNP/PERSON and/and/CC assigned/assign/VBD him/he/PRP to/to/TO work/work/VB at/at/IN Dayco/Dayco/NNP/ORGANIZATION ././." to
        "2>1>nsubj 9>1>nsubj 0>2>root 6>3>compound 5>4>cc 3>5>conj:/ 6>5>compound 2>6>obj 6>7>flat 9>8>cc 2>9>conj:and 9>10>obj 12>10>nsubj:xsubj 12>11>mark 9>12>xcomp 14>13>case 12>14>obl:at 2>15>punct"
    val OPINION_CONVICTED = "OPINION/opinion/NN The/the/DT defendant/defendant/NN ,/,/, Ronald/Ronald/NNP/PERSON Prentice/Prentice/NNP/PERSON ,/,/, was/be/VBD convicted/convict/VBN of/of/IN two/two/CD/CRIMINAL_CHARGE counts/count/NNS/CRIMINAL_CHARGE of/of/IN/CRIMINAL_CHARGE aggravated/aggravated/JJ/CRIMINAL_CHARGE assault/assault/NN/CRIMINAL_CHARGE ././." to
        "0>9>root 3>1>compound 3>2>det 9>3>nsubj:pass 3>4>punct 6>5>compound 3>6>appos 3>7>punct 9>8>aux:pass 12>10>case 12>11>nummod 9>12>obl:of 15>13>case 15>14>amod 12>15>nmod:of 9>16>punct"
    val PARTIES_AGREED = "The/the/DT parties/party/NNS entered/enter/VBD into/into/IN an/a/DT agreement/agreement/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 6>4>case 6>5>det 3>6>obl:into 3>7>punct"
    val SIGNED_BY_TWO_STANZA = "The/the/DT contract/contract/NN was/be/VBD signed/sign/VBN by/by/IN Daniel/Daniel/NNP/PERSON and/and/CC by/by/IN Howell/Howell/NNP/PERSON ././." to
        "2>1>det 4>2>nsubj:pass 4>3>aux:pass 0>4>root 6>5>case 4>6>obl:agent 9>7>cc 9>8>case 4>9>obl:agent 6>9>conj:and 4>10>punct"
    val REACHED_SETTLEMENT = "Howell/Howell/NNP/PERSON and/and/CC Baker/Baker/NNP/PERSON reached/reach/VBD a/a/DT settlement/settlement/NN ././." to
        "0>4>root 4>1>nsubj 3>2>cc 1>3>conj:and 4>3>nsubj 6>5>det 4>6>obj 4>7>punct"
    val BREACHED_TERMS = "Howell/Howell/NNP/PERSON breached/breach/VBD the/the/DT terms/term/NNS of/of/IN the/the/DT contract/contract/NN ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 7>5>case 7>6>det 4>7>nmod:of 2>8>punct"
    val HIRED_TO_SURVEY = "Baker/Baker/NNP/PERSON hired/hire/VBD Howell/Howell/NNP/PERSON to/to/TO survey/survey/VB the/the/DT land/land/NN ././." to
        "0>2>root 2>1>nsubj 2>3>obj 5>3>nsubj:xsubj 5>4>mark 2>5>xcomp 7>6>det 5>7>obj 2>8>punct"
    val HIRED_TO_REPRESENT_STANZA = "Baker/Baker/NNP/PERSON hired/hire/VBD Howell/Howell/NNP/PERSON to/to/TO represent/represent/VB him/he/PRP ././." to
        "2>1>nsubj 0>2>root 2>3>obj 5>4>mark 2>5>advcl:to 5>6>obj 2>7>punct"
    val SOLD_CAR = "Howell/Howell/NNP/PERSON sold/sell/VBD the/the/DT car/car/NN ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 2>5>punct"
    val CONVEYED_MESSAGE = "Howell/Howell/NNP/PERSON conveyed/convey/VBD the/the/DT message/message/NN to/to/IN Baker/Baker/NNP/PERSON ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 2>6>obl:to 2>7>punct"
    val CONVEYED_LOT = "Howell/Howell/NNP/PERSON conveyed/convey/VBD the/the/DT lot/lot/NN to/to/IN Baker/Baker/NNP/PERSON ././." to
        "0>2>root 2>1>nsubj 4>3>det 2>4>obj 6>5>case 2>6>obl:to 2>7>punct"
    val KILLED_IN_ACCIDENT = "Baker/Baker/NNP/PERSON was/be/VBD killed/kill/VBN in/in/IN the/the/DT accident/accident/NN/CAUSE_OF_DEATH ././." to
        "0>3>root 3>1>nsubj:pass 3>2>aux:pass 6>4>case 6>5>det 3>6>obl:in 3>7>punct"
    val COMPLAINT_NAMED = "The/the/DT plaintiff/plaintiff/NN filed/file/VBD a/a/DT complaint/complaint/NN which/which/WDT named/name/VBD two/two/CD/NUMBER doctors/doctor/NNS as/as/IN employees/employee/NNS of/of/IN the/the/DT defendant/defendant/NN who/who/WP negligently/negligently/RB caused/cause/VBD the/the/DT death/death/NN of/of/IN a/a/DT patient/patient/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>det 3>5>obj 7>5>nsubj 5>6>ref 5>7>acl:relcl 9>8>nummod 7>9>obj 11>10>case 7>11>obl:as 14>12>case 14>13>det 11>14>nmod:of 17>14>nsubj 14>15>ref 17>16>advmod 14>17>acl:relcl 19>18>det 17>19>obj 22>20>case 22>21>det 19>22>nmod:of 3>23>punct"
    val CONTRACT_SIGNED_BY = "A/a/DT contract/contract/NN signed/sign/VBN by/by/IN Howell/Howell/NNP/PERSON governs/govern/VBZ the/the/DT sale/sale/NN ././." to
        "0>3>root 2>1>det 3>2>nsubj 5>4>case 3>5>obl:by 3>6>dep 8>7>det 6>8>obj 3>9>punct"
    val BACKGROUND_WOODROOF = "I./I./NNP Factual/factual/JJ and/and/CC Procedural/procedural/JJ Background/background/NN Brett/Brett/NNP/PERSON W./W./NNP/PERSON Woodroof/Woodroof/NNP/PERSON signed/sign/VBD the/the/DT agreement/agreement/NN ././." to
        "0>9>root 5>1>compound 5>2>amod 4>3>cc 2>4>conj:and 5>4>amod 8>5>compound 8>6>compound 8>7>compound 9>8>nsubj 11>10>det 9>11>obj 9>12>punct"
}
