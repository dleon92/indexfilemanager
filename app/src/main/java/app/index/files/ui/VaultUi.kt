package app.index.files.ui

import android.widget.Toast
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.Protection
import app.index.files.data.Root
import app.index.files.security.PasswordRec
import app.index.files.security.Vault
import app.index.files.security.VaultEntry

/** Fluxos de autenticação e configuração das pastas protegidas (item C com os métodos do item D). */
class VaultUi(private val main: MainActivity) {

    private val auth get() = main.auth
    private val app get() = main.applicationContext

    /**
     * Acesso à lista: senha do app, senão o bloqueio do celular, senão a senha das pastas
     * protegidas (criada na primeira vez).
     */
    fun openGate(onOk: () -> Unit) {
        val done = {
            Vault.openGate()
            onOk()
        }
        when (Vault.gateMethod(main)) {
            Vault.METHOD_APP -> auth.confirmCurrent(done)
            Vault.METHOD_DEVICE -> auth.device { ok -> if (ok) done() }
            else -> {
                // Leitura do cofre (uma decifragem pequena no Keystore): aceitável na main.
                val gate = Vault.gatePassword(app)
                if (gate != null) auth.unlockWith(gate, done)
                else createGatePassword(main.getString(R.string.vault_gate_create), done)
            }
        }
    }

    /** Sem bloqueio do app nem do celular: uma senha só para abrir as pastas protegidas. */
    private fun createGatePassword(note: String, onDone: () -> Unit) {
        var rec: PasswordRec? = null
        auth.setupPassword(
            note = note,
            onDone = {
                rec?.let { r -> Bg.run({ Vault.setGatePassword(app, r) }) { onDone() } }
            },
            save = { pw, k -> rec = PasswordRec.create(pw, k) },
            setBiometric = { rec?.biometric = it },
        )
    }

    /**
     * Abre uma pasta da lista. Uma autenticação só: quem abriu a lista (digital, bloqueio do
     * celular ou senha do app) abre todas as pastas até rebloquear. Pastas antigas com método
     * próprio (senha própria da v0.8 até a v0.32) seguem a mesma regra.
     */
    fun openFolder(e: VaultEntry, onOk: () -> Unit) {
        if (!Vault.gateIsOpen()) {
            openGate { openFolder(e, onOk) }
            return
        }
        Vault.unlock(e.id)
        main.applySecureFlag()
        onOk()
    }

    /** Confirma a identidade para mexer no bloqueio (desbloquear): vale a mesma sessão da lista. */
    fun confirmFolder(e: VaultEntry, onOk: () -> Unit) {
        if (Vault.gateIsOpen()) onOk() else openGate(onOk)
    }

    /**
     * Bloquear uma pasta (raiz: [ids] com um elemento) num toque: some do Index na hora e passa a
     * abrir com a autenticação da lista. Sem bloqueio no celular nem no app, a primeira vez pede
     * para criar a senha da lista.
     */
    fun protect(r: Root, ids: List<String>, names: List<String>, onDone: () -> Unit) {
        ensureGate { doProtect(r, ids, names, Vault.METHOD_APP, null, onDone) }
    }

    private fun ensureGate(then: () -> Unit) {
        if (Vault.gateMethod(main) != Vault.METHOD_OWN) {
            then()
            return
        }
        Bg.run({ Vault.gatePassword(app) }) { r ->
            if (r.getOrNull() != null) then() else createGatePassword(main.getString(R.string.vault_gate_first), then)
        }
    }

    private fun doProtect(r: Root, ids: List<String>, names: List<String>, method: Int, rec: PasswordRec?, onDone: () -> Unit) {
        Bg.quiet({ Protection.protect(app, r, ids, names, method, rec) }) { res ->
            res.onSuccess {
                Toast.makeText(app, R.string.vault_protected_done, Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(app, R.string.vault_protect_failed, Toast.LENGTH_LONG).show()
            }
            onDone()
        }
    }
}
