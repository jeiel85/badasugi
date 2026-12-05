package com.jeiel85.badasugi

/**
 * 버전 이름 → versionCode. app/build.gradle.kts 와 같은 식(major*10000 + minor*100 + patch)이어야 한다.
 * 업데이트 확인에서 릴리스 태그(v0.5.1 등)를 지금 설치된 버전과 비교할 때 쓴다.
 */
object AppVersion {
    fun codeOf(name: String): Int? {
        val core = name.trim().removePrefix("v").removePrefix("V").split('-', '+').first()
        val parts = core.split('.')
        if (parts.size != 3) return null
        val n = parts.map { p -> p.toIntOrNull()?.takeIf { it >= 0 } ?: return null }
        if (n[1] > 99 || n[2] > 99) return null
        return n[0] * 10000 + n[1] * 100 + n[2]
    }
}
