plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

/*
 * Слой адаптации LMDB к контрактам kdatabase.
 *
 * Модуль намеренно не тянет SQL: `Connection` из kdatabase — SQL-контракт, и
 * всё, что можно выразить без SQL, живёт в `LmdbTableStore`. `LmdbConnection`
 * существует для совместимости с пулом и громко отказывает на `prepare(sql)`.
 */

group = "pw.binom.db"

kotlin {
    jvm()
    linuxX64()
    linuxArm64()
    macosX64()
    macosArm64()
    iosX64()
    iosArm64()
    iosSimulatorArm64()
    mingwX64()

    sourceSets {
        commonMain.dependencies {
            // api: LmdbEnv/LmdbTxn появляются в публичных подписях модуля,
            // потребитель должен их видеть без отдельного объявления.
            api(project(":lmdb"))
            // api: Connection/ResultSet/SqlValue из kdatabase — часть публичного
            // контракта LmdbConnection.
            api("pw.binom.db:kdatabase:0.1.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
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
