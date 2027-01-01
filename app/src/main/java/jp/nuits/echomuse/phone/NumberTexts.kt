package jp.nuits.echomuse.phone

import android.content.Context
import jp.nuits.echomuse.R

/** What the cards say about a number. It never claims that a call is safe, because a caller can show the number of somebody else. */
internal class NumberTexts(private val context: Context) {
    /** Before or without a search. */
    fun plain(origin: NumberOrigin) = check(origin, "", CallerCheck.Tone.PLAIN)

    fun asking(origin: NumberOrigin) = check(origin, s(R.string.number_asking), CallerCheck.Tone.PLAIN)

    fun failed(origin: NumberOrigin) = check(origin, s(R.string.number_failed), CallerCheck.Tone.PLAIN)

    /** [outgoing]: the user calls the number, so nobody can have faked it. */
    fun of(origin: NumberOrigin, found: NumberFinding, outgoing: Boolean): CallerCheck {
        val reports = s(R.string.number_reports, found.reports)
        return when {
            found.published && found.warned -> check(origin, s(R.string.number_published, found.organization), CallerCheck.Tone.WARNING, reports)
            found.published -> check(origin, s(R.string.number_published, found.organization), CallerCheck.Tone.KNOWN, if (outgoing) "" else s(R.string.number_faked))
            found.warned -> check(origin, reports, CallerCheck.Tone.WARNING, if (found.organization.isEmpty()) found.about else maybe(found))
            found.organization.isNotEmpty() -> check(origin, maybe(found), CallerCheck.Tone.PLAIN, if (found.reports > 0) reports else s(R.string.number_not_confirmed))
            found.reports > 0 -> check(origin, s(R.string.number_one_report), CallerCheck.Tone.PLAIN)
            else -> check(origin, s(R.string.number_not_found), CallerCheck.Tone.PLAIN)
        }
    }

    /** In a few words for the history of calls, or empty. */
    fun brief(found: NumberFinding): String = when {
        found.warned -> s(R.string.number_reports, found.reports)
        found.published -> found.organization
        found.organization.isNotEmpty() -> maybe(found)
        else -> ""
    }

    fun service(raw: String): String = NumberOrigin.of(raw).service(context.resources)

    private fun maybe(found: NumberFinding) = s(R.string.number_maybe, found.organization)

    private fun check(origin: NumberOrigin, verdict: String, tone: CallerCheck.Tone, more: String = ""): CallerCheck {
        // This one is certain without a search, so it goes first.
        val detail = if (origin.likePolice) s(R.string.number_police) else more.ifEmpty { origin.describe(context) }
        val alone = verdict.isEmpty()
        return CallerCheck(origin.country(context.resources), unusual = origin.place != NumberOrigin.Place.JAPAN,
            verdict = if (alone) detail else verdict, tone = tone, detail = if (alone) "" else detail)
    }

    private fun s(id: Int, vararg values: Any) = context.getString(id, *values)
}
