package com.sublab.audio.model

import androidx.compose.ui.graphics.Color

enum class SubViewMode(val labelEn: String, val labelFa: String) {
    REAL("REAL", "سه‌بعدی واقعی"),
    XRAY("RAYOS X", "اشعه ایکس"),
    FRONT("FRENTE", "روبه‌رو")
}

enum class AudioSourceMode(val labelFa: String) {
    MUSIC_FILE("آهنگ گوشی"),
    DEMO_TRACK("دموی بیس داخلی"),
    TONE_GEN("ژنراتور هرتز"),
    SWEEP_TEST("تست EXCURSIÓN")
}

data class SubwooferModel(
    val id: String,
    val code: String,
    val titleFa: String,
    val sizeInch: Int,
    val rmsWatts: Int,
    val peakWatts: Int,
    val xmaxMm: Float,
    val fsHz: Int,
    val voiceCoilInch: Float,
    val magnetStacks: Int,
    val isNeodymium: Boolean,
    val surroundThickness: Float,
    val dampingFactor: Float,
    val accentHex: Long,
    val spiderHex: Long,
    val badgeTag: String,
    val descriptionFa: String
) {
    val accentColor: Color get() = Color(accentHex)
    val spiderColor: Color get() = Color(spiderHex)
}

object SubwooferCatalog {
    val models: List<SubwooferModel> = listOf(
        SubwooferModel(
            id = "svi_1230",
            code = "SVi-1230-HR",
            titleFa = "ساب ۱۲ اینچ اکسترِم روزمره",
            sizeInch = 12,
            rmsWatts = 1500,
            peakWatts = 3000,
            xmaxMm = 28.5f,
            fsHz = 28,
            voiceCoilInch = 3.0f,
            magnetStacks = 2,
            isNeodymium = false,
            surroundThickness = 1.15f,
            dampingFactor = 0.88f,
            accentHex = 0xFFD9A441,
            spiderHex = 0xFFB8762C,
            badgeTag = "DAILY SPL",
            descriptionFa = "مدل کلاسیک با فوم ضخیم High-Roll و اسپایدر مسی؛ متعادل برای بیس‌های ۱۷ تا ۵۰ هرتز."
        ),
        SubwooferModel(
            id = "mega_18",
            code = "MEGA-18 INFRA",
            titleFa = "هیولای ۱۸ اینچ اینفراسونیک",
            sizeInch = 18,
            rmsWatts = 6000,
            peakWatts = 12000,
            xmaxMm = 52.0f,
            fsHz = 17,
            voiceCoilInch = 4.0f,
            magnetStacks = 3,
            isNeodymium = false,
            surroundThickness = 1.38f,
            dampingFactor = 0.94f,
            accentHex = 0xFFC6FF00,
            spiderHex = 0xFFD9821E,
            badgeTag = "17Hz MONSTER",
            descriptionFa = "طراحی‌شده برای فرکانس‌های زیر ۲۰ هرتز (Hair-Trick) با جابه‌جایی عظیم ۵۲ میلی‌متری صفحه."
        ),
        SubwooferModel(
            id = "titan_15",
            code = "TITAN-15 SPL",
            titleFa = "تایتان ۱۵ اینچ مسابقه‌ای",
            sizeInch = 15,
            rmsWatts = 4000,
            peakWatts = 8000,
            xmaxMm = 42.0f,
            fsHz = 24,
            voiceCoilInch = 3.5f,
            magnetStacks = 3,
            isNeodymium = false,
            surroundThickness = 1.28f,
            dampingFactor = 0.91f,
            accentHex = 0xFFFF2E4C,
            spiderHex = 0xFFC75B2B,
            badgeTag = "COMPETITION",
            descriptionFa = "مگنت سه‌طبقه سنگین با سبد آلومینیومی تقویت‌شده و کوبش انفجاری روی ریتم‌های Rebassed."
        ),
        SubwooferModel(
            id = "phantom_12",
            code = "PHANTOM-12 NEO",
            titleFa = "فانتوم ۱۲ اینچ نئودیمیوم کربن",
            sizeInch = 12,
            rmsWatts = 2500,
            peakWatts = 5000,
            xmaxMm = 35.0f,
            fsHz = 26,
            voiceCoilInch = 3.0f,
            magnetStacks = 1,
            isNeodymium = true,
            surroundThickness = 1.12f,
            dampingFactor = 0.85f,
            accentHex = 0xFFA855F7,
            spiderHex = 0xFFCC7A29,
            badgeTag = "CARBON NEO",
            descriptionFa = "موتور فشرده نئودیمیوم با پاسخ آنی فوق‌العاده سریع و صفحه فیبرکربن سبک."
        ),
        SubwooferModel(
            id = "apex_10",
            code = "APEX-10 SQ",
            titleFa = "اپکس ۱۰ اینچ استودیویی SQ",
            sizeInch = 10,
            rmsWatts = 750,
            peakWatts = 1500,
            xmaxMm = 16.5f,
            fsHz = 34,
            voiceCoilInch = 2.5f,
            magnetStacks = 1,
            isNeodymium = false,
            surroundThickness = 0.90f,
            dampingFactor = 0.80f,
            accentHex = 0xFF38BDF8,
            spiderHex = 0xFFA66B2B,
            badgeTag = "AUDIOPHILE",
            descriptionFa = "دقیق، کوبنده و خشک برای بیس‌های تمیز و تفکیک‌شده بدون کش‌آمدن اضافه."
        )
    )

    fun findById(id: String): SubwooferModel = models.firstOrNull { it.id == id } ?: models.first()
}
