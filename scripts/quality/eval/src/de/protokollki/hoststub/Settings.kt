package de.protokollki.data

import de.protokollki.engine.Holder

object AppSettings {
    class S(val vocabulary: List<String> = emptyList(), val branche: Branche = Branche.ALLGEMEIN,
            val subareas: Set<Unterbereich> = emptySet())
    val state = Holder(S())
}
