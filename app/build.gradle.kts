import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.util.HexFormat

plugins {
    id("com.android.application")
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val communityUrl = providers.gradleProperty("CPI_COMMUNITY_URL")
    .orElse(providers.environmentVariable("CPI_COMMUNITY_URL")).getOrElse("").trim()
val communityKey = providers.gradleProperty("CPI_COMMUNITY_KEY")
    .orElse(providers.environmentVariable("CPI_COMMUNITY_KEY")).getOrElse("").trim()
require(communityUrl.isEmpty() == communityKey.isEmpty()) {
    "Configure both CPI_COMMUNITY_URL and CPI_COMMUNITY_KEY."
}
if (communityUrl.isNotEmpty()) {
    val origin = URI(communityUrl)
    require(origin.scheme == "https" && origin.host != null && origin.userInfo == null &&
        origin.path in listOf("", "/") && origin.query == null && origin.fragment == null &&
        communityUrl.matches(Regex("https://[A-Za-z0-9.:-]+/?"))) {
        "CPI_COMMUNITY_URL must be an HTTPS origin."
    }
    require(communityKey.matches(Regex("sb_publishable_[A-Za-z0-9_-]+"))) {
        "CPI_COMMUNITY_KEY must be a Supabase publishable key."
    }
}

// The local path file contains only a path to the established OFlow keystore.
val configuredOFlowStore = providers.gradleProperty("OFLOW_SIGNING_STORE_FILE").orElse(
    providers.fileContents(rootProject.layout.projectDirectory.file("oflow-signing.path")).asText,
)
val oFlowStore = configuredOFlowStore.map { rootProject.file(it.trim()) }.getOrElse(file("debug.keystore"))
val oFlowStorePassword = "android"
val oFlowKeyAlias = "androiddebugkey"
val expectedOFlowCertificate = "b9eaafce8384fc75a005903b08d025f403ac582c7200d1f94cf45b4e7efadd21"
// The existing Actions workflow re-signs its CI artifact before publication.
val useCiPlaceholderSigning = providers.environmentVariable("GITHUB_ACTIONS").orNull == "true" &&
    !configuredOFlowStore.isPresent && !oFlowStore.isFile

android {
    namespace = "com.cosmod.launcherglass"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.kostubet.cpi"
        minSdk = 31
        targetSdk = 35
        versionCode = 526
        buildConfigField("String", "CPI_COMMUNITY_URL", "\"$communityUrl\"")
        buildConfigField("String", "CPI_COMMUNITY_KEY", "\"$communityKey\"")
        versionName = "0.3.13"
    }

    signingConfigs {
        create("release") {
            storeFile = oFlowStore
            storePassword = oFlowStorePassword
            keyAlias = oFlowKeyAlias
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (useCiPlaceholderSigning) "debug" else "release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (oFlowStore.isFile) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    androidResources {
        noCompress += listOf("ogg", "mp4")
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

if (!useCiPlaceholderSigning) {
    tasks.matching { it.name == "validateSigningRelease" }.configureEach {
        doFirst {
            check(oFlowStore.isFile) {
                "OFlow signing keystore missing. Set the path in oflow-signing.path or OFLOW_SIGNING_STORE_FILE."
            }
            val keyStore = KeyStore.getInstance(oFlowStore, oFlowStorePassword.toCharArray())
            val certificate = checkNotNull(keyStore.getCertificate(oFlowKeyAlias)) {
                "The configured keystore does not contain the OFlow signing alias."
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            check(HexFormat.of().formatHex(digest) == expectedOFlowCertificate) {
                "The configured keystore does not match the OFlow signing certificate."
            }
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation("androidx.activity:activity:1.13.0")
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.core)
    implementation(libs.androidx.lifecycle.runtime.base)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.base)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.savedstate)
    implementation(libs.coui.navigation.event)
    implementation(libs.coui.ui)
    implementation(libs.coui.preference)
    implementation(libs.coui.icons)
    implementation(libs.coui.blur)
    implementation(libs.coui.nav)
    implementation(libs.kotlinx.serialization.json)
    compileOnly("de.robv.android.xposed:api:82")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
    constraints {
        implementation("androidx.customview:customview:1.1.0")
        implementation("androidx.drawerlayout:drawerlayout:1.1.1")
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

val featureSearchOutput=layout.buildDirectory.dir("generated/featureSearch/java")
abstract class GenerateFeatureSearch:DefaultTask(){
    @get:OutputDirectory abstract val outputDirectory:DirectoryProperty
}
val generateFeatureSearch by tasks.registering(GenerateFeatureSearch::class) {
    outputDirectory.set(featureSearchOutput)
    val sources=fileTree("src/main/java/com/cosmod/launcherglass/ui"){include("**/*.kt")}
    inputs.files(sources);outputs.dir(featureSearchOutput)
    doLast {
        val source=file("src/main/java/com/cosmod/launcherglass/ui/LegacyMainActivity.kt").readText()
        val definitions=Regex("(?m)^    private fun (\\w+)\\s*\\(").findAll(source).toList()
        val bodies=definitions.mapIndexed {i,m->m.groupValues[1] to source.substring(m.range.first,definitions.getOrNull(i+1)?.range?.first ?: source.length)}.toMap()
        val featureRouting=bodies.getValue("buildFeaturePage").substringAfter("when(section){")
        val roots=Regex("(?m)^\\s*Screen\\.(\\w+)\\s*->\\s*(\\w+)\\(body(?:,\\s*\\w+)*\\)")
            .findAll(featureRouting).associate {it.groupValues[1] to it.groupValues[2]}
        val labels=Regex("(?<!android\\.)R\\.string\\.(\\w+)")
        val blocked=setOf("showPage","openScreen","openTab","backToCatalog","refreshCatalogStyle","save",
            "refreshControls","updateStatus","updateGlassPreview","informationRow")
        val auxiliary=sources.files.filter {it.name!="LegacyMainActivity.kt" && it.name!="MainActivity.kt" && it.name!="FeatureSearch.kt"}.associate {it.nameWithoutExtension to it.readText()}
        val index=roots.mapValues {(_,root)->
            val result=sortedSetOf<String>();val seen=hashSetOf<String>()
            fun visit(name:String,depth:Int){
                if(depth>6 || name in blocked || !seen.add(name))return
                val body=bodies[name] ?: return
                labels.findAll(body).forEach {result.add(it.groupValues[1])}
                for((type,text) in auxiliary)if(Regex("\\b"+Regex.escape(type)+"\\b").containsMatchIn(body))labels.findAll(text).forEach {result.add(it.groupValues[1])}
                Regex("\\b(\\w+)\\s*\\(").findAll(body).forEach {visit(it.groupValues[1],depth+1)}
            }
            visit(root,0)
            result.filterNot {it.endsWith("_hint") || it.endsWith("_description") || it.endsWith("_keywords")}
        }
        val target=featureSearchOutput.get().file("com/cosmod/launcherglass/ui/GeneratedFeatureSearch.kt").asFile
        target.parentFile.mkdirs()
        target.writeText(buildString {
            appendLine("package com.cosmod.launcherglass.ui\nimport com.cosmod.launcherglass.R")
            appendLine("internal object GeneratedFeatureSearch { fun labels(section:String):IntArray=when(section){")
            index.toSortedMap().forEach {(section,ids)->appendLine("\"$section\"->intArrayOf("+ids.joinToString(","){"R.string.$it"}+")")}
            appendLine("else->intArrayOf()\n} }")
        })
    }
}
androidComponents.onVariants {variant->variant.sources.java?.addGeneratedSourceDirectory(generateFeatureSearch,GenerateFeatureSearch::outputDirectory)}
tasks.matching {it.name.startsWith("compile") && it.name.endsWith("Kotlin")}.configureEach {dependsOn(generateFeatureSearch)}
