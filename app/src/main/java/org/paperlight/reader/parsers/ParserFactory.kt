package org.paperlight.reader.parsers

import org.paperlight.reader.data.BookFormat
import java.io.File

object ParserFactory {
    fun create(format: BookFormat, file: File): BookParser = when (format) {
        BookFormat.EPUB -> EpubParser(file)
        BookFormat.TXT -> TxtParser(file)
        BookFormat.MD -> MarkdownParser(file)
        BookFormat.FB2 -> Fb2Parser(file)
        BookFormat.PDF, BookFormat.CBZ -> throw IllegalArgumentException("Use dedicated viewer for $format")
    }
}
