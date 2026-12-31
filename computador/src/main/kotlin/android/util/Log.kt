package android.util

/** `android.util.Log` do computador: só o que o motor usa. O app nunca põe dado de cliente nestas mensagens. */
object Log {
    @JvmStatic
    fun w(tag: String, msg: String): Int {
        System.err.println("W/$tag: $msg")
        return 0
    }
}
