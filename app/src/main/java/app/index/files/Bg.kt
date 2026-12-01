package app.index.files

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * Execução em segundo plano sem bibliotecas: um pool pequeno + Handler da main.
 * Quem chama descarta resultados obsoletos (ver contador "gen" nos fragments).
 */
object Bg {
    private val pool = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "index-bg").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
    val main = Handler(Looper.getMainLooper())

    /**
     * [task] fora da main; [done] na main com o resultado. Falha que [done] não trata vira aviso
     * explicado ao usuário ([CrashGuard]); quem mostra o próprio erro usa [quiet].
     */
    fun <T> run(task: () -> T, done: (Result<T>) -> Unit) = exec(task, report = true, done)

    /** Como [run], sem avisar da falha: quem chama trata (ou a falha não importa ao usuário). */
    fun <T> quiet(task: () -> T, done: (Result<T>) -> Unit) = exec(task, report = false, done)

    private fun <T> exec(task: () -> T, report: Boolean, done: (Result<T>) -> Unit) {
        pool.execute {
            val r = try {
                Result.success(task())
            } catch (e: Throwable) {
                // Inclusive OutOfMemoryError: a thread do pool não morre.
                Result.failure(e)
            }
            main.post {
                try {
                    done(r)
                } finally {
                    if (report) r.exceptionOrNull()?.let { CrashGuard.report(it) }
                }
            }
        }
    }
}
