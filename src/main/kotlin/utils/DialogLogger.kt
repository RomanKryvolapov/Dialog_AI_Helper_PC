package utils

interface DialogLogger {

    fun startSession()

    fun logQuestion(text: String)

    fun logAnswer(text: String)

    /** A question the Context screen answered, or a fuller answer written there; to a file of its own. */
    fun logContext(text: String)

}
