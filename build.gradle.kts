allprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            when (requested.group to requested.name) {
                "io.netty" to "netty-handler",
                "io.netty" to "netty-codec-http2",
                "io.netty" to "netty-codec-http",
                "io.netty" to "netty-common",
                "io.netty" to "netty-buffer",
                "io.netty" to "netty-transport",
                -> useVersion("4.1.137.Final")
                "org.apache.commons" to "commons-lang3" -> useVersion("3.18.0")
                // Guava: CVE-2026-102554 / SNYK-JAVA-COMGOOGLEGUAVA-20825054
                // (Deserialisierungs-DoS in CompactHashMap/CompactHashSet/
                // MapMakerInternalMap, High; fix in 33.7.2). Trifft auch den
                // App-Runtime-Classpath — androidx.media3:media3-common:1.11.1
                // zieht guava:33.3.1-android ins APK; Pin hebt auf 33.7.2-jre.
                "com.google.guava" to "guava" -> useVersion("33.7.2-jre")
                "org.bouncycastle" to "bcprov-jdk18on",
                "org.bouncycastle" to "bcpkix-jdk18on",
                "org.bouncycastle" to "bcutil-jdk18on",
                -> useVersion("1.86")
                // Kotlin-Metadaten: Kotlin 2.5.0 erzeugt Metadata 2.5.0, aber
                // Hilt 2.61 (Latest) zieht fuer seinen Annotation-Processor
                // kotlin-metadata-jvm 2.3.21 (max. unterstuetzte Metadata
                // 2.4.0) — :app:hiltJavaCompileStandardDebug bricht sonst mit
                // "Provided Metadata instance has version 2.5.0" ab. Der Pin
                // auf 2.5.0 haelt Hilt mit Kotlin 2.5 kompatibel; er faellt,
                // sobald Hilt selbst kotlin-metadata-jvm >= 2.5.0 mitbringt.
                "org.jetbrains.kotlin" to "kotlin-metadata-jvm" -> useVersion("2.5.0")
            }
        }
    }
}

// ── FastInfoset: Pin nur im Lint-Classpath ──────────────────────────────────
// CVE-2026-148633 / SNYK-JAVA-COMSUNXMLFASTINFOSET-24222389 (Memory Allocation
// with Excessive Size Value, High) in 1.2.16. Das Artefakt kommt ausschließlich
// über AGPs Lint-Tooling (`androidLintTool` → org.glassfish.jaxb:jaxb-runtime:
// 2.3.2) und liegt in keiner App-Runtime-Konfiguration. Deshalb steht der Pin
// hier gezielt auf dieser einen Konfiguration statt global in `allprojects`:
// andere Klassenpfade sollen nicht auf eine Major-Linie gehoben werden, die
// AGP nicht vorsieht. Beleg: `:app:dependencies --configuration androidLintTool`
// löst `1.2.16 -> 2.1.2` auf, `:app:lintStandardDebug` läuft damit durch
// („No issues found.", gleiches Ergebnis wie mit 1.2.16). Pin entfällt, sobald
// AGP selbst >= 2.1.2 zieht; benennt AGP die Konfiguration um, greift er nicht
// mehr, ohne den Build zu brechen.
//
// ── JAXB-Runtime: Pin nur im Lint-Classpath ────────────────────────────────
// CVE-2026-12603 / SNYK-JAVA-ORGGLASSFISHJAXB-24334069 (Uncontrolled Recursion
// in DOMScanner.visit, High) in 2.3.2. Das Artefakt kommt ausschliesslich über
// AGPs Lint-Tooling (`androidLintTool` → com.android.tools:repository:32.5.3
// → org.glassfish.jaxb:jaxb-runtime:2.3.2) und liegt in keiner App-Runtime-
// Konfiguration. Der Pin hebt gezielt nur `androidLintTool` auf 4.0.9
// (gleiches Muster wie FastInfoset): CVE-2026-12603 steckt in jaxb-runtime
// < 3.0.0-M2 und in jaxb-core < 4.0.8, 4.0.8+ ist die einzige Linie ohne
// diesen Befund. Der verbleibende XXE-Befund in jaxb-core 4.x
// (CVE-2026-92877, Snyk: Fix auf master, noch nicht veröffentlicht) steht
// als befristeter Ignore in `.snyk` und im Suppressions-Register.
// Beleg: `:app:dependencyInsight --configuration androidLintTool` und
// `:app:lintStandardDebug` laufen mit dieser Auflösung durch.
subprojects {
    configurations.configureEach {
        if (name == "androidLintTool") {
            resolutionStrategy.force("com.sun.xml.fastinfoset:FastInfoset:2.1.2")
            resolutionStrategy.force("org.glassfish.jaxb:jaxb-runtime:4.0.9")
        }
    }
}

// ── Buildscript-Classpath (root): BC- + FreeMarker-Sicherheits-Pin ──────────
// Der Root-Buildscript-Classpath (AGP/Kover/Lint-Tooling) wird von
// `allprojects { resolutionStrategy }` NICHT abgedeckt — dort resolviert
// bcprov-jdk18on unforced auf 1.80.2, und genau diese Nodes landen im
// GitHub-Dependency-Graph (Dependabot-Alerts #67/#68, critical/high).
// Der Pin hier deckt die Lücke. Beide Stufen müssen gemeinsam stehen:
// 1.85 (20.09.) schloss #67/#68, 1.86 (07.10.) die 4 Snyk-High-Findings,
// die in 1.85 selbst liegen (#280) — Lint-Gradle + Robolectric als
// transitive Quellen, kein App-Runtime-Pfad.
buildscript {
    configurations.classpath {
        resolutionStrategy.eachDependency {
            when (requested.group to requested.name) {
                "org.bouncycastle" to "bcprov-jdk18on",
                "org.bouncycastle" to "bcpkix-jdk18on",
                "org.bouncycastle" to "bcutil-jdk18on",
                -> useVersion("1.86")
                // FreeMarker 2.3.32 kommt transitiv via Kover 0.9.9 (Latest
                // auf Maven Central, Juli 2026): intellij-coverage-reporter
                // -> coverage-report -> freemarker. CVE-2026-84939 (critical,
                // Path Traversal im Template-Loading; Dependabot-Alert #69)
                // ist in 2.3.35 gefixt. Build-time only — landet nicht im
                // APK. Pin entfällt, sobald Kover freemarker >= 2.3.35
                // ausliefert.
                "org.freemarker" to "freemarker" -> useVersion("2.3.35")
                // Dieselbe Lücke, zwei weitere Alerts: Dependabot hat jdom2
                // (GHSA-2363-cqg2-863c, XXE, high) und jose4j
                // (GHSA-3677-xxcr-wjqv, DoS, high) als "dismissed" geführt,
                // obwohl Gradle weiterhin 2.0.6 bzw. 0.9.5 auflöste — beide
                // kommen über den AGP-9.5.1-Classpath (jetifier-processor
                // bzw. analytics-library). Build-time only wie oben, kein
                // App-Runtime-Pfad (im APK-Runtime-Classpath nicht vorhanden).
                "org.jdom" to "jdom2" -> useVersion("2.0.6.1")
                "org.bitbucket.b_c" to "jose4j" -> useVersion("0.9.6")
                // Guava: CVE-2026-102554 / SNYK-JAVA-COMGOOGLEGUAVA-20825054
                // (Deserialisierungs-DoS, High; fix in 33.7.2). AGP/Kover-
                // Tooling zieht guava (33.4.0/33.3.1/32.0.1/18.0-jre) auf den
                // Root-Buildscript-Classpath; `allprojects` deckt den nicht ab.
                "com.google.guava" to "guava" -> useVersion("33.7.2-jre")
            }
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.jetbrains.kotlin.jvm) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.roborazzi) apply false
    // Kover im Root anwenden: Wurzelmodul ist das Merging-Modul, das die
    // Coverage aller Android-Module sammelt (Dependencies unten).
    alias(libs.plugins.kover)
}

// ── Test-Coverage (Kover) ────────────────────────────────────────────────────
// Wurzelmodul als Merging-Modul: sammelt die Coverage aller Android-Module in
// EINEN JaCoCo-kompatiblen Report (test_most-Nachweis für das OpenSSF-CII-
// Best-Practices-Badge, siehe docs/cii-best-practices-badge.md). Tasks:
//   ./gradlew koverXmlReport  -> app/build/reports/kover/report.xml
//   ./gradlew koverHtmlReport -> app/build/reports/kover/html/index.html
dependencies {
    kover(project(":app"))
    kover(project(":core"))
    kover(project(":domain"))
    kover(project(":data"))
    kover(project(":feature-streaming"))
    kover(project(":feature-settings"))
    kover(project(":feature-chat"))
    kover(project(":feature-widgets"))
    kover(project(":feature-obs-control"))
}

kover {
    reports {
        total {
            // Aggregierter Report über alle Module: nur Produktionstypen
            // zählen, Testcode/Hilt-DI/Generic-Composables rausfiltern.
            filters {
                excludes {
                    annotatedBy(
                        "dagger.hilt.android.AndroidEntryPoint",
                        "dagger.hilt.android.lifecycle.HiltViewModel",
                        "javax.inject.Singleton",
                        "androidx.compose.ui.tooling.preview.Preview",
                    )
                    packages(
                        "hilt_aggregated_deps",
                        "*.di",
                        "dagger.hilt.*",
                    )
                }
            }
            xml { onCheck = false }
            html { onCheck = false }
        }
    }
}

// ── MockK-Agent-Attach-Härtung (JEP 451 / JDK 21+) ─────────────────────────
// MockK attached den Byte-Buddy-Agent dynamisch zur Laufzeit. Ohne
// allowAttachSelf läuft der Attach über einen Byte-Buddy-Helper-Prozess —
// unter CI-Last racet das mit der Instrumentierung und äußer sich als
// MockKException -> ClassCastException an der ersten every-Zeile einer
// Testklasse (CI-Vorfälle 20.09.2026: ObsControlViewModelTest, 2x).
//   allowAttachSelf: ByteBuddy attacht direkt in-process (keine
//     Helper-Prozess-Race, offizielle MockK-Härtung für JDK 9+).
//   EnableDynamicAgentLoading: JEP-451-Opt-in — dynamisches Agent-Loading
//     bleibt auch nach der JDK-Default-Umstellung legal, Warning entfällt.
// Nur für Test-JVMs; per jvmArgumentProviders angehängt, damit bestehende
// jvmArgs (Kover-Agent u. a.) nicht clobbered werden.
subprojects {
    tasks.withType<Test>().configureEach {
        jvmArgumentProviders.add(
            CommandLineArgumentProvider {
                listOf(
                    "-Djdk.attach.allowAttachSelf=true",
                    "-XX:+EnableDynamicAgentLoading",
                )
            },
        )
    }
}
