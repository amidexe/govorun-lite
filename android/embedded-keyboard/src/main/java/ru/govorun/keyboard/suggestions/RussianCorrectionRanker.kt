package ru.govorun.keyboard.suggestions

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln1p

/** The frozen word correction model. Every proposed replacement is an id in the shared RUP. */
internal class RussianCorrectionRanker(
    internal val dictionary: TypedLexicon,
    internal val context: RussianWordContext,
    bytes: ByteArray,
    internal val conversation: RussianWordContext? = null,
    contextCorrectionBytes: ByteArray? = null,
    internal val standalone: CenteredRuntime? = null,
    internal val missingSpace: MissingSpaceLexicon? = null,
    private val rescue: StandaloneConsensusRescue? = null,
    private val boundaryAbstention: BoundaryAbstention? = null,
    private val contextFallback: ShortContextFallback? = null,
    private val contextualRepeat: ContextualRepeatCorrection? = null,
    private val literalPreservation: LiteralPreservation? = null,
    internal val literalForms: RussianLiteralForms? = null,
    private val placeSpellings: RussianPlaceSpellings? = null,
    internal val prepositions: RussianPrepositionBoundaries? = null,
    internal val boundaryGrammar: RussianBoundaryGrammar? = null,
    shortUsage: RussianShortUsage? = null,
) {
    private val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    internal val threshold: Float
    internal val tables: RussianCorrectionTables
    internal val prices: FloatArray
    internal val means: FloatArray
    internal val scales: FloatArray
    internal val first: RussianCorrectionLayer
    internal val second: RussianCorrectionLayer
    internal val final: RussianCorrectionLayer
    internal val search: RupPrefixSearch
    private val nameBoundaries: RussianNameBoundaries?
    internal val tapCandidates: RussianTapCandidates
    internal val boundaries: RussianBoundaryRecovery
    internal val shortTaps: RussianShortTapCorrection
    internal val shortNeighbors = if (shortUsage != null && literalForms != null)
        RussianShortNeighbors(this, shortUsage, literalForms) else null
    private val shortContext: RussianContextCorrection?
    internal val unknownWords = RussianUnknownWordCorrection(dictionary, context, conversation, standalone, placeSpellings)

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
        nameBoundaries = boundaryGrammar?.let { RussianNameBoundaries(dictionary, it, search, ::plausibleOneKeyEdit) }
        tapCandidates = dictionary.tapCandidates()
        shortContext = if (conversation != null && contextCorrectionBytes != null) {
            try {
                RussianContextCorrection(dictionary, context, conversation, contextCorrectionBytes, search)
            } catch (_: IllegalArgumentException) {
                null
            }
        } else null
        boundaries = RussianBoundaryRecovery(dictionary, context, conversation, search,
            isSeparatedNegative = { exactNegativeSplit(it) != null },
            unlistedFragment = { unlistedSpelling(it, verifyFragments = true, protectPlaces = true) },
            plausibleOneKeyEdit = ::plausibleOneKeyEdit)
        shortTaps = RussianShortTapCorrection(dictionary, context, conversation, tables, literalForms, placeSpellings, standalone)
    }

    private fun floats(size: Int) = FloatArray(size) { data.float.also { require(it.isFinite()) } }
    private fun layer(input: Int, output: Int) = RussianCorrectionLayer(floats(input * output), floats(output))

    fun unlistedSpelling(raw: String, verifyFragments: Boolean = false, protectPlaces: Boolean = false): Boolean =
        absentFromLexicon(raw, verifyFragments, protectPlaces) && standalone?.attestedSpelling(raw) == false

    internal fun absentFromLexicon(raw: String, verifyFragments: Boolean, protectPlaces: Boolean): Boolean =
        (!protectPlaces || placeSpellings?.get(raw) == null) && dictionary.contextId(raw) == null && tables.evidence(raw, -1) and 1 == 0 &&
        literalForms?.protects(raw, verifyFragments) == false

    internal fun negativeFlags(raw: String): Int {
        if (raw.length !in 4..32 || !raw.startsWith("не")) return 0
        return dictionary.contextId(raw.substring(2))?.let { data.get(HEADER + it).toInt() } ?: 0
    }

    fun nameSpaceSplit(surface: String, cases: RussianCaseCompletions?, yo: RussianYoSpellings?, expired: () -> Boolean): String? =
        if (cases == null) null else nameBoundaries?.find(surface, cases, yo, expired) {
            unlistedSpelling(it, verifyFragments = true, protectPlaces = true)
        }

    fun addressSpaceSplit(surface: String, cases: RussianCaseCompletions?, expired: () -> Boolean): String? =
        boundaries.addressSpaceSplit(surface, cases, boundaryGrammar, expired)

    fun grammaticalSpaceSplit(surface: String, cases: RussianCaseCompletions?, expired: () -> Boolean): String? =
        boundaries.grammaticalCorrection(surface, cases, boundaryGrammar, expired)

    fun grammaticalCorrection(surface: String, cases: RussianCaseCompletions?, expired: () -> Boolean,
        wholeWord: () -> String?): String? =
        boundaries.grammaticalCorrection(surface, cases, boundaryGrammar, expired, wholeWord)

    internal fun plausibleOneKeyEdit(raw: String, spelling: String): Boolean {
        if (raw.length != spelling.length) return true
        val first = raw.indices.firstOrNull { raw[it] != spelling[it] } ?: return true
        if (first < raw.lastIndex && raw[first + 1] == spelling[first] && raw[first] == spelling[first + 1]) return true
        return dictionary.adjacentKeys(raw[first], spelling[first]) != false
    }

    fun editedSpacePair(surface: String, history: List<String>, expired: () -> Boolean): RussianBoundaryRecovery.EditedPair? {
        val raw = TypedLexicon.key(surface)
        if (raw.length !in 7..18 || raw.any { it !in 'а'..'я' } || expired() ||
            !unlistedSpelling(raw, verifyFragments = true, protectPlaces = true)) return null
        val previous = history.lastOrNull()?.let(dictionary::contextId)
        val phrase = boundaries.editedPair(surface, raw, previous, expired) ?: return null
        if (!phrase.supportedByContext) return phrase
        val competing = search.find(raw, 1, 16, 8_000, expired)
        if (expired()) return null
        return if (!competing.complete || competing.hits.any { it.count >= 15 })
            phrase.copy(supportedByContext = false) else phrase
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

    fun measuredNeighborPair(surface: String, history: List<String>, taps: List<List<TypedLexicon.TapOption>>,
        counts: RussianContextCounts?, allowed: (String) -> Boolean, expired: () -> Boolean,
        offer: ((String) -> Unit)? = null, cases: RussianCaseCompletions? = null): String? {
        val raw = TypedLexicon.key(surface)
        if (raw.length !in 5..14 || raw.any { it !in 'а'..'я' } ||
            surface.drop(1).any(Char::isUpperCase) || taps.size != raw.length || expired() ||
            dictionary.contextId(raw) != null || tables.evidence(raw, -1) and 1 != 0 ||
            placeSpellings?.get(raw) != null || literalForms?.isCaseMarked(raw) == true ||
            exactNegativeSplit(raw) != null) return null
        if (taps.indices.any { i -> taps[i].none { it.letter.lowercaseChar() == surface[i].lowercaseChar() } }) return null
        val literal = standalone?.spellingPrior(raw) ?: return null
        if (literal.reference != 0) return null
        val observed = maxOf(literal.conversation, literal.corpus)
        // The form filter can match a typo. A recorded continuation can corroborate both slips.
        val needsContext = observed > 0.0 || literalForms?.protects(raw, verifyFragments = true) == true
        val last = history.lastOrNull()?.let(dictionary::contextId)
        if (needsContext && last == null) return null
        val first = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        fun support(id: Int) = if (last == null) 0L else maxOf(context.correctionSupport(first, last, id),
            conversation?.correctionSupport(first, last, id) ?: 0L)

        val alignment = unknownWords.alignmentCost(raw, taps)
        val candidate = tapCandidates.adjacentPair(raw, expired) { id, word ->
            if (!allowed(word)) Double.NEGATIVE_INFINITY else
                unknownWords.languageScore(dictionary.frequency(id), support(id)) - .09 * alignment(TypedLexicon.key(word))
        } ?: return null
        if (!corroboratedSpelling(candidate) || expired()) return null
        val id = dictionary.contextId(candidate) ?: return null
        val evidence = support(id)
        if (needsContext && (evidence < MIN_PAIR_SUPPORT || ln1p(evidence.toDouble()) < observed + 1.4)) return null
        // The early path must not bypass the ordinary protection for inflected words.
        if (needsContext && context.preservesRareLiteral(raw, candidate, history, literalForms, conversation)) return null
        val longContext = history.size >= 2 && counts?.hasLongContext(history, id) == true
        val swaps = dictionary.adjacentTranspositions(raw, expired)
        if (expired()) return null
        if (swaps.any { it != id && support(it) > 0 && counts?.hasLongContext(history, it) == true }) return null
        if (!longContext) {
            // An unsupported pair should not outrank a credible single transposition.
            val floor = if (evidence == 0L) MIN_NEIGHBOR_FREQUENCY else dictionary.frequency(id)
            if (swaps.any { it != id && dictionary.frequency(it) >= floor }) return null
            if (last != null) {
                val minimum = maxOf(MIN_PAIR_SUPPORT, evidence + 1)
                if (context.supportsGap(raw, first, last, minimum, expired, allowSlip = evidence == 0L) ||
                    conversation?.supportsGap(raw, first, last, minimum, expired, allowSlip = evidence == 0L) == true) return null
            }
        }
        if (expired()) return null
        if (id in swaps && longContext && !supportsDuplicateRemoval(raw, history, counts)) return candidate
        if (!competingEdit(raw, id, evidence, longContext, expired, ::support,
                history, counts, alignment, id in swaps, cases = cases.takeIf { swaps.isEmpty() })) return candidate
        offer?.invoke(candidate)
        return null
    }

    fun alternatives(surface: String, taps: List<List<TypedLexicon.TapOption>>, expired: () -> Boolean):
        List<RussianTapCandidates.Alternative> {
        val raw = alternativeKey(surface, expired) ?: return emptyList()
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
        rapidPair: Boolean = false, expired: () -> Boolean = { false }): String? =
        replacement(surface, history, neighbors, recoverEditedTriples, taps, rapidPair, false, expired)

    fun replacement(surface: String, history: List<String>, neighbors: List<Char?>,
        recoverEditedTriples: Boolean, taps: List<List<TypedLexicon.TapOption>>,
        rapidPair: Boolean, rapidRun: Boolean, expired: () -> Boolean): String? {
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
                if (selected == null && recoverEditedTriples && rapidRun && history.isNotEmpty() && !expired()) {
                    extraTap(raw, history, taps, single, expired)?.let { return it }
                }
            }
        }
        if (selected != null && !selected.equals(surface, ignoreCase = true)) {
            // Only recheck the measured single-key path. Short-context and text-only
            // decisions have no corresponding touch evidence to override.
            if (raw.length in 5..12 && taps.size == raw.length && surface.drop(1).none(Char::isUpperCase) &&
                preserveObservedSubstitution(raw, selected, history)) return null
            return selected
        }
        val short = shortTaps.dominantNeighbor(surface, history, taps, expired)
            ?: if (recoverEditedTriples && selected == null) shortTaps.singleSlip(surface, taps, expired) else null
        if (short != null || selected != null || !recoverEditedTriples || expired() ||
            surface.length !in 4..14 || taps.size != surface.length || surface.drop(1).any(Char::isUpperCase)) return short ?: selected
        if (raw.any { it !in 'а'..'я' } || !unlistedSpelling(raw, verifyFragments = true) || placeSpellings?.get(raw) != null) return null
        val measured = tapCandidates.threeMeasuredSlips(raw, taps, expired, ::corroboratedSpelling) { nearby.value }
        if (measured != null || expired()) return measured
        return unknownWords.decodeUnknown(raw, history, taps, nearby.value,
            tapCandidates, ::corroboratedSpelling, rapidRun, expired)
    }

    private fun outweighsObserved(frequency: Int, observed: Double) =
        frequency >= 250 && ln1p(frequency.toDouble()) > observed + 4.0

    // An attested spelling outside the main dictionary should not lose to a weak one-key guess.
    private fun preserveObservedSubstitution(raw: String, candidate: String, history: List<String>): Boolean {
        if (raw.length != candidate.length) return false
        val key = TypedLexicon.key(candidate)
        if (raw.indices.count { raw[it] != key[it] } != 1 || dictionary.contextId(raw) != null) return false
        val prior = standalone?.spellingPrior(raw) ?: return false
        val observed = maxOf(prior.conversation, prior.corpus)
        if (observed <= 0.0) return false
        val id = dictionary.contextId(candidate) ?: return false
        if (outweighsObserved(dictionary.frequency(id), observed)) return false
        val last = history.lastOrNull()?.let(dictionary::contextId) ?: return true
        val first = history.getOrNull(history.lastIndex - 1)?.let(dictionary::contextId)
        return context.correctionSupport(first, last, id) < MIN_PAIR_SUPPORT &&
            (conversation?.correctionSupport(first, last, id) ?: 0L) < MIN_PAIR_SUPPORT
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
                if (proposal != null && outweighsObserved(frequency, maxOf(prior.conversation, prior.corpus)) &&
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
        private const val MIN_PAIR_SUPPORT = 24L
        private const val HEADER = 56
        internal const val FEATURES = 23
        internal const val SEPARATE_NEGATIVE = 4
        internal const val JOINED_NEGATIVE = 8
        private const val FLOATS = 1024 + 2 * FEATURES + (FEATURES + 1) * 32 + (32 + 1) * 16 + 17
    }
}
