package com.example.smishsmashsmosh.overlay

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.text.Spanned
import android.text.style.URLSpan
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

data class ExtractedScreenContent(
    val packageName: String,
    val detectedType: String, // "SMS" sau "EMAIL"
    val sender: String?,
    val subject: String?,
    val bodyText: String,
    val links: List<String>
)

private data class ScreenTextNode(
    val text: String,
    val contentDesc: String,
    val bounds: Rect,
    val className: String,
    val viewId: String,
    val parentViewId: String,
    val spanUrls: List<String>
)

class SmishAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: SmishAccessibilityService? = null
            private set

        @Volatile
        private var lastActiveExternalPackage: String = ""

        private val EMAIL_PACKAGES = setOf(
            "com.google.android.gm",
            "com.microsoft.office.outlook",
            "com.yahoo.mobile.client.android.mail",
            "com.samsung.android.email.provider",
            "ch.protonmail.android",
            "com.fsck.k9"
        )

        private val IGNORED_EXACT_LABELS = setOf(
            "inapoi", "back", "navigate up", "more options", "mai multe optiuni", "more",
            "search", "cauta", "send", "trimite", "reply", "reply all", "raspunde",
            "raspunde tuturor", "forward", "redirectioneaza", "delete", "sterge",
            "archive", "arhiveaza", "text message", "rcs message", "chat message",
            "sms", "mms", "scrie un mesaj", "type a message", "message", "mesaj",
            "emoji", "show emoji picker", "simboluri", "attach", "ataseaza",
            "voice message", "mesaj vocal", "camera", "gallery", "galerie",
            "call", "video call", "apel", "apel video", "details", "detalii",
            "delivered", "sent", "read", "trimis", "livrat", "citit",
            "end-to-end encrypted", "rcs chat", "inbox", "compose", "scrie",
            "to me", "catre mine", "unsubscribe", "dezabonare", "starred",
            "add star", "open navigation drawer", "search in mail", "cauta in mail",
            "meet", "mail", "chat", "spaces"
        )

        private val IGNORED_SUBSTRINGS = listOf(
            "rcs chat with",
            "texting with",
            "end-to-end encrypted",
            "criptat integral",
            "tap to load preview",
            "unread messages",
            "continue your conversations when you sign in",
            "manage \"device pairing\"",
            "show attach",
            "show record a voice"
        )

        private val EMAIL_ADDRESS_REGEX = Regex("""[a-zA-Z0-9._%+\-]+@[a-zA-Z0-9.\-]+\.[a-zA-Z]{2,}""")
        private val HTML_ANCHOR_REGEX = Regex(
            """<a\s+[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val URL_REGEX = Regex(
            """(https?://[^\s"<>()]+|www\.[^\s"<>()]+|\b[a-zA-Z0-9\-]+\.(ro|com|net|org|info|biz|xyz|top|ly|gl|io|co|me|ru|cn|tk)(/[^\s"<>()]*)?)""",
            RegexOption.IGNORE_CASE
        )
        private val TIME_OR_DATE_REGEX = Regex(
            """^(\d{1,2}:\d{2}(\s?[AP]M)?|Azi|Ieri|Today|Yesterday|Acum|Now|Just now|\d+\s?(min|m|h|ore|days|zile).*|Luni|Marti|Miercuri|Joi|Vineri|Sambata|Duminica|Mon|Tue|Wed|Thu|Fri|Sat|Sun.*|(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\s+\d{1,2})$""",
            RegexOption.IGNORE_CASE
        )
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != applicationContext.packageName &&
            pkg != "com.android.systemui" &&
            !pkg.contains("inputmethod") &&
            !pkg.contains("launcher")
        ) {
            lastActiveExternalPackage = pkg
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    private fun collectCurrentScreenNodes(): List<ScreenTextNode> {
        val collected = mutableListOf<ScreenTextNode>()
        try {
            val winList = windows
            if (!winList.isNullOrEmpty()) {
                for (window in winList) {
                    val root = window.root ?: continue
                    val pkg = root.packageName?.toString() ?: ""
                    if (pkg == applicationContext.packageName ||
                        pkg == "com.android.systemui" ||
                        pkg.contains("inputmethod")
                    ) {
                        continue
                    }
                    if (pkg.isNotBlank()) {
                        lastActiveExternalPackage = pkg
                    }
                    traverseNode(root, "", collected)
                }
            }
            if (collected.isEmpty()) {
                val activeRoot = rootInActiveWindow
                if (activeRoot != null) {
                    val pkg = activeRoot.packageName?.toString() ?: ""
                    if (pkg != applicationContext.packageName && pkg != "com.android.systemui") {
                        if (pkg.isNotBlank()) {
                            lastActiveExternalPackage = pkg
                        }
                        traverseNode(activeRoot, "", collected)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return collected
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo?,
        parentViewId: String,
        out: MutableList<ScreenTextNode>
    ) {
        if (node == null) return
        try {
            if (!node.isVisibleToUser) return

            val cls = node.className?.toString() ?: ""
            if (node.isEditable || cls.contains("EditText", ignoreCase = true)) {
                return
            }

            val viewId = node.viewIdResourceName ?: ""
            if (viewId.contains("ComposeRow", ignoreCase = true) ||
                viewId.contains("Compose:", ignoreCase = true) ||
                viewId.contains("text_separator", ignoreCase = true) ||
                viewId.contains("Texting with", ignoreCase = true) ||
                viewId.contains("bottom_navigation", ignoreCase = true) ||
                viewId.contains("reply_button", ignoreCase = true) ||
                viewId.contains("forward_button", ignoreCase = true)
            ) {
                return
            }

            val rawCharSeq = node.text
            val rawText = rawCharSeq?.toString()?.trim() ?: ""
            val rawDesc = node.contentDescription?.toString()?.trim() ?: ""

            // Extragem URLSpan-urile reale atasate de textul HTML / Spannable (linkuri <a href="...">)
            val extractedSpanUrls = mutableListOf<String>()
            if (rawCharSeq is Spanned) {
                val spans = rawCharSeq.getSpans(0, rawCharSeq.length, URLSpan::class.java)
                if (spans != null) {
                    for (span in spans) {
                        val url = span.url?.trim()
                        if (!url.isNullOrEmpty()) {
                            val start = rawCharSeq.getSpanStart(span).coerceAtLeast(0)
                            val end = rawCharSeq.getSpanEnd(span).coerceAtMost(rawCharSeq.length)
                            val anchorText = if (end > start) rawCharSeq.subSequence(start, end).toString().trim() else ""
                            if (anchorText.isNotEmpty() && anchorText != url) {
                                // Salvam in format "ANCHOR_TEXT -> REAL_HREF" pentru a detecta linkuri HTML ascunse / deghizate!
                                extractedSpanUrls.add("$anchorText -> $url")
                            } else {
                                extractedSpanUrls.add(url)
                            }
                        }
                    }
                }
            }

            // In WebView (ex. corpul unui email din Gmail), un nod <a href="..."> poate avea URL-ul in contentDescription sau extras
            if (rawText.isNotEmpty() && rawDesc.isNotEmpty() && rawDesc != rawText && URL_REGEX.containsMatchIn(rawDesc)) {
                val descUrl = URL_REGEX.find(rawDesc)?.value
                if (!descUrl.isNullOrEmpty() && !rawText.contains(descUrl, ignoreCase = true)) {
                    extractedSpanUrls.add("$rawText -> $descUrl")
                }
            }

            if (rawText.isNotEmpty() && !shouldIgnoreText(rawText, cls)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 10 && rect.height() > 10) {
                    out.add(
                        ScreenTextNode(
                            text = rawText,
                            contentDesc = rawDesc,
                            bounds = rect,
                            className = cls,
                            viewId = viewId,
                            parentViewId = parentViewId,
                            spanUrls = extractedSpanUrls
                        )
                    )
                }
            }

            val effectiveParentId = if (viewId.isNotEmpty()) viewId else parentViewId
            val count = node.childCount
            for (i in 0 until count) {
                val child = node.getChild(i)
                if (child != null) {
                    traverseNode(child, effectiveParentId, out)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun shouldIgnoreText(text: String, className: String): Boolean {
        val clean = text.trim()
        if (clean.length <= 1) return true
        if (TIME_OR_DATE_REGEX.matches(clean)) return true

        val lower = clean.lowercase()
        if (IGNORED_EXACT_LABELS.contains(lower)) return true
        if (IGNORED_SUBSTRINGS.any { lower.contains(it) }) return true

        if (className.contains("Button", ignoreCase = true) && clean.length < 18 && !URL_REGEX.containsMatchIn(clean)) {
            return true
        }
        return false
    }

    fun captureScreenContent(context: Context, bubbleCenterY: Int? = null): ExtractedScreenContent? {
        val metrics = context.resources.displayMetrics
        val screenHeight = metrics.heightPixels
        val density = metrics.density

        val nodes = collectCurrentScreenNodes()
            .distinctBy { "${it.text}_${it.bounds.top / 15}" }

        if (nodes.isEmpty()) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
            if (!clipText.isNullOrEmpty()) {
                val links = extractAllLinks(clipText, emptyList())
                return ExtractedScreenContent(
                    packageName = lastActiveExternalPackage,
                    detectedType = if (EMAIL_ADDRESS_REGEX.containsMatchIn(clipText)) "EMAIL" else "SMS",
                    sender = null,
                    subject = null,
                    bodyText = clipText,
                    links = links
                )
            }
            return null
        }

        val pkg = lastActiveExternalPackage
        val hasEmailAddress = nodes.any {
            EMAIL_ADDRESS_REGEX.containsMatchIn(it.text) ||
                    EMAIL_ADDRESS_REGEX.containsMatchIn(it.contentDesc)
        }
        val hasEmailViewIds = nodes.any {
            it.viewId.contains("subject", ignoreCase = true) ||
                    it.viewId.contains("sender", ignoreCase = true) ||
                    it.viewId.contains("conversation_webview", ignoreCase = true)
        }
        val isEmailApp = EMAIL_PACKAGES.any { pkg.contains(it, ignoreCase = true) } ||
                pkg.contains("mail", ignoreCase = true) ||
                pkg.contains("gm", ignoreCase = true) ||
                hasEmailAddress ||
                hasEmailViewIds

        val detectedType = if (isEmailApp) "EMAIL" else "SMS"

        val statusBarBottom = (screenHeight * 0.025f).toInt()
        val headerBottom = (screenHeight * 0.14f).toInt()
        val footerTop = (screenHeight * 0.905f).toInt()

        val sortedNodes = nodes
            .filter { it.bounds.top >= statusBarBottom && it.bounds.bottom <= footerTop }
            .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))

        if (detectedType == "SMS") {
            val headerNodes = sortedNodes.filter {
                it.bounds.centerY() <= headerBottom ||
                        it.parentViewId.contains("top_app_bar", ignoreCase = true)
            }
            var sender: String? = headerNodes.firstOrNull { node ->
                node.text.length in 3..65 && !TIME_OR_DATE_REGEX.matches(node.text)
            }?.text

            val contentNodes = sortedNodes.filter {
                it.bounds.centerY() > headerBottom &&
                        !it.parentViewId.contains("top_app_bar", ignoreCase = true) &&
                        it.text != sender
            }

            val explicitMessageNodes = contentNodes.filter {
                it.viewId.contains("message_text", ignoreCase = true) ||
                        it.contentDesc.contains(" said ", ignoreCase = true)
            }

            val candidates = if (explicitMessageNodes.isNotEmpty()) {
                explicitMessageNodes
            } else if (contentNodes.isNotEmpty()) {
                contentNodes
            } else {
                sortedNodes
            }

            if (candidates.isEmpty()) return null

            val tolerancePx = (36 * density).toInt()
            var targetedNode: ScreenTextNode? = null

            if (bubbleCenterY != null && bubbleCenterY in (headerBottom + 10)..(footerTop - 10)) {
                val matchingNodes = candidates.filter { node ->
                    bubbleCenterY >= (node.bounds.top - tolerancePx) &&
                            bubbleCenterY <= (node.bounds.bottom + tolerancePx)
                }
                targetedNode = matchingNodes.minByOrNull {
                    kotlin.math.abs(it.bounds.centerY() - bubbleCenterY)
                }
            }

            val chosenNode = targetedNode
                ?: candidates.maxByOrNull { it.bounds.bottom }
                ?: candidates.last()

            if (sender.isNullOrBlank() && chosenNode.contentDesc.contains(" said ")) {
                sender = chosenNode.contentDesc.substringBefore(" said ").trim()
            }

            val messageText = chosenNode.text.trim()
            val links = extractAllLinks(messageText, chosenNode.spanUrls)

            return ExtractedScreenContent(
                packageName = pkg,
                detectedType = "SMS",
                sender = sender,
                subject = null,
                bodyText = messageText,
                links = links
            )
        } else {
            // EXTRACTOR DEDICAT PENTRU EMAIL (Gmail / Outlook / Yahoo / Webmail)
            return extractEmailScreenContent(sortedNodes, screenHeight)
        }
    }

    private fun extractEmailScreenContent(
        sortedNodes: List<ScreenTextNode>,
        screenHeight: Int
    ): ExtractedScreenContent {
        var subject: String? = null
        var senderName: String? = null
        var senderEmail: String? = null
        val bodyParts = mutableListOf<String>()
        val allSpanUrls = mutableListOf<String>()

        for (node in sortedNodes) {
            allSpanUrls.addAll(node.spanUrls)
            val txt = node.text.trim()
            val vid = node.viewId.lowercase()
            val pvid = node.parentViewId.lowercase()

            // 1. Verificam ID-urile specifice din Gmail / clienti de Email
            if (subject == null && (vid.contains("subject") || pvid.contains("subject"))) {
                if (!txt.equals("Inbox", ignoreCase = true) && txt.length >= 3) {
                    subject = txt
                    continue
                }
            }
            if (vid.contains("sender_name") || vid.contains("from_name")) {
                senderName = txt
                continue
            }
            if (vid.contains("sender_address") || vid.contains("from_address") || vid.contains("recipient")) {
                val emailMatch = EMAIL_ADDRESS_REGEX.find(txt)?.value
                if (emailMatch != null && senderEmail == null) {
                    senderEmail = emailMatch
                }
                continue
            }

            // 2. Detectam adresa de email oriunde in antet (sau in contentDesc-ul antetului)
            val emailInText = EMAIL_ADDRESS_REGEX.find(txt)?.value
            val emailInDesc = EMAIL_ADDRESS_REGEX.find(node.contentDesc)?.value
            if (senderEmail == null && (emailInText != null || emailInDesc != null) && node.bounds.centerY() < (screenHeight * 0.45f)) {
                senderEmail = emailInText ?: emailInDesc
                // Daca linia contine atat numele cat si emailul, ex: "Banca Transilvania <alert@bt-scam.xyz>"
                val beforeEmail = txt.substringBefore(senderEmail ?: "").replace("<", "").trim()
                if (beforeEmail.length in 2..50 && senderName == null) {
                    senderName = beforeEmail
                }
                continue
            }

            // 3. Heuristici pe pozitii (pentru WebView / Compose in Gmail cand viewId nu este expus):
            // In Gmail, ordinea de sus in jos este:
            // [Subiectul Emailului] (Y ~ 10%..28%)
            // [Numele Expeditorului] + [Adresa / "to me"] (Y ~ 18%..38%)
            // [Corpul Emailului in WebView] (Y > 30%)
            if (subject == null && node.bounds.centerY() < (screenHeight * 0.28f) && txt.length in 4..140 && emailInText == null) {
                subject = txt
                continue
            }

            if (senderName == null && node.bounds.centerY() < (screenHeight * 0.36f) && txt.length in 2..55 && txt != subject) {
                senderName = txt
                continue
            }

            // Evitam adaugarea etichetelor scurte de tip "to me" / "catre mine" in corpul mailului
            if (txt.lowercase().startsWith("to me") || txt.lowercase().startsWith("catre mine")) {
                continue
            }

            bodyParts.add(txt)
        }

        // Compunem expeditorul complet (Nume Afisat + <adresa@email.com>) pentru a permite detectia de Sender Spoofing!
        val combinedSender = when {
            !senderName.isNullOrBlank() && !senderEmail.isNullOrBlank() ->
                if (senderName.contains(senderEmail, ignoreCase = true)) senderName else "$senderName <$senderEmail>"
            !senderEmail.isNullOrBlank() -> senderEmail
            !senderName.isNullOrBlank() -> senderName
            else -> null
        }

        // Daca emailul era foarte scurt si tot textul a intrat in subject/senderName, refacem corpul
        val finalBody = when {
            bodyParts.isNotEmpty() -> bodyParts.joinToString("\n")
            !subject.isNullOrBlank() -> subject
            else -> sortedNodes.joinToString("\n") { it.text }
        }.trim()

        val links = extractAllLinks(finalBody, allSpanUrls)

        return ExtractedScreenContent(
            packageName = lastActiveExternalPackage,
            detectedType = "EMAIL",
            sender = combinedSender,
            subject = subject,
            bodyText = finalBody,
            links = links
        )
    }

    private fun extractAllLinks(text: String, spanUrls: List<String>): List<String> {
        val result = mutableListOf<String>()
        result.addAll(spanUrls)

        // Daca textul contine taguri HTML <a href="URL">TEXT</a>
        HTML_ANCHOR_REGEX.findAll(text).forEach { match ->
            val href = match.groupValues[1].trim()
            val label = match.groupValues[2].replace(Regex("<[^>]+>"), "").trim()
            if (href.isNotEmpty()) {
                if (label.isNotEmpty() && label != href) {
                    result.add("$label -> $href")
                } else {
                    result.add(href)
                }
            }
        }

        // Plus toate URL-urile vizibile in text
        URL_REGEX.findAll(text).forEach { match ->
            result.add(match.value.trimEnd('.', ',', ';', ')'))
        }

        return result.distinct()
    }
}
