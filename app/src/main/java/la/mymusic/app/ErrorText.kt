package la.mymusic.app

import android.content.Context
import androidx.media3.datasource.HttpDataSource
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.exceptions.UnsupportedContentInCountryException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException

/** Turns YouTube / player errors into a short Lao explanation the user can act on. */
object ErrorText {
    private fun causes(e: Throwable?) = generateSequence(e) { it.cause }.take(12)

    /** The connection failed, not the video: worth trying again by itself. */
    fun isNetwork(error: Throwable?): Boolean = causes(error).any {
        it is java.net.UnknownHostException || it is java.net.SocketException ||
            it is java.net.SocketTimeoutException || it is java.io.InterruptedIOException ||
            it is javax.net.ssl.SSLException || it is java.net.ProtocolException
    }

    /** YouTube said no to this video: trying again will not help. */
    fun isFinal(error: Throwable?): Boolean = causes(error).any { it is ContentNotAvailableException }

    fun of(ctx: Context, error: Throwable?): String {
        var e = error
        var raw: String? = null
        while (e != null) {
            raw = raw ?: e.message
            val res = when (e) {
                is GeographicRestrictionException, is UnsupportedContentInCountryException -> R.string.why_geo
                is AgeRestrictedContentException -> R.string.why_age
                is PrivateContentException -> R.string.why_private
                is PaidContentException, is YoutubeMusicPremiumContentException -> R.string.why_paid
                is AccountTerminatedException -> R.string.why_removed
                is SignInConfirmNotBotException, is ReCaptchaException -> R.string.why_bot
                is HttpDataSource.InvalidResponseCodeException ->
                    if (e.responseCode == 403) R.string.why_403 else null
                is ContentNotAvailableException -> R.string.why_unavailable
                else -> null
            }
            if (res != null) return ctx.getString(res)
            e = e.cause
        }
        val m = raw.orEmpty()
        return when {
            m.contains("country", true) || m.contains("blocked", true) -> ctx.getString(R.string.why_geo)
            m.contains("age", true) && m.contains("confirm", true) -> ctx.getString(R.string.why_age)
            m.contains("not a bot", true) -> ctx.getString(R.string.why_bot)
            else -> m.ifBlank { error?.javaClass?.simpleName ?: "?" }
        }
    }
}
