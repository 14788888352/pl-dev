package t.mma.hooks.items.quoteai

import java.io.File
internal data class QuoteAiInput(val question: String, val quotedText: String = "", val imageFile: File? = null)
internal data class QuoteAiResult(val text: String, val images: List<File> = emptyList())
