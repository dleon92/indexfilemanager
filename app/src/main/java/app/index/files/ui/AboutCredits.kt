package app.index.files.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import app.index.files.R

/** Créditos do "Sobre" (todos os apps): nome, desenvolvedor, versão e "Entrar em contato". */
object AboutCredits {

    fun version(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()

    /** Tocar nos créditos: menu "Entrar em contato", que abre um e-mail novo no app padrão. */
    fun contactMenu(anchor: View) {
        val ctx = anchor.context
        val menu = PopupMenu(ctx, anchor)
        menu.menu.add(R.string.about_contact)
        menu.setOnMenuItemClickListener {
            val mail = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
                .putExtra(Intent.EXTRA_EMAIL, arrayOf(ctx.getString(R.string.about_contact_email)))
                .putExtra(Intent.EXTRA_SUBJECT, ctx.getString(R.string.about_contact_subject, version(ctx)))
            try {
                ctx.startActivity(mail)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(ctx, R.string.about_no_email_app, Toast.LENGTH_SHORT).show()
            }
            true
        }
        menu.show()
    }

    /** Bloco "Sobre" montado em código (páginas sem o layout das configurações). */
    fun section(ctx: Context): View {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
        }
        box.addView(TextView(ctx).apply {
            setText(R.string.section_about)
            setTextAppearance(R.style.TextAppearance_Index_Secondary)
            textSize = 13f
            paint.isFakeBoldText = true
        })
        val credits = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            val tv = android.util.TypedValue()
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            setOnClickListener { contactMenu(it) }
        }
        credits.addView(TextView(ctx).apply {
            setText(R.string.about_app_name)
            setTextAppearance(R.style.TextAppearance_Index_Body)
            paint.isFakeBoldText = true
        })
        credits.addView(TextView(ctx).apply {
            setText(R.string.about_developer)
            setTextAppearance(R.style.TextAppearance_Index_Body)
        })
        credits.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.about_version, version(ctx))
            setTextAppearance(R.style.TextAppearance_Index_Body)
        })
        box.addView(credits, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return box
    }
}
