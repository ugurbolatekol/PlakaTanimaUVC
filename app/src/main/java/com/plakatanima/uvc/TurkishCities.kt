package com.plakatanima.uvc

object TurkishCities {
    private val map = mapOf(
        1 to "ADANA", 2 to "ADIYAMAN", 3 to "AFYONKARAHÄ°SAR", 4 to "AÄRI", 5 to "AMASYA",
        6 to "ANKARA", 7 to "ANTALYA", 8 to "ARTVÄ°N", 9 to "AYDIN", 10 to "BALIKESÄ°R",
        11 to "BÄ°LECÄ°K", 12 to "BÄ°NGÃ–L", 13 to "BÄ°TLÄ°S", 14 to "BOLU", 15 to "BURDUR",
        16 to "BURSA", 17 to "Ã‡ANAKKALE", 18 to "Ã‡ANKIRI", 19 to "Ã‡ORUM", 20 to "DENÄ°ZLÄ°",
        21 to "DÄ°YARBAKIR", 22 to "EDÄ°RNE", 23 to "ELAZIÄ", 24 to "ERZÄ°NCAN", 25 to "ERZURUM",
        26 to "ESKÄ°ÅEHÄ°R", 27 to "GAZÄ°ANTEP", 28 to "GÄ°RESUN", 29 to "GÃœMÃœÅHANE", 30 to "HAKKARÄ°",
        31 to "HATAY", 32 to "ISPARTA", 33 to "MERSÄ°N", 34 to "Ä°STANBUL", 35 to "Ä°ZMÄ°R",
        36 to "KARS", 37 to "KASTAMONU", 38 to "KAYSERÄ°", 39 to "KIRKLARELÄ°", 40 to "KIRÅEHÄ°R",
        41 to "KOCAELÄ°", 42 to "KONYA", 43 to "KÃœTAHYA", 44 to "MALATYA", 45 to "MANÄ°SA",
        46 to "KAHRAMANMARAÅ", 47 to "MARDÄ°N", 48 to "MUÄLA", 49 to "MUÅ", 50 to "NEVÅEHÄ°R",
        51 to "NÄ°ÄDE", 52 to "ORDU", 53 to "RÄ°ZE", 54 to "SAKARYA", 55 to "SAMSUN",
        56 to "SÄ°Ä°RT", 57 to "SÄ°NOP", 58 to "SÄ°VAS", 59 to "TEKÄ°RDAÄ", 60 to "TOKAT",
        61 to "TRABZON", 62 to "TUNCELÄ°", 63 to "ÅANLIURFA", 64 to "UÅAK", 65 to "VAN",
        66 to "YOZGAT", 67 to "ZONGULDAK", 68 to "AKSARAY", 69 to "BAYBURT", 70 to "KARAMAN",
        71 to "KIRIKKALE", 72 to "BATMAN", 73 to "ÅIRNAK", 74 to "BARTIN", 75 to "ARDAHAN",
        76 to "IÄDIR", 77 to "YALOVA", 78 to "KARABÃœK", 79 to "KÄ°LÄ°S", 80 to "OSMANÄ°YE",
        81 to "DÃœZCE"
    )

    fun getCity(plate: String): String {
        val code = plate.take(2).toIntOrNull() ?: return ""
        return map[code] ?: ""
    }
}