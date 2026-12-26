package com.pocketlink.app

internal object InternetPolicy {
    data class Profile(val name:String, val width:Int, val fps:Int, val quality:Int,
                       val screenKiB:Int, val cameraKiB:Int, val fileKiB:Int, val videoFps:Int)
    val choices = listOf(
        Profile("Экономный",960,8,56,240,160,256,12),
        Profile("Баланс",1600,12,68,640,448,1024,24),
        Profile("Высокое качество",1920,24,80,1280,896,2048,30)
    )
    val current get() = choices[Prefs.internetQuality]
    fun retry(attempt: Int, status: Int, jitter: Int): Long {
        val delay = if (status in setOf(401,403,429)) 65000L
                    else minOf(60000L,1500L shl (attempt-1).coerceIn(0,6))
        return delay + jitter.coerceIn(0,1000)
    }
    fun intervalNs(bytes:Int, kib:Int) = bytes.toLong() * 1_000_000_000L / (kib * 1024L)
}
