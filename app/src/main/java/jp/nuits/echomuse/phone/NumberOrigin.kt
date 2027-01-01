package jp.nuits.echomuse.phone

import android.content.Context
import android.content.res.Resources
import jp.nuits.echomuse.R
import java.util.Locale

/** What a phone number tells by itself, without asking anybody. */
internal data class NumberOrigin(
    val place: Place,
    /** ISO codes of the countries with this calling code, only for [Place.ABROAD]. */
    val regions: List<String> = emptyList(),
    val kind: Kind = Kind.OTHER,
    /** The number as [PhoneBook.key] makes it, or empty. */
    val key: String = "",
) {
    enum class Place { JAPAN, ABROAD, UNKNOWN, WITHHELD }
    enum class Kind { LANDLINE, MOBILE, IP, FREE, NAVI, SHORT, OTHER }

    /** Only a whole number of somebody leads to anything. */
    val searchable get() = when (place) {
        Place.JAPAN -> kind != Kind.OTHER && kind != Kind.SHORT
        Place.ABROAD, Place.UNKNOWN -> key.count(Char::isDigit) in 7..15 && key.none { it == '*' || it == '#' }
        Place.WITHHELD -> false
    }

    /** Ends like the numbers of police stations in Japan, but comes from elsewhere. */
    val likePolice get() = (place == Place.ABROAD || place == Place.UNKNOWN) && key.endsWith("0110")

    /** Such as イギリスの番号. Empty for Japan. */
    fun country(resources: Resources): String = when (place) {
        Place.JAPAN -> ""
        Place.WITHHELD -> resources.getString(R.string.number_withheld)
        Place.UNKNOWN -> resources.getString(R.string.number_unknown_country)
        Place.ABROAD -> if (regions == AMERICA) resources.getString(R.string.number_america)
            else resources.getString(R.string.number_country, regions.joinToString(resources.getString(R.string.number_and)) { Locale("", it).getDisplayCountry(resources.configuration.locales[0]) })
    }

    /** Such as 名古屋周辺の固定電話. Empty if it cannot be told. */
    fun describe(context: Context): String = when (kind) {
        Kind.LANDLINE -> Areas.of(context, key).let { if (it.isEmpty()) context.getString(R.string.number_landline) else context.getString(R.string.number_landline_in, it) }
        Kind.MOBILE -> context.getString(R.string.number_mobile)
        Kind.IP -> context.getString(R.string.number_ip)
        Kind.FREE -> context.getString(R.string.number_free)
        Kind.NAVI -> context.getString(R.string.number_navi)
        Kind.SHORT -> context.getString(SERVICES[key] ?: R.string.number_short)
        Kind.OTHER -> ""
    }

    /** The service behind a short number, or empty. */
    fun service(resources: Resources): String = SERVICES[key]?.let(resources::getString).orEmpty()

    override fun toString() = "NumberOrigin($place, $kind)"

    companion object {
        private val SHORT = Regex("1[0-9]{2}|#[0-9]{4}")

        /**
         * Only those that lead to the same service with each network, as the ministries, NTT East and NTT West had them on their pages
         * on 2027-01-01. 104 and 177 have ended. Others, such as 113 and 151, are for the customers of one network. Those for victims of
         * violence are left out on purpose, as everybody in the room can read this.
         */
        private val SERVICES = mapOf(
            "115" to R.string.number_115, "117" to R.string.number_117, "171" to R.string.number_171, "188" to R.string.number_188,
            "#7119" to R.string.number_7119, "#8000" to R.string.number_8000, "#9110" to R.string.number_9110, "#9910" to R.string.number_9910,
        )
        private val AMERICA = listOf("US", "CA")

        fun of(raw: String): NumberOrigin {
            val dialed = DialNumber.home(raw)
            // 184 and 186 before a number only say whether the other end sees the own one.
            val plain = if (dialed.length > 9 && (dialed.startsWith("184") || dialed.startsWith("186"))) dialed.drop(3) else dialed
            return when {
                plain.isEmpty() -> NumberOrigin(Place.WITHHELD)
                plain.startsWith("+") -> abroad(plain)
                plain.startsWith("010") -> abroad("+" + plain.drop(3))
                plain.startsWith("0") && !plain.startsWith("00") -> NumberOrigin(Place.JAPAN, kind = kind(plain), key = plain)
                // Services in Japan. An emergency number has its own hint on the card.
                SHORT.matches(plain) -> NumberOrigin(Place.JAPAN, kind = if (DialNumber.emergency(plain)) Kind.OTHER else Kind.SHORT, key = plain)
                plain.length <= 6 || '*' in plain || '#' in plain -> NumberOrigin(Place.JAPAN, key = plain)
                else -> NumberOrigin(Place.UNKNOWN, key = plain)
            }
        }

        private fun abroad(key: String): NumberOrigin {
            if (key.startsWith("+81")) return of(key)
            val regions = (1..3).firstNotNullOfOrNull { CODES[key.drop(1).take(it)] }
            return if (regions == null) NumberOrigin(Place.UNKNOWN, key = key) else NumberOrigin(Place.ABROAD, regions, key = key)
        }

        private fun kind(number: String) = when {
            number.length == 10 && number.startsWith("0120") || number.length == 11 && number.startsWith("0800") -> Kind.FREE
            number.length == 10 && number.startsWith("0570") -> Kind.NAVI
            number.length == 11 && number.startsWith("050") -> Kind.IP
            number.length == 11 && number.take(3) in setOf("060", "070", "080", "090") -> Kind.MOBILE
            number.length == 10 -> Kind.LANDLINE
            else -> Kind.OTHER
        }

        /** The calling codes with the main country of each, from libphonenumber. Those of satellites and the like have no country. */
        private val CODES: Map<String, List<String>> = ("""
            20EG 27ZA 30GR 31NL 32BE 33FR 34ES 36HU 39IT 40RO 41CH 43AT 44GB 45DK 46SE 47NO 48PL 49DE 51PE 52MX 53CU 54AR 55BR 56CL 57CO
            58VE 60MY 61AU 62ID 63PH 64NZ 65SG 66TH 82KR 84VN 86CN 90TR 91IN 92PK 93AF 94LK 95MM 98IR 211SS 212MA 213DZ 216TN 218LY 220GM
            221SN 222MR 223ML 224GN 225CI 226BF 227NE 228TG 229BJ 230MU 231LR 232SL 233GH 234NG 235TD 236CF 237CM 238CV 239ST 240GQ 241GA
            242CG 243CD 244AO 245GW 246IO 247AC 248SC 249SD 250RW 251ET 252SO 253DJ 254KE 255TZ 256UG 257BI 258MZ 260ZM 261MG 262RE 263ZW
            264NA 265MW 266LS 267BW 268SZ 269KM 290SH 291ER 297AW 298FO 299GL 350GI 351PT 352LU 353IE 354IS 355AL 356MT 357CY 358FI 359BG
            370LT 371LV 372EE 373MD 374AM 375BY 376AD 377MC 378SM 380UA 381RS 382ME 383XK 385HR 386SI 387BA 389MK 420CZ 421SK 423LI 500FK
            501BZ 502GT 503SV 504HN 505NI 506CR 507PA 508PM 509HT 590GP 591BO 592GY 593EC 594GF 595PY 596MQ 597SR 598UY 599CW 670TL 672NF
            673BN 674NR 675PG 676TO 677SB 678VU 679FJ 680PW 681WF 682CK 683NU 685WS 686KI 687NC 688TV 689PF 690TK 691FM 692MH 850KP 852HK
            853MO 855KH 856LA 880BD 886TW 960MV 961LB 962JO 963SY 964IQ 965KW 966SA 967YE 968OM 970PS 971AE 972IL 973BH 974QA 975BT 976MN
            977NP 992TJ 993TM 994AZ 995GE 996KG 998UZ
            """.trim().split(Regex("\\s+")).associate { it.dropLast(2) to listOf(it.takeLast(2)) }) +
            mapOf("1" to AMERICA, "7" to listOf("RU", "KZ"))
    }
}

/** The places of the area codes in Japan, from libphonenumber, see THIRD_PARTY_NOTICES.md. */
internal object Areas {
    /** The code without its 0, and the name in Japanese and in English. */
    @Volatile private var known: Map<String, Pair<String, String>>? = null

    /** The first time it reads a file. */
    fun of(context: Context, number: String): String {
        val all = known ?: context.assets.open("phone/areas-jp.tsv").bufferedReader().useLines { lines ->
            lines.map { it.split('\t') }.filter { it.size == 3 }.associate { (code, japanese, english) -> code to (japanese to english) }
        }.also { known = it }
        val found = (5 downTo 1).firstNotNullOfOrNull { all[number.drop(1).take(it)] } ?: return ""
        return if (context.resources.configuration.locales[0].language == "ja") found.first else found.second
    }
}
