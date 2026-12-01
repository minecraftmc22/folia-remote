// 根构建脚本：只声明插件版本，不应用。
// AGP 9 内置 Kotlin，不再声明 org.jetbrains.kotlin.android。
plugins {
    id("com.android.application") version "9.3.2" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.10" apply false
}
