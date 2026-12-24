package dev.kwuo.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class RiskCheckerTest {

    @Test
    fun passesAllSeedRiskCases() {
        val candidates = listOf(
            File("../data/risk_cases.json"),
            File("data/risk_cases.json"),
        )
        val json = candidates.firstOrNull { it.exists() }?.readText()
            ?: error("Could not locate data/risk_cases.json")

        val regex = Regex("""\{\s*"command":\s*"((?:\\.|[^"])*)",\s*"warn":\s*(true|false)\s*\}""")
        val cases = regex.findAll(json).map { match ->
            val cmd = match.groupValues[1].replace("\\\"", "\"")
            val warn = match.groupValues[2].toBoolean()
            cmd to warn
        }.toList()

        assertEquals(22, cases.size, "Expected 22 cases in data/risk_cases.json")

        for ((command, expectedWarn) in cases) {
            val actual = RiskChecker.check(command)
            assertEquals(expectedWarn, actual.warn, "Command `$command` -> got $actual")
        }
    }
}
