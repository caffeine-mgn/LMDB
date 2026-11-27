plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.dokka)
    alias(libs.plugins.vanniktech.maven.publish)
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
     * которого нет у зависимости (`iosX64`, `tvos*`, `watchos*` в korm
     * отсутствуют), KMP падает на резолвинге «Unresolved platforms».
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

        // Apple-таргеты: `actual` для ormTestTempDir/ormTestDeleteDir.
        // Без этого compileTestKotlinMacosArm64 падает на «expect declaration
        // has no actual declaration» — см. lmdb-kdatabase/build.gradle.kts.
        val appleTest by creating {
            dependsOn(commonTest.get())
            kotlin.srcDir("src/appleTest/kotlin")
        }
        for (apple in listOf(
            "macosX64Test", "macosArm64Test",
            "iosArm64Test", "iosSimulatorArm64Test",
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

    coordinates(group.toString(), "lmdb-korm", version.toString())

    pom {
        name.set("lmdb-korm")
        description.set("LMDB ORM over pw.binom.db:korm metadata")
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
