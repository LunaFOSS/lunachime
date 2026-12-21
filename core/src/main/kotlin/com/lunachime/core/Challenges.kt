package com.lunachime.core

import kotlin.random.Random

enum class ChallengeType { NONE, TYPE, MATH, MEMORY, TAP }

data class Challenge(
    val type: ChallengeType,
    val prompt: String,
    val answer: String,
)

object Challenges {
    fun create(settings: ResolvedSettings, random: Random = Random.Default): Challenge {
        val type = runCatching { ChallengeType.valueOf(settings.string("challengeType")) }.getOrDefault(ChallengeType.NONE)
        return when (type) {
            ChallengeType.NONE -> Challenge(type, "Dismiss alarm", "")
            ChallengeType.TYPE -> settings.string("challengeText").let { Challenge(type, it, it) }
            ChallengeType.MATH -> math(settings.string("challengeDifficulty"), random)
            ChallengeType.MEMORY -> {
                val digits = (1..settings.int("challengeMemoryLength")).map { random.nextInt(1, 10) }.joinToString("")
                Challenge(type, digits.chunked(1).joinToString(" "), digits)
            }
            ChallengeType.TAP -> Challenge(type, "Tap ${settings.int("challengeTapCount")} times", settings.int("challengeTapCount").toString())
        }
    }

    fun accepts(settings: ResolvedSettings, type: String, answer: String, input: String): Boolean = when (type) {
        "TYPE" -> {
            val ignoreCase = !settings.bool("challengeCaseSensitive")
            if (settings.bool("challengeIgnoreTrailingWhitespace")) input.trim().equals(answer.trim(), ignoreCase)
            else input.equals(answer, ignoreCase)
        }
        "MATH" -> answer.toLongOrNull()?.let { input.trim().toLongOrNull() == it } == true
        "MEMORY" -> input == answer
        "TAP" -> input == "tap"
        else -> false
    }

    fun rounds(settings: ResolvedSettings): Int = when (settings.string("challengeType")) {
        "MATH", "MEMORY" -> settings.int("challengeCount")
        else -> 1
    }

    private fun math(difficulty: String, random: Random): Challenge {
        return when (difficulty) {
            "HARD" -> {
                val a = random.nextInt(12, 40)
                val b = random.nextInt(3, 13)
                val c = random.nextInt(10, 100)
                Challenge(ChallengeType.MATH, "$a × $b + $c = ?", (a * b + c).toString())
            }
            "EASY" -> {
                val a = random.nextInt(1, 20)
                val b = random.nextInt(1, 20)
                Challenge(ChallengeType.MATH, "$a + $b = ?", (a + b).toString())
            }
            else -> {
                val a = random.nextInt(20, 100)
                val b = random.nextInt(10, 80)
                val c = random.nextInt(1, 20)
                Challenge(ChallengeType.MATH, "$a + $b − $c = ?", (a + b - c).toString())
            }
        }
    }
}
