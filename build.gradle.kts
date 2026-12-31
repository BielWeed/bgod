plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("com.google.devtools.ksp") version "2.0.21-1.0.28" apply false
    id("com.google.dagger.hilt.android") version "2.52" apply false
    // Telas no computador (:computador-telas). A 1.7.x é a mesma geração do compose-bom 2024.12.01 do app; a 1.8+ pede Kotlin 2.1.
    id("org.jetbrains.compose") version "1.7.3" apply false
}
