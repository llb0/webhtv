package io.legado.app.data.entities

data class SearchBook(
    var name: String = "",
    var author: String = "",
    var bookUrl: String = "",
    var origin: String = "",
    var originName: String = "",
    var coverUrl: String? = null,
    var intro: String? = null,
    var kind: String? = null,
    var latestChapterTitle: String? = null,
    var wordCount: String? = null,
    var type: Int = 0,
    var variable: String? = null,
) {
    fun toBook(): Book = Book(
        name = name,
        author = author,
        bookUrl = bookUrl,
        origin = origin,
        originName = originName,
        coverUrl = coverUrl,
        intro = intro,
        kind = kind,
        latestChapterTitle = latestChapterTitle,
        wordCount = wordCount,
        type = type,
        variable = variable,
    )
}
