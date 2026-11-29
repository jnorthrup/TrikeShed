package borg.trikeshed.lcnc

import kotlin.test.*

/** The preset names are fixed by the code: naming them builds none of the presets (`all()` builds all of them, 28 ms a call). */
class LcncPresetNamesTest {
    @Test fun theNamesAreTheKeysOfAll() = assertEquals(LcncPresets.all().keys, LcncPresets.names)

    @Test fun askingForTheNamesTwiceBuildsThemOnce() = assertSame(LcncPresets.names, LcncPresets.names)
}
