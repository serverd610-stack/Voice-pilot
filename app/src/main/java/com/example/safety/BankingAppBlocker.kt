package com.example.safety

object BankingAppBlocker {

    private val blockedPackagePrefixes = listOf(
        "com.chase.",
        "com.bankofamerica.",
        "com.wf.", // Wells Fargo
        "com.wellsfargo.",
        "com.citi.",
        "com.citibank.",
        "com.konylabs.capitalone",
        "com.capitalone.",
        "com.usbank.",
        "com.pnc.",
        "com.tdbank.",
        "com.ally.",
        "com.chime.",
        "com.sofi.",
        "com.discover.",
        "com.americanexpress.",
        "com.paypal.",
        "com.venmo",
        "com.squareup.cash",
        "com.zellepay.",
        "com.coinbase.",
        "com.robinhood.",
        "com.fidelity.",
        "com.schwab.",
        "com.vanguard.",
        "com.revolut.",
        "com.monzo.",
        "com.transferwise.", // Wise
        "com.starlingbank.",
        "com.hsbc.",
        "com.barclays.",
        "com.lloydsbank.",
        "com.rbs.",
        "com.ing.",
        "de.number26.",
        "com.nu.production", // Nubank
        "com.mercadopago.",
        "com.google.android.apps.walletnfcrel",
        "com.google.android.apps.nbu.paisa",
        "com.phonepe.",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.csam.icici.",
        "com.sbi.",
        "com.axis.",
        "com.snapwork.hdfc",
        "com.hdfc.",
    )

    private val blockedKeywords = listOf(
        "bank",
        "banking",
        "credit union",
        "creditunion",
        "chase",
        "wells fargo",
        "wellsfargo",
        "citibank",
        "bank of america",
        "capital one",
        "paypal",
        "venmo",
        "cash app",
        "cashapp",
        "zelle",
        "revolut",
        "monzo",
        "chime",
        "coinbase",
        "robinhood",
        "fidelity",
        "schwab",
        "vanguard",
        "crypto",
        "binance",
        "kraken",
        "metamask",
        "google wallet",
        "apple pay",
        "paytm",
        "phonepe",
        "bhim",
    )

    fun isBankingPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase() ?: return false
        if (pkg.isEmpty()) return false
        if (blockedPackagePrefixes.any { prefix -> pkg.startsWith(prefix) || pkg.contains(prefix.trimEnd('.')) }) {
            return true
        }
        return blockedKeywords.any { kw ->
            val compact = kw.replace(" ", "")
            pkg.contains(compact)
        }
    }

    fun isBankingAppName(appName: String?): Boolean {
        val name = appName?.trim()?.lowercase() ?: return false
        if (name.isEmpty()) return false
        return blockedKeywords.any { kw -> name.contains(kw) }
    }

    fun blockedReason(identifier: String): String =
        "Blocked by security policy: '$identifier' is a banking or financial app. VoicePilot blocks automation and screen capture on banking apps."
}
