package org.paperlight.ereader.data

import android.content.Context
import android.graphics.Typeface
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight bundled SIL OFL 1.1 light-novel fonts stored in `assets/fonts/`.
 * All 4 static Regular TTFs total ~190 KB uncompressed and work on Android 5.0–15 (API 21–35).
 */
object BundledFonts {

    private val cache = ConcurrentHashMap<FontFamilyOption, Typeface>()
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]")

    fun assetPathFor(option: FontFamilyOption): String? = when (option) {
        FontFamilyOption.GARAMOND -> "fonts/EBGaramond-Regular.ttf"
        FontFamilyOption.BASKERVILLE -> "fonts/LibreBaskerville-Regular.ttf"
        FontFamilyOption.LORA -> "fonts/Lora-Regular.ttf"
        FontFamilyOption.CRIMSON -> "fonts/CrimsonPro-Regular.ttf"
        else -> null
    }

    fun displayNameFor(option: FontFamilyOption): String? = when (option) {
        FontFamilyOption.GARAMOND -> "EB Garamond"
        FontFamilyOption.BASKERVILLE -> "Libre Baskerville"
        FontFamilyOption.LORA -> "Lora"
        FontFamilyOption.CRIMSON -> "Crimson Pro"
        else -> null
    }

    fun getTypeface(context: Context, option: FontFamilyOption): Typeface? {
        cache[option]?.let { return it }
        val path = assetPathFor(option) ?: return null
        val loaded = runCatching {
            Typeface.createFromAsset(context.applicationContext.assets, path)
        }.getOrNull() ?: return null
        cache[option] = loaded
        return loaded
    }

    /**
     * Maps common EPUB / light-novel serif font family names to the closest bundled SIL OFL 1.1 font.
     */
    fun matchBundledOption(cssFontName: String): FontFamilyOption? {
        val key = NON_ALNUM_REGEX.replace(cssFontName.lowercase(), "")
        if (key.isEmpty()) return null
        return when {
            key in GARAMOND_ALIASES || key.contains("garamond") || key.contains("cormorant") ->
                FontFamilyOption.GARAMOND
            key in BASKERVILLE_ALIASES || key.contains("baskerville") || key.contains("caslon") ->
                FontFamilyOption.BASKERVILLE
            key in LORA_ALIASES || key.contains("lora") || key.contains("merriweather") ||
                key.contains("sourceserif") || key.contains("literata") || key.contains("bookerly") ->
                FontFamilyOption.LORA
            key in CRIMSON_ALIASES || key.contains("crimson") || key.contains("minion") ||
                key.contains("palatino") || key.contains("sabon") || key.contains("bookantiqua") ->
                FontFamilyOption.CRIMSON
            else -> null
        }
    }

    fun isCoveredByBundledFont(cssFontName: String): Boolean =
        matchBundledOption(cssFontName) != null

    private val GARAMOND_ALIASES = setOf(
        "ebgaramond", "garamond", "adobegaramond", "adobegaramondpro", "agaramond", "agaramondpro",
        "garamondpremrpro", "garamondpremierpro", "cormorantgaramond", "cormorant", "ebgaramond12"
    )

    private val BASKERVILLE_ALIASES = setOf(
        "librebaskerville", "baskerville", "baskervilleoldface", "baskervillemt", "mrseaves",
        "librecaslon", "librecaslontext", "caslon", "adobecaslon", "adobecaslonpro", "acaslonpro",
        "bembo", "bembostd"
    )

    private val LORA_ALIASES = setOf(
        "lora", "bookerly", "literata", "charter", "bitstreamcharter", "merriweather",
        "sourceserif", "sourceserifpro", "sourceserif4", "notoserif", "caecilialtstd", "caecilia",
        "pmncaecilia", "gelasio", "ptserif", "liberationserif"
    )

    private val CRIMSON_ALIASES = setOf(
        "crimson", "crimsonpro", "crimsontext", "minion", "minionpro", "minionstd",
        "sabon", "sabonnext", "palatino", "palatinolinotype", "bookantiqua",
        "adobejenson", "adobejensonpro", "ajensonpro", "jenson", "garalde"
    )
}
