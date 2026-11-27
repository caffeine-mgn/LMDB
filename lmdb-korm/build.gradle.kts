plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

/*
 * ORM-слой LMDB.
 *
 * Переиспользует метаданные `korm` (EntityDescription и аннотации), но не его
 * SQL-генератор: LMDB SQL не понимает. Хранилище строк берётся из
 * `lmdb-kdatabase` — LmdbTableStore.
 */

group = "pw.binom.db"

kotlin {
    /*
     * Таргеты взяты из `korm:0.1.0` без расширения: если объявить таргет,
     * которого нет у зависимости (`iosX64` в korm отсутствует), KMP падает на
     * резолвинге «Unresolved platforms: [iosX64]» ещё до компиляции.
     * Расширять набор можно только вместе с публикацией korm под него.
     */
    jvm()
    linuxX64()
    linuxArm64()
    macosX64()
    macosArm64()
    iosArm64()
    iosSimulatorArm64()
    mingwX64()

    sourceSets {
        commonMain.dependencies {
            // api: LmdbEnv и KSerializer — в публичных подписях.
            api(project(":lmdb"))
            api(project(":lmdb-kdatabase"))
            // api: аннотации @TableName/@Id/@Index и EntityDescription приходят
            // из korm и видны потребителю.
            api("pw.binom.db:korm:0.1.0")
            api(libs.kotlinx.serialization.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.serialization.json)
        }
        val jvmTest by getting {
            dependencies { implementation(kotlin("test-junit")) }
        }
    }
}

tasks.withType<Test>().configureEach {
    testLogging {
        showStandardStreams = true
        events("started", "passed", "failed")
    }
}
