package com.baraa.masroof.presentation.navigation

sealed interface SettingsDestination {
    data object Hub : SettingsDestination

    data object MyAccounts : SettingsDestination

    data object MyCards : SettingsDestination

    data object MyLoans : SettingsDestination

    data object MyCommitments : SettingsDestination

    data class CommitmentDetail(
        val commitmentId: String,
    ) : SettingsDestination

    data object Banks : SettingsDestination

    data class BankHub(
        val bankId: String,
    ) : SettingsDestination

    data class BankAccounts(
        val bankId: String,
    ) : SettingsDestination

    data class BankCards(
        val bankId: String,
    ) : SettingsDestination

    data class BankLoans(
        val bankId: String,
    ) : SettingsDestination

    data object App : SettingsDestination

    data object Updates : SettingsDestination
    data object ExportBackup : SettingsDestination
    data object RestoreBackup : SettingsDestination
    data object DataTools : SettingsDestination
    data object DataBackup : SettingsDestination

    data object StatementReconciliation : SettingsDestination

    data class BankStatement(val bankId: String) : SettingsDestination
    data class BankEditor(val bankId: String? = null) : SettingsDestination
    data class SmsImport(val bankId: String? = null) : SettingsDestination

    data object About : SettingsDestination

    data object Logs : SettingsDestination

    /** [approvePatternId] opens that pattern's approval directly, instead of the bank's list of patterns. */
    data class MessagePatterns(val bankId: String? = null, val approvePatternId: String? = null) : SettingsDestination

    data object MessageLearning : SettingsDestination

    data object DesignCatalog : SettingsDestination

    data object PendingApprovals : SettingsDestination

    data object SendExpenses : SettingsDestination

    data object AutoDecisions : SettingsDestination
}

fun SettingsDestination.encode(): String =
    when (this) {
        SettingsDestination.Hub -> "hub"
        SettingsDestination.MyAccounts -> "my_accounts"
        SettingsDestination.MyCards -> "my_cards"
        SettingsDestination.MyLoans -> "my_loans"
        SettingsDestination.MyCommitments -> "my_commitments"
        is SettingsDestination.CommitmentDetail -> "commitment:${commitmentId}"
        SettingsDestination.Banks -> "banks"
        is SettingsDestination.BankHub -> "bank:$bankId"
        is SettingsDestination.BankAccounts -> "bank:$bankId:accounts"
        is SettingsDestination.BankCards -> "bank:$bankId:cards"
        is SettingsDestination.BankLoans -> "bank:$bankId:loans"
        SettingsDestination.App -> "app"
        SettingsDestination.Updates -> "updates"
        SettingsDestination.ExportBackup -> "export_backup"
        SettingsDestination.RestoreBackup -> "restore_backup"
        SettingsDestination.DataTools -> "data_tools"
        SettingsDestination.DataBackup -> "data_backup"
        SettingsDestination.StatementReconciliation -> "statement_reconciliation"
        is SettingsDestination.BankStatement -> "bank_statement:$bankId"
        is SettingsDestination.BankEditor -> "bank_editor:${bankId.orEmpty()}"
        is SettingsDestination.SmsImport -> "sms_import:${bankId.orEmpty()}"
        SettingsDestination.About -> "about"
        SettingsDestination.Logs -> "logs"
        is SettingsDestination.MessagePatterns -> "message_patterns:${bankId.orEmpty()}" + approvePatternId?.let { "\n$it" }.orEmpty()
        SettingsDestination.MessageLearning -> "message_learning"
        SettingsDestination.DesignCatalog -> "design_catalog"
        SettingsDestination.PendingApprovals -> "pending_approvals"
        SettingsDestination.SendExpenses -> "send_expenses"
        SettingsDestination.AutoDecisions -> "auto_decisions"
    }

fun decodeSettingsDestination(encoded: String): SettingsDestination {
    if (encoded == "hub") return SettingsDestination.Hub
    if (encoded == "my_accounts") return SettingsDestination.MyAccounts
    if (encoded == "my_cards") return SettingsDestination.MyCards
    if (encoded == "my_loans") return SettingsDestination.MyLoans
    if (encoded == "my_commitments") return SettingsDestination.MyCommitments
    if (encoded.startsWith("commitment:")) {
        return SettingsDestination.CommitmentDetail(
            commitmentId = encoded.removePrefix("commitment:"),
        )
    }
    if (encoded == "banks") return SettingsDestination.Banks
    if (encoded == "app") return SettingsDestination.App
    if (encoded == "updates") return SettingsDestination.Updates
    if (encoded == "export_backup") return SettingsDestination.ExportBackup
    if (encoded == "restore_backup") return SettingsDestination.RestoreBackup
    if (encoded == "data_tools") return SettingsDestination.DataTools
    if (encoded == "data_backup") return SettingsDestination.DataBackup
    if (encoded == "statement_reconciliation") return SettingsDestination.StatementReconciliation
    if (encoded.startsWith("bank_statement:")) return SettingsDestination.BankStatement(encoded.substringAfter(":"))
    if (encoded.startsWith("bank_editor:")) return SettingsDestination.BankEditor(encoded.substringAfter(":").ifEmpty { null })
    if (encoded.startsWith("sms_import:")) return SettingsDestination.SmsImport(encoded.substringAfter(":").ifEmpty { null })
    if (encoded == "about") return SettingsDestination.About
    if (encoded == "logs") return SettingsDestination.Logs
    if (encoded.startsWith("message_patterns:")) {
        val parts = encoded.substringAfter(":").split("\n", limit = 2)
        return SettingsDestination.MessagePatterns(parts[0].ifEmpty { null }, parts.getOrNull(1))
    }
    if (encoded == "message_learning") return SettingsDestination.MessageLearning
    if (encoded == "design_catalog") return SettingsDestination.DesignCatalog
    if (encoded == "pending_approvals") return SettingsDestination.PendingApprovals
    if (encoded == "send_expenses") return SettingsDestination.SendExpenses
    if (encoded == "auto_decisions") return SettingsDestination.AutoDecisions
    if (encoded == "developer_settings") return SettingsDestination.About
    if (encoded.startsWith("bank:")) {
        val parts = encoded.removePrefix("bank:").split(":")
        val bankId = parts.firstOrNull().orEmpty()
        return when (parts.getOrNull(1)) {
            "accounts" -> SettingsDestination.BankAccounts(bankId)
            "cards" -> SettingsDestination.BankCards(bankId)
            "loans" -> SettingsDestination.BankLoans(bankId)
            else -> SettingsDestination.BankHub(bankId)
        }
    }
    return SettingsDestination.Hub
}

/** Starts Settings on [destination] only — back from here leaves Settings. */
fun replaceSettingsStack(destination: SettingsDestination): List<String> =
    listOf(destination.encode())

fun pushSettingsDestination(stack: List<String>, next: SettingsDestination): List<String> =
    stack + next.encode()

/** `null` means the back press should leave Settings and return to the caller. */
fun popSettingsStack(stack: List<String>): List<String>? =
    if (stack.size <= 1) null else stack.dropLast(1)

fun replaceSettingsTop(stack: List<String>, next: SettingsDestination): List<String> {
    val remaining = if (stack.isEmpty()) emptyList() else stack.dropLast(1)
    return remaining + next.encode()
}
