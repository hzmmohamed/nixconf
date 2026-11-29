package nixconf.core

/**
 * The contract between Grove's typed-entry field and Pollen's keyboard, two apps: Pollen
 * refuses dictation in a field that is in one of [PACKAGES], is incognito
 * (IME_FLAG_NO_PERSONALIZED_LEARNING) and carries [NO_DICTATION] in its privateImeOptions
 * (Pollen's ime/Fields.kt). A dictation writes its audio as a plaintext WAV draft and sends
 * it to a server: never acceptable for a diary entry. Kept here so both sides use the same
 * strings; Grove's tests check its own application id is listed.
 */
object DiaryField {
    /** Grove's application ids: the release/debug one and the CI alpha ("Grove α"). */
    val PACKAGES: Set<String> = setOf("nixconf.grove", "nixconf.grove.alpha")

    /** Set as the field's privateImeOptions. */
    const val NO_DICTATION = "nixconf.grove.noDictation"
}
