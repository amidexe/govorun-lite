package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln1p
import kotlin.math.tanh

/** The frozen word correction model. Every proposed replacement is an id in the shared RUP. */
internal class RussianCorrectionRanker(
    internal val dictionary: TypedLexicon,
    internal val context: RussianWordContext,
    bytes: ByteArray,
    internal val conversation: RussianWordContext? = null,
    contextCorrectionBytes: ByteArray? = null,
    private val standalone: CenteredRuntime? = null,
    private val missingSpace: MissingSpaceLexicon? = null,
    private val rescue: StandaloneConsensusRescue? = null,
    private val boundaryAbstention: BoundaryAbstention? = null,
    private val contextFallback: ShortContextFallback? = null,
    private val contextualRepeat: ContextualRepeatCorrection? = null,
    private val literalPreservation: LiteralPreservation? = null,
    private val literalForms: RussianLiteralForms? = null,
    private val placeSpellings: RussianPlaceSpellings? = null,
) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    internal val threshold: Float
    internal val tables: RussianCorrectionTables
    internal val prices: FloatArray
    internal val means: FloatArray
    internal val scales: FloatArray
    internal val first: Layer
    internal val second: Layer
    internal val final: Layer
    private val search: RupPrefixSearch
    private val tapCandidates: RussianTapCandidates
    internal val boundaries: RussianBoundaryRecovery
    internal val shortTaps: RussianShortTapCorrection
    private val shortContext: RussianContextCorrection?
    private val unknownWords = RussianUnknownWordCorrection(dictionary, context, conversation, standalone, placeSpellings)

    init {
        require(bytes.size in HEADER..8_388_608 && data.int == 0x31525552 && data.int == 1)
        val checksum = ByteArray(32).also { data.get(it) }
        require(checksum.contentEquals(dictionary.sha256())) { "Correction model vocabulary" }
        require(data.int == dictionary.size)
        val outsideCount = data.int
        val ruleCount = data.int
        threshold = data.float
        require(outsideCount >= 0 && ruleCount >= 0 && threshold.isFinite())
        val outsideStart = HEADER + dictionary.size
        val rulesAt = outsideStart + 8L * outsideCount
        val weightsAt = rulesAt + 12L * ruleCount
        require(weightsAt + 4L * FLOATS == bytes.size.toLong()) { "Correction model size" }
        val ruleStart = rulesAt.toInt()
        tables = RussianCorrectionTables(data, HEADER, outsideStart, outsideCount, ruleStart, ruleCount)
        data.position(weightsAt.toInt())
        prices = floats(1024)
        means = floats(FEATURES)
        scales = floats(FEATURES)
        require(scales.all { it > 0 })
        first = layer(FEATURES, 32)
        second = layer(32, 16)
        final = layer(16, 1)
        search = dictionary.prefixSearch()
        tapCandidates = dictionary.tapCandidates()
        shortContext = if (conversation != null && contextCorrectionBytes != null) {
            try {
                RussianContextCorrection(dictionary, context, conversation, contextCorrectionBytes, search)
            } catch (_: IllegalArgumentException) {
                null
            }
        } else null
        boundaries = RussianBoundaryRecovery(dictionary, context, conversation, search)
        shortTaps = RussianShortTapCorrection(dictionary, context, conversation, tables, literalForms, placeSpellings, standalone)
    }

    private fun floats(size: Int) = FloatArray(size) { data.float.also { require(it.isFinite()) } }
    private fun layer(input: Int, output: Int) = Layer(floats(input * output), floats(output))

    internal class Layer(private val weights: FloatArray, private val bias: FloatArray) {
        fun apply(input: FloatArray, output: FloatArray, activate: Boolean) {
            for (j in output.indices) {
                var sum = 0f
                for (i in input.indices) sum += input[i] * weights[i * output.size + j]
                val value = sum + bias[j]
                output[j] = if (activate) tanh(value) else value
            }
        }
    }

    fun unlistedSpelling(raw: String, verifyFragments: Boolean = false, protectPlaces: Boolean = false): Boolean =
        (!protectPlaces || placeSpellings?.get(raw) == null) && dictionary.contextId(raw) == null && tables.evidence(raw, -1) and 1 == 0 &&
        literalForms?.protects(raw, verifyFragments) == false && standalone?.attestedSpelling(raw) == false

    internal fun negativeFlags(raw: String): Int {
        if (raw.length !in 4..32 || !raw.startsWith("не")) return 0
        return dictionary.contextId(raw.substring(2))?.let { data.get(HEADER + it).toInt() } ?: 0
    }

    /** A dictionary-confirmed negative verb needs no candidate search when the space key is pressed. */
    fun exactNegativeSplit(surface: String): String? {
        val raw = TypedLexicon.key(surface)
        val flags = negativeFlags(raw)
        if (flags and SEPARATE_NEGATIVE == 0 || flags and JOINED_NEGATIVE != 0) return null
        if (dictionary.contextId(raw) != null || tables.evidence(raw, -1) and 1 != 0) return null
        return surface.substring(0, 2) + " " + surface.substring(2)
    }

    /** A phrase can rank well without being safe to insert when the user finishes a single word. */
    fun resolveProposedSplit(surface: String, phrase: String, taps: List<List<TypedLexicon.TapOption>>,
        expired: () -> Boolean): String? {
        if (expired()) return null
        val raw = TypedLexicon.key(surface)
        if (raw.startsWith("не") && phrase.equals("не " + surface.substring(2), ignoreCase = true) &&
            exactNegativeSplit(surface) != null) return phrase
        if (dictionary.contextId(raw) != null || tables.evidence(raw, -1) and 1 != 0) return null
        if (raw.length !in 4..14 || taps.size != raw.length || !unlistedSpelling(raw, protectPlaces = true)) return null
        // A single extra final tap can also look like a separate one-letter word.
        if (surface.last().equals(surface[surface.lastIndex - 1], ignoreCase = true)) {
            val stem = surface.dropLast(1)
            if (phrase.equals("$stem ${surface.last()}", ignoreCase = true)) {
                dictionary.repeatedLetterCorrection(surface, expired)?.let { candidate ->
                    if (candidate.equals(stem, ignoreCase = true)) return candidate
                }
            }
        }
        return dictionary.uniqueAdjacentWord(raw, taps, search.find(raw, 1, 24, 24_000, expired)).takeUnless { expired() }
    }

    private fun corroboratedSpelling(word: String): Boolean = literalForms?.isCaseMarked(word) == false &&
        (literalForms.protects(word) || standalone?.repeatedlyObserved(word) == true)

    fun alternatives(surface: String, taps: List<List<TypedLexicon.TapOption>>, expired: () -> Boolean):
        List<RussianTapCandidates.Alternative> {
        val raw = TypedLexicon.key(surface)
        if (expired() || raw.length !in RussianTapCandidates.MIN..RussianTapCandidates.MAX ||
            surface.drop(1).any(Char::isUpperCase) || raw.any { it !in 'а'..'я' } ||
            !unlistedSpelling(raw)) return emptyList()
        return tapCandidates.alternatives(raw, unknownWords.alignmentCost(raw, taps), expired)
    }

    fun measuredFallback(surface: String, taps: List<List<TypedLexicon.TapOption>>, previous: String?,
        rapid: Boolean, expired: () -> Boolean): String? {
        shortTaps.measuredFallback(surface, taps, previous, rapid, expired)?.let { return it }
        if (surface.length !in 6..14 || taps.size != surface.length || surface.drop(1).any(Char::isUpperCase) || expired()) return null
        val raw = TypedLexicon.key(surface)
        val word = unknownWords.repeatedKeyBurst(raw) { search.find(raw, 2, 24, 24_000, expired) } ?: return null
        return word.takeIf { !expired() && unlistedSpelling(raw, verifyFragments = true, protectPlaces = true) &&
            corroboratedSpelling(it) && taps.indices.all { i -> taps[i].any { tap -> tap.letter.lowercaseChar() == raw[i] } } }
    }

    fun commonBeforeCapitalization(surface: String, history: List<String>, taps: List<List<TypedLexicon.TapOption>>,
        expired: () -> Boolean): String? {
        if (surface.length !in 2..4 || history.isEmpty() || !surface.all(Char::isLowerCase) || expired()) return null
        val raw = TypedLexicon.key(surface)
        val slip = if (raw.length >= 3 && literalForms?.isCaseMarked(raw) == true)
            shortTaps.lateralSlip(raw, taps, history, null, expired) else null
        return slip ?: shortTaps.dominantNeighbor(surface, history, taps, expired)
    }

    fun replacement(surface: String, history: List<String>, neighbors: List<Char?> = emptyList(),
        recoverEditedTriples: Boolean = true, taps: List<List<TypedLexicon.TapOption>> = emptyList(),
        rapidPair: Boolean = false, expired: () -> Boolean = { false }): String? {
        val raw = TypedLexicon.key(surface)
        // On a space press the worker may still be ranking. Check a bounded set of measured keys first.
        if (!recoverEditedTriples && raw.length == 3) {
            shortTaps.singleSlip(surface, taps, expired)?.let { return it }
        }
        if (raw.length == 4 && taps.size == 4 && surface.drop(1).none(Char::isUpperCase) && !expired()) {
            val candidate = shortTaps.consecutiveSlips(raw, taps, expired)
            if (candidate != null && unlistedSpelling(raw, protectPlaces = true) &&
                corroboratedSpelling(candidate) && !expired()) return candidate
        }
        val nearby = lazy(LazyThreadSafetyMode.NONE) { search.find(raw, 2, 24, 24_000, expired) }
        val selected = rankedReplacement(surface, raw, history, neighbors, recoverEditedTriples, taps, rapidPair, nearby, expired)
        if (surface.length in 5..12 && taps.size == surface.length && !expired() && surface.drop(1).none(Char::isUpperCase)) {
            val weighsAlternative = selected == null || taps.indices.any { i ->
                taps[i].any { it.letter.lowercaseChar() != raw[i] && it.distanceSquared <= .72f }
            }
            if (weighsAlternative && standalone != null && unlistedSpelling(raw) && placeSpellings?.get(raw) == null) {
                val single = search.find(raw, 1, 24, 24_000, expired)
                val direct = dictionary.measuredSubstitution(raw, taps, single, selected, standalone,
                    { nearby.value }, expired)
                if (direct != null) return direct
            }
        }
        if (selected != null && !selected.equals(surface, ignoreCase = true)) return selected
        val short = shortTaps.dominantNeighbor(surface, history, taps, expired)
            ?: if (recoverEditedTriples && selected == null) shortTaps.singleSlip(surface, taps, expired) else null
        if (short != null || selected != null || !recoverEditedTriples || expired() ||
            surface.length !in 4..14 || taps.size != surface.length || surface.drop(1).any(Char::isUpperCase)) return short ?: selected
        if (raw.any { it !in 'а'..'я' } || !unlistedSpelling(raw, verifyFragments = true) || placeSpellings?.get(raw) != null) return null
        val measured = tapCandidates.threeMeasuredSlips(raw, taps, expired, ::corroboratedSpelling) { nearby.value }
        if (measured != null || expired()) return measured
        return unknownWords.decodeUnknown(raw, history, taps, nearby.value,
            { alignment -> tapCandidates.alternatives(raw, alignment, expired) }, ::corroboratedSpelling, expired)
    }

    private fun rankedReplacement(surface: String, raw: String, history: List<String>, neighbors: List<Char?>,
        recoverEditedTriples: Boolean, taps: List<List<TypedLexicon.TapOption>>,
        rapidPair: Boolean, nearby: Lazy<RupPrefixSearch.Result>, expired: () -> Boolean): String? {
        if (surface.firstOrNull()?.isUpperCase() == true && literalForms?.isCaseMarked(raw) == true) return null
        val nearest by nearby
        val unknown by lazy(LazyThreadSafetyMode.NONE) {
            raw.length in 3..RussianTapCandidates.MAX && raw.all { it in 'а'..'я' } && dictionary.contextId(raw) == null &&
                tables.evidence(raw, -1) and 1 == 0 && literalForms?.protects(raw) == false
        }
        dictionary.multipleEdgeCorrection(surface, raw, taps, allowed = {
            unknown && standalone?.attestedSpelling(raw) == false && placeSpellings?.get(raw) == null
        }, expired = expired, corroborated = ::corroboratedSpelling)?.let { return it }
        val oneEdit by lazy(LazyThreadSafetyMode.NONE) { search.find(raw, 1, 24, 24_000, expired) }
        val measuredInput by lazy(LazyThreadSafetyMode.NONE) {
            raw.length in 5..14 && taps.size == raw.length && surface.drop(1).none(Char::isUpperCase) &&
                unknown && standalone?.attestedSpelling(raw) == false && !expired() &&
                taps.indices.all { i -> taps[i].any { it.letter.lowercaseChar() == raw[i] } }
        }
        if (raw.length in 5..12 && taps.size == raw.length && surface.drop(1).none(Char::isUpperCase) && unknown &&
            standalone != null && placeSpellings?.get(raw) == null && !expired()) {
            val prior = standalone.spellingPrior(raw)
            // A chat observation is evidence of use. Standard lexical forms have their own protection.
            if (prior.reference == 0 && (prior.conversation > 0 || prior.corpus > 0)) {
                val proposal = unknownWords.reducedVowels(raw) ?: if (raw.length >= 6 && !expired())
                    unknownWords.adjacentSpelling(raw, taps, oneEdit) else null
                val frequency = proposal?.let(dictionary::contextId)?.let(dictionary::frequency) ?: 0
                if (proposal != null && frequency >= 250 &&
                    kotlin.math.ln1p(frequency.toDouble()) > maxOf(prior.conversation, prior.corpus) + 4.0 &&
                    !expired()) return proposal
            }
        }
        fun measured(): String? {
            if (!measuredInput || expired()) return null
            // When context abstains, keep the same verified one-key repair available later in a sentence.
            unknownWords.decisiveMeasuredEdit(raw, taps, oneEdit) { candidate ->
                history.isNotEmpty() && recoverEditedTriples && !expired() &&
                    chooseReplacement(surface, emptyList(), neighbors, true, taps, rapidPair, { nearest }, expired) == candidate
            }?.let { return it }
            if (!oneEdit.complete || oneEdit.hits.isNotEmpty() || expired() ||
                !recoverEditedTriples && !unknownWords.hasMeasuredOmission(raw, taps, expired)) return null
            return unknownWords.decisiveMeasuredEdit(raw, taps, nearest) ?: unknownWords.linkedEdits(raw, taps, nearest)
        }
        fun neighboring(): String? {
            if (raw.length < RussianTapCandidates.MIN_SHIFTED || expired() || !unknown || surface.drop(1).any(Char::isUpperCase) ||
                standalone?.attestedSpelling(raw) != false) return null
            if (raw.length >= 12) tapCandidates.neighboring(raw, expired)?.let { return it }
            return tapCandidates.shifted(raw, expired)?.takeIf { nearest.complete && nearest.hits.none { it.count >= 15 } }
        }
        fun rapid(): String? {
            if (expired() || raw.length !in 5..14 || !unknown || surface.drop(1).any(Char::isUpperCase) ||
                standalone?.unlikelySpelling(raw) != true) return null
            if (!recoverEditedTriples) {
                // Space arrived before the worker finished. Try a single tap within the IME's existing deadline.
                unknownWords.fromTaps(raw, history, taps, oneEdit, expired, singleTapOnly = true)?.let { return it }
            }
            return unknownWords.fromTaps(raw, history, taps, nearest, expired) ?:
                if (measuredInput && !expired()) unknownWords.linkedEdits(raw, taps, nearest) else null
        }
        if (measuredInput) {
            val preceding = history.lastOrNull()?.let(dictionary::contextId)
            if (preceding != null && raw.length >= 8) {
                val split = boundaries.contextualSplit(surface, raw, preceding, expired)
                if (split != null && oneEdit.complete && oneEdit.hits.none { it.count >= 150 } && !expired()) return split
            }
            unknownWords.dominantOmission(raw, taps, expired)?.let { return it }
            if (!recoverEditedTriples && !expired()) unknownWords.probableEnding(raw, history, oneEdit) { nearest }?.let { return it }
        }
        if (raw.length > 14 || !recoverEditedTriples) neighboring()?.let { return it }
        if (!recoverEditedTriples) rapid()?.let { return it }
        val selected = chooseReplacement(surface, history, neighbors, recoverEditedTriples, taps, rapidPair, { nearest }, expired)
        if (raw.length in 3..4 && surface.drop(1).none(Char::isUpperCase) && !expired() &&
            (selected == null || literalForms?.isCaseMarked(raw) == true)) {
            val slip = shortTaps.lateralSlip(raw, taps, history, selected, expired)
            if (slip != null && (selected == null || slip == selected || TypedLexicon.key(selected) == raw)) return slip
        }
        if (selected == null) {
            if (expired() || !unknown) return null
            measured()?.let { return it }
            if (raw.length >= 8 && measuredInput && oneEdit.complete && oneEdit.hits.isEmpty() &&
                !expired() && unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) {
                unknownWords.uniqueOmissionWithNeighbor(raw, nearest)?.let { return it }
            }
            if (recoverEditedTriples && measuredInput && !expired()) unknownWords.probableEnding(raw, history, oneEdit) { nearest }?.let { return it }
            if (recoverEditedTriples && raw.length <= 14) neighboring()?.let { return it }
            val existing = if (raw.length !in 4..14) null else unknownWords.singleEdit(raw, history, recoverEditedTriples, expired)
                ?: if (recoverEditedTriples) rapid() else null
            if (existing == null && recoverEditedTriples && raw.length >= RussianTapCandidates.MIN && !expired() &&
                surface.drop(1).none(Char::isUpperCase) && standalone?.attestedSpelling(raw) == false) {
                val options = alternatives(surface, taps, expired)
                val neighbor = if (raw.length < 12 && !expired()) tapCandidates.neighboring(raw, expired) else null
                if (!expired()) unknownWords.confidentAlternative(raw, options, neighbor, standalone.unlikelySpelling(raw))?.let { return it }
            }
            if (existing != null || expired() || surface.drop(1).any(Char::isUpperCase)) return existing
            if (raw.length in RussianTapCandidates.ALIGNED_LENGTHS && standalone?.unlikelySpelling(raw) == true &&
                nearest.complete && nearest.hits.none { it.distance == 1 }) {
                tapCandidates.aligned(raw, unknownWords.alignmentCost(raw, taps), nearest.hits, expired)?.let { return it }
            }
            if (raw.length > 5) {
                if (!measuredInput || expired() || placeSpellings?.get(raw) != null || !oneEdit.complete) return null
                val candidates = if (oneEdit.hits.isEmpty() && recoverEditedTriples) nearest else oneEdit
                val proposal = unknownWords.adjacentSpelling(raw, taps, candidates) ?: return null
                if (oneEdit.hits.isNotEmpty()) {
                    val count = dictionary.contextId(proposal)?.let(dictionary::frequency) ?: return null
                    if (!nearest.complete || nearest.hits.any { it.distance == 2 && it.count > 16L * count }) return null
                }
                return proposal.takeUnless { expired() }
            }
            return unknownWords.lateralPair(raw, history, taps, expired)
        }
        if (raw.length == 3 && unknown && selected.all(Char::isLowerCase) && selected.length == raw.length &&
            raw.indices.count { raw[it] != selected[it] } == 1 && surface.drop(1).none(Char::isUpperCase))
            unknownWords.lateralPair(raw, history, taps, expired, selected)?.let { return it }
        if (context.preservesRareLiteral(raw, selected, history, literalForms, conversation) &&
            !(history.isEmpty() && ' ' in selected && raw == TypedLexicon.key(selected.replace(" ", "")) &&
                boundaries.commonStandalonePhrase(raw, selected))) return null
        val guard = literalPreservation ?: return selected
        if (history.isEmpty() || !recoverEditedTriples || expired()) return selected
        val standaloneRanker = standalone ?: return selected
        val dialog = conversation ?: return selected
        val keep = guard.preservesLiteral(TypedLexicon.key(surface), TypedLexicon.key(selected), history,
            context, dialog, standaloneRanker, expired) { chooseReplacement(surface, emptyList(), nearest = { nearest }, expired = expired) }
        return selected.takeUnless { keep }
    }

    private fun chooseReplacement(surface: String, history: List<String>, neighbors: List<Char?> = emptyList(),
        recoverEditedTriples: Boolean = true, taps: List<List<TypedLexicon.TapOption>> = emptyList(),
        rapidPair: Boolean = false, nearest: () -> RupPrefixSearch.Result, expired: () -> Boolean): String? {
        val raw = TypedLexicon.key(surface)
        if (raw.isEmpty() || raw.any { it !in 'а'..'я' } || expired()) return null
        val baseline = baselineReplacement(surface, raw, history, neighbors, recoverEditedTriples, taps, rapidPair, nearest, expired)
        // On a measured two-letter word, keep the explicit timing and tap decision.
        if (raw.length == 2 && (baseline != null || taps.size == 2 && taps.none { it.isEmpty() })) return baseline
        if (standalone != null && history.isEmpty() && recoverEditedTriples) {
            val selected = if (baseline?.any { it == ' ' || it == '-' } == true) baseline else {
                val literal = dictionary.contextId(raw) ?: -1
                val recognized = tables.evidence(raw, literal) and 1 != 0
                val split = missingSpace?.candidate(raw)
                standalone.replacement(raw, baseline, recognized, expired, split, rescue)
            }
            val candidate = if (boundaryAbstention == null) selected else
                boundaryAbstention.filter(raw, selected, dictionary, context, conversation, standalone, rescue, expired)
            if (candidate != null || baseline == null || expired() || raw.length !in 4..14 ||
                surface.drop(1).any(Char::isUpperCase) ||
                dictionary.id(raw) != null || tables.evidence(raw, -1) and 1 != 0)
                return candidate
            if (' ' in baseline) return baseline.takeIf { boundaries.commonStandalonePhrase(raw, it) }
            if (literalForms?.protects(raw) != false) return null
            // Two independent scores must agree on a single mistyped letter in an unknown word.
            if (raw.length != baseline.length || raw.indices.count { raw[it] != baseline[it] } != 1) return null
            return baseline.takeIf { dictionary.automaticCorrection(raw, expired = expired) == it }
        }
        if (contextualRepeat != null && conversation != null && recoverEditedTriples &&
            history.isNotEmpty() && baseline?.contains(' ') == true) {
            return contextualRepeat.replacement(raw, baseline, history, context, conversation, expired) ?: baseline
        }
        val model = shortContext
        if (model == null || raw.length !in 2..4 || history.isEmpty() || !recoverEditedTriples ||
            history.lastOrNull()?.let(dictionary::contextId) == null || baseline?.any { it == ' ' || it == '-' } == true) {
            return baseline
        }
        val selected = model.replacement(raw, history, baseline, expired)
        if (selected != null || expired()) return selected
        val fallback = contextFallback ?: return null
        val isolated = standalone ?: return null
        val dialog = conversation ?: return null
        val last = dictionary.contextId(history.last()) ?: return null
        val first = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        val recovered = fallback.replacement(raw, first, last, context, dialog, expired) { collect ->
            val candidate = baselineReplacement(surface, raw, emptyList(), emptyList(), true, emptyList(), false, nearest, expired)
            if (candidate?.any { it == ' ' || it == '-' } != true && !expired()) {
                val literal = dictionary.contextId(raw) ?: -1
                val recognized = tables.evidence(raw, literal) and 1 != 0
                isolated.replacement(raw, candidate, recognized, expired, missingSpace?.candidate(raw), rescue,
                    contextScores = collect)
            }
        }
        // An abstention can leave a unique, corpus-backed pair of shifted taps as the only candidate.
        return recovered ?: baseline?.takeIf {
            raw.length >= 3 && it.length == raw.length && dictionary.contextId(raw) == null &&
                tables.evidence(raw, -1) and 1 == 0 && contextualReplacement(raw, -1, false, last, expired) == it
        }
    }

    companion object {
        private const val HEADER = 56
        internal const val FEATURES = 23
        internal const val SEPARATE_NEGATIVE = 4
        internal const val JOINED_NEGATIVE = 8
        private const val FLOATS = 1024 + 2 * FEATURES + (FEATURES + 1) * 32 + (32 + 1) * 16 + 17
    }
}
