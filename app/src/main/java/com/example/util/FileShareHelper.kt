package com.example.util

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.example.R
import com.example.model.ConvertedFileItem

/**
 * Reliable Android file sharing helper using FileProvider content URIs + ClipData +
 * explicit URI read grants so converted files arrive intact as actual file attachments
 * in WhatsApp chats, WhatsApp Business, Gmail, Outlook, and any email/share client.
 */
object FileShareHelper {

    private val WHATSAPP_PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")

    data class ShareOutcome(
        val launched: Boolean,
        val infoMessage: String? = null
    )

    /**
     * Shares the exact converted file directly into a WhatsApp (or WhatsApp Business) chat.
     * Falls back gracefully to the system share sheet if WhatsApp is not installed.
     */
    fun shareToWhatsApp(
        context: Context,
        fileUri: Uri,
        item: ConvertedFileItem
    ): ShareOutcome {
        val pm = context.packageManager

        // Prefer WhatsApp Personal, then WhatsApp Business
        val installedWhatsApp = WHATSAPP_PACKAGES.firstOrNull { pkg ->
            val probe = Intent(Intent.ACTION_SEND).apply {
                type = item.mimeType
                setPackage(pkg)
            }
            resolveActivities(pm, probe).isNotEmpty()
        }

        if (installedWhatsApp != null) {
            val waIntent = buildFileSendIntent(context, fileUri, item, includeEmailMeta = false).apply {
                setPackage(installedWhatsApp)
            }
            grantReadPermission(context, installedWhatsApp, fileUri)
            return runCatching {
                context.startActivity(waIntent)
                ShareOutcome(launched = true)
            }.getOrElse {
                shareViaChooser(context, fileUri, item, context.getString(R.string.share_whatsapp_fallback))
            }
        }

        // Fallback to standard share sheet with informative notice if WhatsApp isn't installed
        return shareViaChooser(
            context = context,
            fileUri = fileUri,
            item = item,
            notice = context.getString(R.string.share_whatsapp_not_installed)
        )
    }

    /**
     * Opens an installed email client (Gmail, Outlook, Mail, etc.) with the exact converted
     * file attached via EXTRA_STREAM + ClipData + FLAG_GRANT_READ_URI_PERMISSION.
     */
    fun shareByEmail(
        context: Context,
        fileUri: Uri,
        item: ConvertedFileItem
    ): ShareOutcome {
        val pm = context.packageManager

        // Discover genuine email apps via mailto: query
        val mailtoProbe = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
        val emailPackages = resolveActivities(pm, mailtoProbe)
            .map { it.activityInfo.packageName }
            .distinct()

        // Build targeted ACTION_SEND intents for each email app that supports attachments
        val targetedEmailIntents = mutableListOf<Intent>()
        for (pkg in emailPackages) {
            val candidate = buildFileSendIntent(context, fileUri, item, includeEmailMeta = true).apply {
                setPackage(pkg)
            }
            if (resolveActivities(pm, candidate).isNotEmpty()) {
                grantReadPermission(context, pkg, fileUri)
                targetedEmailIntents.add(candidate)
            }
        }

        if (targetedEmailIntents.size == 1) {
            return runCatching {
                context.startActivity(targetedEmailIntents.first())
                ShareOutcome(launched = true)
            }.getOrElse {
                shareViaChooser(context, fileUri, item, context.getString(R.string.share_email_fallback))
            }
        }

        if (targetedEmailIntents.size > 1) {
            val primary = targetedEmailIntents.first()
            val extras = targetedEmailIntents.drop(1).toTypedArray()
            val chooser = Intent.createChooser(
                primary,
                context.getString(R.string.share_email_chooser_title)
            ).apply {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, extras)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return runCatching {
                context.startActivity(chooser)
                ShareOutcome(launched = true)
            }.getOrElse {
                shareViaChooser(context, fileUri, item, context.getString(R.string.share_email_fallback))
            }
        }

        // Fallback if no mailto handler is registered (e.g. minimal emulator)
        val genericEmailIntent = buildFileSendIntent(context, fileUri, item, includeEmailMeta = true)
        val chooser = Intent.createChooser(
            genericEmailIntent,
            context.getString(R.string.share_email_chooser_title)
        )
        return runCatching {
            context.startActivity(chooser)
            ShareOutcome(launched = true, infoMessage = context.getString(R.string.share_email_no_client_hint))
        }.getOrElse {
            ShareOutcome(launched = false, infoMessage = context.getString(R.string.share_error_generic))
        }
    }

    /**
     * Opens the standard Android share sheet with the exact file attached.
     */
    fun shareViaChooser(
        context: Context,
        fileUri: Uri,
        item: ConvertedFileItem,
        notice: String? = null
    ): ShareOutcome {
        val sendIntent = buildFileSendIntent(context, fileUri, item, includeEmailMeta = false)
        val chooser = Intent.createChooser(sendIntent, item.displayName)
        return runCatching {
            context.startActivity(chooser)
            ShareOutcome(launched = true, infoMessage = notice)
        }.getOrElse {
            ShareOutcome(launched = false, infoMessage = context.getString(R.string.share_error_generic))
        }
    }

    private fun buildFileSendIntent(
        context: Context,
        fileUri: Uri,
        item: ConvertedFileItem,
        includeEmailMeta: Boolean
    ): Intent {
        return Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType
            putExtra(Intent.EXTRA_STREAM, fileUri)
            clipData = ClipData.newUri(context.contentResolver, item.displayName, fileUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (includeEmailMeta) {
                putExtra(Intent.EXTRA_SUBJECT, item.displayName)
                putExtra(
                    Intent.EXTRA_TEXT,
                    context.getString(R.string.share_email_body_template, item.displayName)
                )
            }
        }
    }

    private fun grantReadPermission(context: Context, packageName: String, uri: Uri) {
        runCatching {
            context.grantUriPermission(packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveActivities(pm: PackageManager, intent: Intent) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
}
