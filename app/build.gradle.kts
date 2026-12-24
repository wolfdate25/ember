import java.util.Properties

plugins { id("com.android.application") }

val localProps = Properties().apply {
 val f = rootProject.file("local.properties")
 if (f.isFile) f.inputStream().use { load(it) }
}
fun signProp(propKey: String, envKey: String): String? =
 (System.getenv(envKey)?.takeIf { it.isNotBlank() }
  ?: localProps.getProperty(propKey)?.takeIf { it.isNotBlank() })

val signStorePath = signProp("ember.sign.store", "EMBER_SIGN_STORE")
val signAlias = signProp("ember.sign.alias", "EMBER_SIGN_ALIAS") ?: "ember-local"
val signPass = signProp("ember.sign.pass", "EMBER_SIGN_PASS")
 ?: signProp("ember.sign.passFile", "EMBER_SIGN_PASS_FILE")
  ?.let { file(it) }
  ?.takeIf { it.isFile }
  ?.readText()
  ?.trim()
val signStoreFile = signStorePath?.let { file(it) }?.takeIf { it.isFile }

android {
 namespace = "dev.mokomis.oppopilot"
 compileSdk = 36
 defaultConfig { applicationId = "dev.mokomis.oppopilot"; versionCode = 19; versionName = "1.4.3"; minSdk = 31; targetSdk = 36 }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 if (signStoreFile != null && !signPass.isNullOrEmpty()) {
  signingConfigs {
   create("persistent") {
    storeFile = signStoreFile
    storePassword = signPass
    keyAlias = signAlias
    keyPassword = signPass
    enableV1Signing = false
    enableV2Signing = true
    enableV3Signing = true
   }
  }
  buildTypes {
   getByName("debug") { signingConfig = signingConfigs.getByName("persistent") }
   getByName("release") { signingConfig = signingConfigs.getByName("persistent") }
  }
 }
}
dependencies { implementation(project(":core")); implementation(project(":features:audio")); implementation(project(":features:display")); implementation(project(":features:wifi")); implementation(project(":features:gpu")); implementation(project(":features:controller")) }
dependencies { implementation(project(":features:tools")) }
dependencies { implementation(project(":features:google")) }
dependencies { implementation(project(":features:updates")) }
dependencies { implementation(project(":features:stylus")) }
dependencies { implementation(project(":features:themestore")) }
