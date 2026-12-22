package kz.aifrauddetector

import java.io.InputStream
import java.util.Base64
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * The website's full model, run on the phone: the same 6 base models and
 * the same learned combiner ("stacker") as fraud_model.FraudEnsemble.score().
 *
 *   lr     StandardScaler + logistic regression on the 25 rule features
 *   rf     StandardScaler + random forest (50 trees) on the same features
 *   gb     StandardScaler + gradient boosting (50 trees) on the same features
 *   tfidf  word 1-2-gram TF-IDF + multinomial Naive Bayes
 *   char   character 2-5-gram TF-IDF + logistic regression (FraudScorer)
 *   mlp    the same TF-IDF vector, 5,000 kept n-grams -> a neural network
 *          with one hidden layer (16 ReLU units, 8-bit first layer)
 *   boost  the rule boost (FraudRules.boost)
 *   final  logistic regression over the logits of the six + the boost
 *
 * Port of the browser extension's ensemble.js. Every number comes from
 * assets/ensemble_model.json - the extension's own file, copied by
 * scripts/build_android_model.py. EnsembleScorerTest checks every score
 * against scikit-learn on 5,000+ texts, so the app, the site and the
 * extension give the same probability for the same message.
 *
 * Pure Kotlin, no Android classes: runs in JVM unit tests unchanged.
 */
class EnsembleScorer private constructor(m: Map<String, Any?>, private val rules: FraudRules) : MessageScorer {

    private class Tree(t: Map<String, Any?>) {
        val feature = JsonReader.ints(t["feature"])
        val threshold = JsonReader.doubles(t["threshold"])
        val left = JsonReader.ints(t["left"])
        val right = JsonReader.ints(t["right"])
        val value = JsonReader.doubles(t["value"])

        /** scikit-learn compares float32 inputs with the stored thresholds. */
        fun eval(xs: DoubleArray): Double {
            var n = 0
            while (left[n] != -1) n = if (xs[feature[n]].toFloat().toDouble() <= threshold[n]) left[n] else right[n]
            return value[n]
        }
    }

    /** A model on the standardised rule features. */
    private open class OnFeatures(p: Map<String, Any?>) {
        private val mean = JsonReader.doubles(p["mean"])
        private val scale = JsonReader.doubles(p["scale"])
        fun scaled(x: DoubleArray) = DoubleArray(x.size) { (x[it] - mean[it]) / scale[it] }
    }

    val fingerprint: String = m["training_fingerprint"] as String
    private val featureNames = JsonReader.strings(m["features"])

    private val lr = JsonReader.obj(m["lr"])
    private val lrScaler = OnFeatures(lr)
    private val lrCoef = JsonReader.doubles(lr["coef"])
    private val lrIntercept = JsonReader.num(lr["intercept"])

    private val rf = JsonReader.obj(m["rf"])
    private val rfScaler = OnFeatures(rf)
    private val rfTrees = JsonReader.list(rf["trees"]).map { Tree(JsonReader.obj(it)) }

    private val gb = JsonReader.obj(m["gb"])
    private val gbScaler = OnFeatures(gb)
    private val gbInit = JsonReader.num(gb["init"])
    private val gbRate = JsonReader.num(gb["learning_rate"])
    private val gbTrees = JsonReader.list(gb["trees"]).map { Tree(JsonReader.obj(it)) }

    private val tfidf = JsonReader.obj(m["tfidf"])
    private val tfidfMin = JsonReader.ints(tfidf["ngram_range"])[0]
    private val tfidfMax = JsonReader.ints(tfidf["ngram_range"])[1]
    private val tfidfPrior = JsonReader.num(tfidf["prior"])
    private val tfidfVocab = weights(tfidf["vocab"]) // n-gram -> [idf, log-odds]

    private val char = JsonReader.obj(m["char"])
    private val charVocab = weights(char["vocab"]) // n-gram -> [idf, coefficient]
    private val charScorer = JsonReader.ints(char["ngram_range"]).let { (lo, hi) ->
        FraudScorer(charVocab, JsonReader.num(char["intercept"]), lo, hi, normalize = false)
    }

    private val mlp = JsonReader.obj(m["mlp"])
    private val mlpHidden = JsonReader.num(mlp["hidden"]).toInt()
    private val mlpRow = JsonReader.strings(mlp["ngrams"]).withIndex().associate { (i, g) -> g to i }
    private val mlpW1: ByteArray = Base64.getDecoder().decode(mlp["w1_int8"] as String)
    private val mlpW1Scale = JsonReader.doubles(mlp["w1_scale"])
    private val mlpB1 = JsonReader.doubles(mlp["b1"])
    private val mlpW2 = JsonReader.doubles(mlp["w2"])
    private val mlpB2 = JsonReader.num(mlp["b2"])

    private val stacker = JsonReader.obj(m["stacker"])
    private val stackInputs = JsonReader.strings(stacker["inputs"])
    private val stackCoef = JsonReader.doubles(stacker["coef"])
    private val stackIntercept = JsonReader.num(stacker["intercept"])

    init {
        require(m["format"] == FORMAT) { "unknown model format ${m["format"]}" }
        // The app always cleans up the text the same way the site does
        require(m["normalize"] == true && m["translit"] == true) { "model needs text clean-up this app does not do" }
        require(mlpW1.size == mlpRow.size * mlpHidden) { "bad mlp weights" }
        require(lrCoef.size == featureNames.size && stackCoef.size == stackInputs.size) { "bad model sizes" }
    }

    private fun lr(x: DoubleArray): Double {
        val xs = lrScaler.scaled(x)
        var z = lrIntercept
        for (i in xs.indices) z += lrCoef[i] * xs[i]
        return sigmoid(z)
    }

    private fun rf(x: DoubleArray): Double {
        val xs = rfScaler.scaled(x)
        var s = 0.0
        for (t in rfTrees) s += t.eval(xs)
        return s / rfTrees.size
    }

    private fun gb(x: DoubleArray): Double {
        val xs = gbScaler.scaled(x)
        var raw = gbInit
        for (t in gbTrees) raw += gbRate * t.eval(xs)
        return sigmoid(raw)
    }

    private fun tfidf(prepared: String): Double {
        val counts = LinkedHashMap<String, Int>()
        for (g in wordNgrams(wordTokens(prepared.lowercase()), tfidfMin, tfidfMax)) {
            if (g in tfidfVocab) counts[g] = (counts[g] ?: 0) + 1
        }
        var dot = 0.0
        var sq = 0.0
        for ((g, c) in counts) {
            val (idf, delta) = tfidfVocab.getValue(g)
            val w = c * idf
            dot += w * delta
            sq += w * w
        }
        return sigmoid(tfidfPrior + if (sq > 0) dot / sqrt(sq) else 0.0)
    }

    /** The neural member. Its input is the char model's TF-IDF vector (same
     *  n-grams, same idf, normalised over ALL of them, as scikit-learn does
     *  before the 5,000 are kept); only the kept n-grams feed the network. */
    private fun mlp(prepared: String): Double {
        val counts = LinkedHashMap<String, Int>()
        for (g in charScorer.ngrams(prepared)) if (g in charVocab) counts[g] = (counts[g] ?: 0) + 1
        var sq = 0.0
        val rows = ArrayList<Int>()
        val tf = ArrayList<Double>()
        for ((g, c) in counts) {
            val w = (1.0 + ln(c.toDouble())) * charVocab.getValue(g)[0]
            sq += w * w
            mlpRow[g]?.let { rows.add(it); tf.add(w) }
        }
        val norm = if (sq > 0) sqrt(sq) else 1.0
        val h = mlpB1.copyOf()
        for (k in rows.indices) {
            val x = tf[k] / norm
            val base = rows[k] * mlpHidden
            for (j in 0 until mlpHidden) h[j] += x * (mlpW1[base + j] * mlpW1Scale[j])
        }
        var z = mlpB2
        for (j in 0 until mlpHidden) if (h[j] > 0) z += h[j] * mlpW2[j]
        return sigmoid(z)
    }

    /** Every stacker input and "final" for one message (fraud_model names). */
    fun scores(text: String): Map<String, Double> {
        val f = rules.features(text)
        val x = f.vector(featureNames)
        val prepared = rules.prepare(text)
        val s = linkedMapOf(
            "lr" to lr(x), "rf" to rf(x), "gb" to gb(x), "tfidf" to tfidf(prepared),
            "char" to charScorer.probability(prepared), "mlp" to mlp(prepared), "boost" to rules.boost(f),
        )
        var z = stackIntercept
        stackInputs.forEachIndexed { i, k ->
            val v = s[k] ?: throw IllegalStateException("unknown stacker input $k")
            z += stackCoef[i] * if (k == "boost") v else logit(v)
        }
        s["final"] = sigmoid(z)
        return s
    }

    /** Final probability (a real one-time-code SMS capped below the 0.5
     *  line, as on the site), the words that pushed it up, and the notes. */
    override fun analyze(text: String, topWords: Int): MessageScorer.Result {
        val code = rules.isCodeNotification(text)
        val p = scores(text).getValue("final")
        return MessageScorer.Result(
            probability = if (code) minOf(p, FraudRules.CODE_NOTIFICATION_CAP) else p,
            suspiciousWords = charScorer.suspiciousWords(rules.prepare(text), topWords),
            codeNotification = code,
            warningLanguage = !code && rules.hasWarningLanguage(text),
        )
    }

    companion object {
        private const val FORMAT = "fraud_ensemble_v1"

        fun load(input: InputStream, rules: FraudRules): EnsembleScorer =
            EnsembleScorer(JsonReader.obj(JsonReader.parse(input)), rules)

        private fun sigmoid(z: Double): Double = 1.0 / (1.0 + exp(-z))

        /** fraud_model._logit: clipped so 0 and 1 never become infinite. */
        private fun logit(p: Double): Double {
            val q = p.coerceIn(1e-4, 1 - 1e-4)
            return ln(q / (1 - q))
        }

        private fun weights(v: Any?): Map<String, DoubleArray> {
            val out = HashMap<String, DoubleArray>()
            for ((g, w) in JsonReader.obj(v)) out[g] = JsonReader.doubles(w).also { require(it.size == 2) }
            return out
        }

        /** scikit-learn's token_pattern (?u)\b\w\w+\b on lower-cased text:
         *  every run of word characters at least 2 long. */
        internal fun wordTokens(lower: String): List<String> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var n = 0
            fun flush() { if (n >= 2) out.add(cur.toString()); cur.setLength(0); n = 0 }
            var i = 0
            while (i < lower.length) {
                val cp = lower.codePointAt(i)
                if (FraudRules.isWordChar(cp)) { cur.appendCodePoint(cp); n++ } else flush()
                i += Character.charCount(cp)
            }
            flush()
            return out
        }

        internal fun wordNgrams(tokens: List<String>, nMin: Int, nMax: Int): List<String> {
            val out = ArrayList<String>()
            for (n in nMin..minOf(nMax, tokens.size)) {
                for (i in 0..tokens.size - n) out.add(tokens.subList(i, i + n).joinToString(" "))
            }
            return out
        }
    }
}
