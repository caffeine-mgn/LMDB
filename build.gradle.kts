/*
 * Корневой build-скрипт: общие настройки и публикация.
 *
 * Отдельный `version` для всех модулей: подмодули — часть одного релиза, и
 * расхождение версий между `klmdb` и `klmdb-kdatabase` означало бы, что
 * потребитель может собрать несовместимую пару.
 */

plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kn.clang) apply false
    alias(libs.plugins.dokka) apply false
    alias(libs.plugins.vanniktech.maven.publish) apply false
}

allprojects {
    group = "pw.binom.db"

    version = (rootProject.findProperty("version") as String?)
        ?.takeIf { it.isNotBlank() && it != "unspecified" }
        ?: System.getenv("GITHUB_REF_NAME")?.removePrefix("v")
        ?: "0.1.0"
}
