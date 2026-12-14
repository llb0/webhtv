package io.legado.app.data

import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.ReplaceRule

object appDb {
    object bookChapterDao {
        fun getChapter(bookUrl: String, index: Int): BookChapter? = null
        fun update(chapter: BookChapter) {}
    }

    object bookDao {
        fun getBookByOrigin(name: String, origin: String): Book? = null
    }

    /** 规则由 app 层 ReplaceRuleStore 安装，core 只负责按原版查询语义筛选。 */
    object replaceRuleDao {
        @Volatile var allRules: List<ReplaceRule> = emptyList()

        fun installRules(rules: List<ReplaceRule>) {
            allRules = rules.toList()
        }

        fun findEnabledByTitleScope(bookName: String, bookOrigin: String): List<ReplaceRule> =
            allRules.filter { it.isEnabled && it.scopeTitle && matchesScope(it, bookName, bookOrigin) }
                .sortedBy { it.order }

        fun findEnabledByContentScope(bookName: String, bookOrigin: String): List<ReplaceRule> =
            allRules.filter { it.isEnabled && it.scopeContent && matchesScope(it, bookName, bookOrigin) }
                .sortedBy { it.order }

        fun update(item: ReplaceRule) {
            allRules = allRules.map { if (it.id == item.id) item else it }
        }

        private fun matchesScope(rule: ReplaceRule, bookName: String, bookOrigin: String): Boolean {
            val scope = rule.scope
            if (!scope.isNullOrBlank()) {
                val hit = runCatching {
                    Regex(scope).containsMatchIn(bookName) || Regex(scope).containsMatchIn(bookOrigin)
                }.getOrDefault(false)
                if (!hit) return false
            }
            val exclude = rule.excludeScope
            if (!exclude.isNullOrBlank()) {
                val hit = runCatching {
                    Regex(exclude).containsMatchIn(bookName) || Regex(exclude).containsMatchIn(bookOrigin)
                }.getOrDefault(false)
                if (hit) return false
            }
            return true
        }
    }
}
