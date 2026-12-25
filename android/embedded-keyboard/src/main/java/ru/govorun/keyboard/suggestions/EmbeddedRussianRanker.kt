package ru.govorun.keyboard.suggestions

/** Local contextual scoring supplied by the app that embeds the keyboard. */
interface EmbeddedRussianRankerHost {
    fun createRussianRanker(): EmbeddedRussianRanker?
}

data class RussianRankedWord(val word: String, val logProbability: Double)

/** Contextual scoring runs on its worker. Cached completion may also run on the typed suggestion worker. */
interface EmbeddedRussianRanker : AutoCloseable {
    fun prepare()
    fun prepareHistory(history: String)
    /** Reads published scores without initializing or running the model. */
    fun rankCachedPrefix(history: String, prefix: String, native: List<String>): List<String>?
    fun rank(history: String, prefix: String, native: List<RussianRankedWord>,
        causal: List<RussianRankedWord>, attested: List<String>, attestedContextWords: Int, useMnnWeights: Boolean,
        baselineReady: (List<String>) -> Unit, current: () -> Boolean): List<String>?
}
