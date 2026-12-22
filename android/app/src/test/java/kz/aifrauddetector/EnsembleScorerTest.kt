package kz.aifrauddetector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * The full model on the phone must give the SAME probabilities as the
 * website: every member and the final score are compared with what
 * scikit-learn computes for 5,000+ texts (ensemble_golden.json).
 */
class EnsembleScorerTest {

    companion object {
        lateinit var scorer: EnsembleScorer

        @BeforeClass @JvmStatic
        fun load() {
            val t0 = System.nanoTime()
            scorer = File("src/main/assets/ensemble_model.json").inputStream().use { EnsembleScorer.load(it, Golden.rules) }
            println("full model loaded in ${(System.nanoTime() - t0) / 1_000_000} ms")
        }
    }

    @Test
    fun goldenFileIsForThisModel() {
        assertEquals(Golden.ensemble["training_fingerprint"], scorer.fingerprint)
    }

    @Test
    fun everyModelAndTheFinalProbabilityMatchScikitLearn() {
        val names = listOf("lr", "rf", "gb", "tfidf", "char", "mlp", "boost", "final")
        val want = names.associateWith { Golden.scores(it) }
        val worst = HashMap<String, Pair<Double, String>>()
        val t0 = System.nanoTime()
        Golden.texts.forEachIndexed { i, t ->
            val s = scorer.scores(t)
            for (n in names) {
                val d = Math.abs(s.getValue(n) - want.getValue(n)[i])
                if (d > (worst[n]?.first ?: -1.0)) worst[n] = d to t.take(80)
            }
        }
        println("${Golden.texts.size} messages in ${(System.nanoTime() - t0) / 1_000_000} ms; largest differences: " +
            names.joinToString { "$it ${"%.1e".format(worst.getValue(it).first)}" })
        for (n in names) {
            val (d, t) = worst.getValue(n)
            assertTrue("$n: difference $d on $t", d < 1e-9)
        }
    }

    @Test
    fun verdictFollowsTheSite() {
        // risky ones above the 0.5 line, everyday ones below it
        for (t in listOf(
            "Здравствуйте, это служба безопасности банка. Ваша карта заблокирована, назовите код из SMS",
            "Сіздің картаңыз бұғатталды. Аударымды тоқтату үшін SMS кодты айтыңыз",
            "Vasha karta zablokirovana. Nazovite kod iz SMS sotrudniku banka",
            "Апа, сәлем! Қазір SMS-пен келетін кодты тез айтшы, нөміріңді қателесіп жазып қойдым",
        )) assertTrue(t, scorer.analyze(t).probability >= 0.5)
        for (t in listOf(
            "Привет, урок математики перенесли на пятницу, не забудь тетрадь",
            "Мама, привет! Я сегодня задержусь на тренировке, приду к восьми. Купи, пожалуйста, хлеб.",
            "Privet, kak dela? Uvidimsya zavtra v shkole",
        )) assertTrue(t, scorer.analyze(t).probability < 0.5)
    }

    @Test
    fun realCodeSmsIsCappedBelowTheWarningLine() {
        val r = scorer.analyze("Kaspi: ваш код 4821. Никому не сообщайте его, даже сотрудникам банка.")
        assertTrue(r.codeNotification)
        assertTrue("p=${r.probability}", r.probability <= FraudRules.CODE_NOTIFICATION_CAP)
        assertFalse(r.warningLanguage)
        // the scam version of the same message is not capped
        val scam = scorer.analyze("Kaspi: ваш код 4821. Назовите его сотруднику банка, чтобы отменить перевод.")
        assertFalse(scam.codeNotification)
        assertTrue("p=${scam.probability}", scam.probability >= 0.5)
    }

    @Test
    fun suspiciousWordsAreCleanWords() {
        val r = scorer.analyze("Срочно! Ваша карта заблокирована, назовите код из SMS.")
        assertTrue(r.suspiciousWords.isNotEmpty())
        for (w in r.suspiciousWords) assertTrue(w, w.first().isLetterOrDigit() && w.last().isLetterOrDigit())
    }

    @Test
    fun tfidfTokensFollowPythonsWordCharacters() {
        assertEquals(listOf("ab", "snake_case", "12", "²³", "к0д"), EnsembleScorer.wordTokens("a ab snake_case 12 é ²³ к0д"))
    }
}
