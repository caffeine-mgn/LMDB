plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.dokka)
    alias(libs.plugins.vanniktech.maven.publish)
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
    /*
     * Набор таргетов повторяет `:lmdb`: если адаптер объявлен под таргет,
     * которого нет у клиента, KMP падает на резолвинге «Unresolved platforms»
     * ещё до компиляции. Расширять — только вместе с клиентом.
     */
    jvm()
    linuxX64()
    linuxArm64()
    macosX64()
    macosArm64()
    iosArm64()
    iosX64()
    iosSimulatorArm64()
    tvosArm64()
    tvosX64()
    tvosSimulatorArm64()
    watchosArm64()
    watchosArm32()
    watchosX64()
    watchosSimulatorArm64()
    mingwX64()
    androidNativeArm32()
    androidNativeArm64()
    androidNativeX86()
    androidNativeX64()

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
            implementation(libs.kotlinx.coroutines.test)
        }
        val jvmTest by getting {
            dependencies { implementation(kotlin("test-junit")) }
        }

        /*
         * Apple-таргеты: общие тесты ссылаются на `testTempDir`, и без
         * `actual` для Apple модуль не компилируется на macOS —
         * `compileTestKotlinMacosArm64` падал на «expect declaration has no
         * actual declaration». На Linux не видно: там `actual` лежит в
         * `linuxX64Test`, а source set'ы таргетов друг друга не видят.
         *
         * Создаём source set и подвешиваем к commonTest, иначе его файлы
         * просто не попадут в компиляцию.
         */
        val appleTest by creating {
            dependsOn(commonTest.get())
            kotlin.srcDir("src/appleTest/kotlin")
        }
        /*
         * Подвешиваем appleTest к тестовым source set'ам Apple-таргетов.
         *
         * `named(...).configure`, а не `matching { }`: у SourceSetContainer нет
         * метода matching, и `matching { it.name == ... }` даёт
         * «Unresolved reference 'it'» на этапе компиляции скрипта (проверено
         * на маке). runCatching — потому что не у всех объявленных таргетов
         * есть тестовый source set.
         */
        for (apple in listOf(
            "macosX64Test", "macosArm64Test",
            "iosArm64Test", "iosX64Test", "iosSimulatorArm64Test",
            "tvosArm64Test", "tvosX64Test", "tvosSimulatorArm64Test",
            "watchosArm32Test", "watchosArm64Test", "watchosX64Test",
            "watchosSimulatorArm64Test",
        )) {
            runCatching { named(apple).configure { dependsOn(appleTest) } }
        }
    }
}


tasks.withType<Test>().configureEach {
    testLogging {
        showStandardStreams = true
        events("started", "passed", "failed")
    }
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    if (findProperty("skipSigning") != "true") signAllPublications()

    coordinates(group.toString(), "lmdb-kdatabase", version.toString())

    pom {
        name.set("lmdb-kdatabase")
        description.set("LMDB row storage and indexes for pw.binom.db:kdatabase")
        url.set("https://github.com/caffeine-mgn/LMDB")
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("http://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("subochev")
                name.set("Anton Subochev")
                email.set("caffeine.mgn@gmail.com")
            }
        }
        scm {
            connection.set("https://github.com/caffeine-mgn/LMDB.git")
            url.set("https://github.com/caffeine-mgn/LMDB")
        }
    }
}

pluginManager.withPlugin("signing") {
    if (findProperty("signingUseGpg") == "true") {
        extensions.configure<org.gradle.plugins.signing.SigningExtension>("signing") {
            useGpgCmd()
        }
    }
}
