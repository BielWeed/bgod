// Programa de mentira do teste: segura a trava da pasta de dados, como o robô aberto em outro processo, até fecharem a entrada.
object SeguraAPasta {
    @JvmStatic
    fun main(args: Array<String>) {
        java.io.RandomAccessFile(args[0], "rw").use { arquivo ->
            arquivo.channel.lock().use {
                println("segurando")
                System.`in`.read()
            }
        }
    }
}
