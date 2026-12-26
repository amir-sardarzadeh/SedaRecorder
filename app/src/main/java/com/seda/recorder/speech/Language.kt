package com.seda.recorder.speech

import androidx.annotation.StringRes
import com.seda.recorder.R

/** [description] is what online models are told about the recording. */
enum class Language(@StringRes val label: Int, val description: String?, val model: SpeechModel) {
    PERSIAN(R.string.persian, "Persian (Farsi)", SpeechModel.PERSIAN),
    KURDISH(R.string.kurdish, "Central Kurdish (Sorani)", SpeechModel.WORLD),
    ARABIC(R.string.arabic, "Arabic", SpeechModel.WORLD),
    ENGLISH(R.string.english, "English", SpeechModel.WORLD),
    OTHER(R.string.other_language, null, SpeechModel.WORLD),
}

/** Who turns speech into text. The first one works without internet, and nothing leaves the phone. */
enum class Engine(@StringRes val label: Int) { PHONE(R.string.engine_phone), OPENAI(R.string.engine_openai), GOOGLE(R.string.engine_google) }

enum class OnlineService(val label: String) { OPENAI("OpenAI"), GOOGLE("Google") }

enum class SpeechError(@StringRes val text: Int) {
    NO_MODEL(R.string.error_no_model),
    NO_KEY(R.string.error_no_key),
    KEY_REJECTED(R.string.error_key_rejected),
    NO_CREDIT(R.string.error_no_credit),
    CONNECTION(R.string.error_connection),
    SERVICE(R.string.error_service),
    INCOMPLETE_ANSWER(R.string.error_incomplete),
    NO_SPEECH(R.string.error_no_speech),
    DAMAGED_DOWNLOAD(R.string.error_damaged),
    NO_SPACE(R.string.error_no_space),
    UNREADABLE(R.string.error_unreadable),
    UNKNOWN(R.string.error_unknown),
}

/** [detail] fills the gap in the error's text, usually the name of the service. */
open class SpeechException(val error: SpeechError, cause: Throwable? = null, val detail: String? = null) :
    Exception(listOfNotNull(error.name, detail).joinToString(": "), cause)
