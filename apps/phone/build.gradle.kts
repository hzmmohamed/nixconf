// Built through `nix run .#phone-app -- build|test` (modules/packages/phone-app.nix),
// which provides Gradle, JDK 17, the Android SDK and the sherpa-onnx AAR.
// Two apps and what they share: :app is Pollen (the dictation keyboard and phone hub,
// nixconf.phone), :grove is Grove (the voice diary, nixconf.grove), :core is the library both
// use (microphone capture, the theme, the Grove-field contract Pollen's keyboard honours).
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
