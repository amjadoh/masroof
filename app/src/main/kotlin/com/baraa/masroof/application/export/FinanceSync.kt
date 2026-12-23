package com.baraa.masroof.application.export

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.baraa.masroof.MasroofApplication
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Optional, off by default: hands the structured records to one receiver app on the same phone.
 * - A receiver is an app whose ContentProvider declares [ACTION]. The user picks one and sees its name and certificate
 *   fingerprint; that package, authority and certificate SHA-256 are pinned (no address, key or name in this code).
 * - Before every send the provider must still belong to the pinned package with the pinned certificate.
 * - Daily, after new SMS processing, and from the «send now» button. One-way: nothing the receiver answers changes data here.
 */
object FinanceSync {
    const val ACTION = "com.baraa.masroof.action.FINANCE_RECEIVER"
    private const val DAILY = "masroof:finance-sync-daily"
    private const val NOW = "masroof:finance-sync-now"
    private const val RECENT_DAYS = 45L

    data class Receiver(val packageName: String, val authority: String, val label: String, val certSha256: String) {
        val shortFingerprint: String get() = certSha256.take(8).chunked(4).joinToString(" ").uppercase()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("finance-sync", Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("enabled", false) && pinned(ctx) != null
    fun lastResult(ctx: Context): String? = prefs(ctx).getString("last", null)

    fun pinned(ctx: Context): Receiver? {
        val p = prefs(ctx)
        val pkg = p.getString("pkg", null) ?: return null
        return Receiver(pkg, p.getString("authority", null) ?: return null, p.getString("label", null) ?: pkg, p.getString("cert", null) ?: return null)
    }

    fun pin(ctx: Context, receiver: Receiver?) {
        val e = prefs(ctx).edit()
        if (receiver == null) e.remove("pkg").remove("authority").remove("label").remove("cert").putBoolean("enabled", false)
        else e.putString("pkg", receiver.packageName).putString("authority", receiver.authority).putString("label", receiver.label).putString("cert", receiver.certSha256)
        e.apply()
        schedule(ctx)
    }

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("enabled", on).apply()
        schedule(ctx)
        if (on) enqueue(ctx, 0, recent = false)
    }

    /** Apps on this phone that declare the receiver action (excluding this app), each with its current certificate. */
    fun receivers(ctx: Context): List<Receiver> {
        val pm = ctx.packageManager
        return pm.queryIntentContentProviders(Intent(ACTION), 0).mapNotNull { info ->
            val p = info.providerInfo ?: return@mapNotNull null
            if (p.packageName == ctx.packageName || !p.exported) return@mapNotNull null
            val cert = certSha256(ctx, p.packageName) ?: return@mapNotNull null
            val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p.packageName, 0)).toString() }.getOrDefault(p.packageName)
            Receiver(p.packageName, p.authority.split(';').first(), label, cert)
        }
    }

    fun certSha256(ctx: Context, pkg: String): String? = runCatching {
        val pm = ctx.packageManager
        val certs = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo ?: return null
            if (info.hasMultipleSigners()) return null
            info.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        }
        val cert = certs?.lastOrNull() ?: return null
        MessageDigest.getInstance("SHA-256").digest(cert.toByteArray()).joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /** The pinned receiver is still the same package with the same certificate. */
    fun trusted(ctx: Context, r: Receiver): Boolean {
        val pm = ctx.packageManager
        val owner = runCatching { pm.resolveContentProvider(r.authority, 0)?.packageName }.getOrNull()
        if (owner != r.packageName) return false
        if (Build.VERSION.SDK_INT >= 28) {
            val pin = r.certSha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            return runCatching { pm.hasSigningCertificate(r.packageName, pin, PackageManager.CERT_INPUT_SHA256) }.getOrDefault(false)
        }
        return certSha256(ctx, r.packageName) == r.certSha256
    }

    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx.applicationContext)
        if (!enabled(ctx)) { wm.cancelUniqueWork(DAILY); wm.cancelUniqueWork(NOW); return }
        wm.enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<FinanceSyncWorker>(24, TimeUnit.HOURS).build())
    }

    /** After SMS processing: a short delay so a burst of messages goes as one send of the recent records. */
    fun onNewRecord(ctx: Context) { if (enabled(ctx)) enqueue(ctx, 30, recent = true) }

    /** A statement may add, correct or take off movements of any month, so everything is sent again, with what is gone taken back. */
    fun onStatement(ctx: Context) { if (enabled(ctx)) enqueue(ctx, 5, recent = false) }

    private fun sentRows(ctx: Context) = SentRows(java.io.File(ctx.filesDir, "finance-sync/sent.json"))

    private fun enqueue(ctx: Context, delaySeconds: Long, recent: Boolean) {
        WorkManager.getInstance(ctx.applicationContext).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<FinanceSyncWorker>().setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setInputData(androidx.work.workDataOf("recent" to recent))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build())
    }

    /** What [work] gives, or null when it failed: a failure is not «there are none». */
    internal suspend fun workedOut(work: suspend () -> FinanceExport.Extras): FinanceExport.Extras? = try {
        work()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** One send. [recent] = only the last [RECENT_DAYS] days of transactions (the lists are always complete). */
    suspend fun sendNow(ctx: Context, recent: Boolean = false): Result<Int> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val result = runCatching {
            val r = pinned(ctx) ?: error("no receiver")
            check(trusted(ctx, r)) { "receiver changed" }
            val container = (ctx.applicationContext as MasroofApplication).container
            check(container.awaitStartupMaintenance() == StartupMaintenanceOutcome.READY) { "not ready" }
            val db = container.database
            val now = Instant.now()
            // Card limits, what is due and when, loans and installments come from what the dashboard already works out.
            val extras = workedOut {
                val today = java.time.LocalDate.now(java.time.ZoneId.systemDefault())
                val overview = container.dashboardService.loadOverview(
                    com.baraa.masroof.domain.period.FinancialPeriodPolicy.periodContaining(today))
                FinanceExportExtras.from(overview) { bank, last4 ->
                    container.cardCompanionProfileRepository.get(
                        com.baraa.masroof.application.credit.CardCompanionWorkflow.cardKey(bank, last4)).limitHalalas
                }
            }
            val sent = sentRows(ctx).load()
            val remembered = sent.toMutableMap()
            val batches = container.databaseAccessGate.withAccess {
                val every = db.financialTransactionDao().listAll()
                // Without a memory of what was sent, only a whole send can start one.
                val since = now.minusSeconds(RECENT_DAYS * 86400).toEpochMilli()
                val txs = if (recent && sent.isNotEmpty()) every.filter { it.occurredAtEpochMillis in since..now.toEpochMilli() } else every
                val here = every.mapTo(hashSetOf()) { FinanceExport.uid(it.id) }
                val gone = sent.filterKeys { it !in here }
                txs.mapNotNull(FinanceExport::transaction).forEach { remembered[SentRows.uid(it)] = SentRows.remember(it) }
                remembered.keys.removeAll(gone.keys)
                val labels = buildMap {
                    db.cardRegistryDao().listAll().forEach { c -> c.displayName?.let { put("card:${c.bankId.replace(Regex("[^A-Za-z0-9_.-]"), "").take(20)}:${c.last4}", it) } }
                    db.accountRegistryDao().listAll().forEach { a -> val l4 = FinanceExport.last4(a.maskedNumber); if (l4 != null) a.displayName?.let { put("account:${a.bankId.replace(Regex("[^A-Za-z0-9_.-]"), "").take(20)}:$l4", it) } }
                }
                FinanceExport.batches(txs, db.parsedEventDao().listBalanceFacts(), db.commitmentDao().listAll(), now, labels, extras,
                    gone.mapNotNull { (uid, kept) -> SentRows.voided(uid, kept) }) to txs.size
            }
            batches.first.forEach { body ->
                val reply = ctx.contentResolver.call(Uri.parse("content://${r.authority}"), "push", null, Bundle().apply { putString("payload", body) })
                check(reply?.getBoolean("ok") == true) { "refused" }
            }
            // Remembered only once all of it arrived; otherwise the next send takes the same rows back again.
            sentRows(ctx).save(remembered)
            batches.second
        }
        prefs(ctx).edit().putString("last", result.fold({ "ok|${System.currentTimeMillis()}|$it" }, { "fail|${System.currentTimeMillis()}|${it.message ?: "error"}" })).apply()
        result
    }
}

class FinanceSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!FinanceSync.enabled(applicationContext)) return Result.success()
        val sent = FinanceSync.sendNow(applicationContext, recent = inputData.getBoolean("recent", false))
        return if (sent.isSuccess) Result.success() else if (runAttemptCount < 3) Result.retry() else Result.failure()
    }
}
