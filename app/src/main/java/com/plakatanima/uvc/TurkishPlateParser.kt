package com.plakatanima.uvc

object TurkishPlateParser {

    private val strictPattern = Regex("^([0-8][0-9])([A-Z]{1,3})([0-9]{2,4})$")

    fun parse(rawText: String): String? {
        val cleaned = rawText
            .uppercase()
            .replace("\n", " ")
            .replace(Regex("[^A-Z0-9 ]"), "")
            .trim()

        val noSpaces = cleaned.replace(" ", "").removePrefix("TR")
        if (noSpaces.length < 6 || noSpaces.length > 9) return null

        val cityRaw = fixDigits(noSpaces.substring(0, 2))
        val cityCode = cityRaw.toIntOrNull() ?: return null
        if (cityCode !in 1..81) return null

        val rest = noSpaces.substring(2)

        for (letterCount in 3 downTo 1) {
            if (rest.length <= letterCount + 1) continue
            val lettersPart = fixLetters(rest.substring(0, letterCount))
            val digitsPart = fixDigits(rest.substring(letterCount))

            val candidate = "$cityRaw$lettersPart$digitsPart"
            val match = strictPattern.matchEntire(candidate)
            if (match != null) {
                val (il, harf, rakam) = match.destructured
                if (harf.any { it in listOf('Q', 'W', 'X') }) continue
                val totalLen = il.length + harf.length + rakam.length
                if (totalLen in 7..8) {
                    return "$il $harf $rakam"
                }
            }
        }
        return null
    }

    private fun fixDigits(s: String): String = s.map {
        when (it) {
            'O', 'D', 'Q' -> '0'
            'I', 'L' -> '1'
            'Z' -> '2'
            'S' -> '5'
            'G' -> '6'
            'B' -> '8'
            else -> it
        }
    }.joinToString("")

    private fun fixLetters(s: String): String = s.map {
        when (it) {
            '0' -> 'O'
            '1' -> 'I'
            '2' -> 'Z'
            '4' -> 'A'
            '5' -> 'S'
            '8' -> 'B'
            else -> it
        }
    }.joinToString("")
}