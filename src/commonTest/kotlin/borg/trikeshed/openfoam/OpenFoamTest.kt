package borg.trikeshed.openfoam

import borg.trikeshed.lib.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** OpenFOAM dictionaries: keywords, blocks, directives and list values. */
class OpenFoamTest {
    val controlDict = """
        /*--------------------------------*- C++ -*----------------------------------*/
        FoamFile
        {
            version     2.0;
            format      ascii;
            class       dictionary;
            object      controlDict;
        }
        // * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * * //
        application     icoFoam;
        startTime       0;
        endTime         0.5;   // seconds
        deltaT          0.005;
        #include "initialConditions"
        writeInterval   10;
    """.trimIndent()

    @Test
    fun keywordsAndBlocks() {
        val entries = controlDict.foamDict()
        assertEquals("icoFoam", entries.keyword("application"))
        assertEquals("0.5", entries.keyword("endTime"))
        assertEquals("10", entries.keyword("writeInterval"))
        val foamFile = entries.dict("FoamFile")!!
        assertEquals("2.0", foamFile.keyword("version"))
        assertEquals("ascii", foamFile.keyword("format"))
        assertEquals("controlDict", foamFile.keyword("object"))
        assertNull(entries.keyword("noSuchKey"))
        assertNull(entries.dict("noSuchBlock"))
    }

    @Test
    fun directivesRunToTheEndOfTheirLine() {
        val directives = controlDict.foamDict().filter { it is FoamEntry.Directive }
        assertEquals(_l["#include \"initialConditions\""], (directives α { (it as FoamEntry.Directive).text }).view.toList())
    }

    @Test
    fun listValuesAreKeptWhole() {
        val points = """
            points
            (
                (0 0 0)
                (1 0 0)
                (1 1 0)
            );
            nPoints 3;
        """.trimIndent().foamDict()
        assertEquals("( ( 0 0 0 ) ( 1 0 0 ) ( 1 1 0 ) )", points.keyword("points"))
        assertEquals("3", points.keyword("nPoints"))
    }

    @Test
    fun quotedValuesStayWholeAndCommentsAreDropped() {
        val entries = """
            location    "system/controlDict";  // a path
            note        "a ; inside a string";
            /* a block ; comment */
            last        1;
        """.trimIndent().foamDict()
        assertEquals("\"system/controlDict\"", entries.keyword("location"))
        assertEquals("\"a ; inside a string\"", entries.keyword("note"))
        assertEquals("1", entries.keyword("last"))
    }

    @Test
    fun nestedBlocksAndAStrayCloser() {
        val entries = """
            outer
            {
                inner
                {
                    k v;
                }
                after 1;
            }
            } stray;
            tail 2;
        """.trimIndent().foamDict()
        assertEquals("1", entries.dict("outer")!!.keyword("after"))
        assertEquals("v", entries.dict("outer")!!.dict("inner")!!.keyword("k"))
        // a stray closer is skipped, not an error: the next word is read as a key
        assertEquals("", entries.keyword("stray"))
        assertEquals("2", entries.keyword("tail"))
    }
}
