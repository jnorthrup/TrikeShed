package borg.trikeshed.perf

import borg.trikeshed.build.BuildScan
import kotlin.test.Test
import kotlin.test.assertEquals

/** The analyzer names the slow task in what it recommends, slowest first, and leaves a fast task alone. */
class DefaultPerfAnalyzerTest {
    private val tasks = listOf("jvmJar" to 3000L, "compileKotlinJvm" to 6000L, "clean" to 100L)

    @Test
    fun aRecommendationNamesItsTask() {
        val hotspots = DefaultPerfAnalyzer().analyze(BuildScan("scan", 9100L, 3, false), tasks)
        assertEquals(listOf("compileKotlinJvm", "jvmJar"), hotspots.map { it.taskId })
        assertEquals(
            listOf("Consider enabling task caching for compileKotlinJvm or splitting the module.", "Ensure caching is configured properly for jvmJar."),
            hotspots.map { it.recommendation },
        )
    }

    @Test
    fun aCacheHitExcusesATaskUnderFiveSeconds() {
        val hotspots = DefaultPerfAnalyzer().analyze(BuildScan("scan", 9100L, 3, true), tasks)
        assertEquals(listOf("compileKotlinJvm"), hotspots.map { it.taskId })
    }
}
