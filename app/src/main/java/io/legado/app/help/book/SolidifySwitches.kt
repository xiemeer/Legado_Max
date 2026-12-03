package io.legado.app.help.book

/**
 * 固化开关取值规则。
 *
 * 净化替换要以阅读页的勾选为准：进入固化时的 Intent 快照优先级最高，
 * 其次是阅读页内存中的当前状态，最后才是数据库里持久化的配置。
 * 这样用户刚切换开关就点固化也不会踩到异步写库的竞态。
 */
object SolidifySwitches {

    fun useReplace(intent: Boolean?, live: Boolean?, stored: Boolean?): Boolean =
        intent ?: live ?: stored ?: true

    /** 重新分段既跟随阅读页初值，也允许在确认页通过 chip 覆盖。 */
    fun reSegment(intent: Boolean?, live: Boolean?, stored: Boolean): Boolean =
        intent ?: live ?: stored

    /** 净化关闭时不向用户展示「N 条规则生效」，避免预期与结果不符。 */
    fun activeRuleCount(useReplace: Boolean, enabledCount: Int): Int =
        if (useReplace) enabledCount else 0
}
