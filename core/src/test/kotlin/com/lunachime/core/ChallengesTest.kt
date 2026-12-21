package com.lunachime.core

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class ChallengesTest {
    @Test fun `typing checks the saved phrase with independent case and whitespace choices`() {
        val phrase = " I am awake "
        val settings = Settings.resolve(overrides = mapOf("challengeType" to "TYPE", "challengeText" to phrase))
        val challenge = Challenges.create(settings)
        fun matches(input: String, extra: Pair<String, String>? = null): Boolean {
            val options = if (extra == null) settings else settings.copy(overrides = settings.overrides + extra)
            return Challenges.accepts(options, challenge.type.name, challenge.answer, input)
        }

        assertTrue(matches("i AM awake"))
        assertTrue(matches("\t I am awake \t\n"))
        assertFalse(matches(" I  am awake "))
        assertFalse(matches(" i am awake ", "challengeCaseSensitive" to "true"))

        val exact = "challengeIgnoreTrailingWhitespace" to "false"
        assertFalse(matches("I am awake ", exact))
        assertFalse(matches(" I am awake", exact))
        assertTrue(matches(phrase, exact))
    }

    @Test fun `generated math challenges accept only their actual numeric answer`() {
        for (difficulty in listOf("EASY", "MEDIUM", "HARD")) {
            val settings = Settings.resolve(overrides = mapOf("challengeType" to "MATH", "challengeDifficulty" to difficulty))
            repeat(20) { seed ->
                val challenge = Challenges.create(settings, Random(seed))
                val numbers = Regex("[0-9]+").findAll(challenge.prompt).map { it.value.toInt() }.toList()
                val expected = when {
                    "×" in challenge.prompt -> numbers[0] * numbers[1] + numbers[2]
                    "−" in challenge.prompt -> numbers[0] + numbers[1] - numbers[2]
                    else -> numbers[0] + numbers[1]
                }
                fun matches(input: String) = Challenges.accepts(settings, challenge.type.name, challenge.answer, input)
                assertTrue("Prompt and answer disagree: ${challenge.prompt}", matches(expected.toString()))
                assertFalse(matches((expected + 1).toString()))
                assertFalse(matches(""))
            }
        }
    }

    @Test fun `memory checks the exact sequence of digits shown in the prompt`() {
        val settings = Settings.resolve(overrides = mapOf("challengeType" to "MEMORY", "challengeMemoryLength" to "7"))
        val challenge = Challenges.create(settings, Random(9))
        val digits = challenge.prompt.replace(" ", "")
        assertEquals(7, digits.length)
        assertTrue(Challenges.accepts(settings, challenge.type.name, challenge.answer, digits))
        assertFalse(Challenges.accepts(settings, challenge.type.name, challenge.answer, digits.dropLast(1)))
    }
}
