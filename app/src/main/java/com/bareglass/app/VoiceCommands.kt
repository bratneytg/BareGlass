package com.bareglass.app

import java.text.Normalizer

/** Órdenes de voz que entiende el visor. */
enum class VoiceCmd(val label: String) {
    PAUSE("pausa"), PLAY("sigue"), STRONGER("más fuerte"), SOFTER("más suave"),
    FORWARD("adelante"), BACK("atrás"), RECENTER("centrar")
}

object VoiceCommands {
    /** Se aceptan frases cortas: así lo que se dice en el vídeo casi nunca cuela como orden. */
    const val MAX_WORDS = 3

    private val rules: List<Pair<VoiceCmd, List<String>>> = listOf(
        VoiceCmd.STRONGER to listOf("mas fuerte", "mas intenso", "mas rapido", "sube", "subir", "mas"),
        VoiceCmd.SOFTER to listOf("mas suave", "mas flojo", "mas lento", "menos", "baja", "bajar", "suave"),
        VoiceCmd.PAUSE to listOf("pausa", "pausar", "para", "parar", "stop", "alto", "detente", "espera"),
        VoiceCmd.PLAY to listOf("sigue", "seguir", "continua", "continuar", "play", "reanuda", "reproduce", "dale", "vamos"),
        VoiceCmd.FORWARD to listOf("adelante", "avanza", "avanzar", "salta", "siguiente"),
        VoiceCmd.BACK to listOf("atras", "retrocede", "retroceder", "vuelve", "anterior"),
        VoiceCmd.RECENTER to listOf("centra", "centrar", "recentrar", "centro"),
    )

    fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z ]"), " ").trim().replace(Regex(" +"), " ")

    fun parse(text: String): VoiceCmd? {
        val n = normalize(text)
        if (n.isEmpty()) return null
        val words = n.split(' ')
        if (words.size > MAX_WORDS) return null
        val padded = " $n "
        // Las frases de dos palabras primero («más fuerte» antes que «más»).
        for ((cmd, keys) in rules) for (k in keys) if (k.contains(' ') && padded.contains(" $k ")) return cmd
        for ((cmd, keys) in rules) for (k in keys) if (!k.contains(' ') && k in words) return cmd
        return null
    }
}
