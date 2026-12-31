// Mesmo pacote e nome do Android, só com os membros que as telas usam (relógio que não volta quando mudam a hora).
package android.os

object SystemClock {
    fun uptimeMillis(): Long = System.nanoTime() / 1_000_000
    fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000
}
