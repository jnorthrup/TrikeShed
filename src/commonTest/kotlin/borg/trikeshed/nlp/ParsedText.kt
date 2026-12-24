package borg.trikeshed.nlp

import borg.trikeshed.lib.*

/**
 * A parse written out as CoreNLP draws it, so a test reads the parser's own answer without the parser: each sentence is its
 * `word/lemma/TAG` tokens (`word/lemma/TAG/NER` where the entity tag is not `O`) and its `governor>dependent>relation` edges.
 */
fun parsed(vararg sentences: Pair<String, String>): NlpDocument {
    val text = StringBuilder()
    val read = sentences.mapIndexed { index, (words, edges) ->
        if (text.isNotEmpty()) text.append(' ')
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
}
