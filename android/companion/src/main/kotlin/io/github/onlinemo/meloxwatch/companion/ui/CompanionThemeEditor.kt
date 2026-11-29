package io.github.onlinemo.meloxwatch.companion.ui

import io.github.onlinemo.meloxwatch.companion.data.CompanionColor
import io.github.onlinemo.meloxwatch.companion.data.CompanionIconRole
import io.github.onlinemo.meloxwatch.companion.data.CompanionThemeBackground
import io.github.onlinemo.meloxwatch.companion.data.CompanionThemeDraft
import io.github.onlinemo.meloxwatch.data.transfer.TransferException
import io.github.onlinemo.meloxwatch.data.transfer.TransferFingerprint
import io.github.onlinemo.meloxwatch.data.transfer.TransferIssue
import java.util.Collections

/** 当前页面只持有一个控制租约，其中不保存输入或持久化值。 */
internal class CompanionThemeUiLease(internal val generation: Long) {
    override fun toString(): String = "<theme-ui-control-lease>"
}

internal data class CompanionIconLicenseInputs(val name: String, val text: String) {
    init { require(name.length <= 512 && text.length <= 16 * 1024) }
    override fun toString(): String = "<unsaved-icon-license>"
}

/**
 * ViewModel 保留一份有界表单，列表项销毁与 Activity 替换不丢弃输入。
 * 输入可暂时无效；明确保存才执行既有草稿校验。
 * 表单不保存 URI、端点、配对码、会话、位图或恢复 token。
 */
internal class CompanionThemeEditor private constructor(
    private val baseline: CompanionThemeDraft,
    val target: TransferFingerprint?,
    private val identity: Any,
    val name: String,
    val author: String,
    val licenseName: String,
    val licenseText: String,
    colors: Map<CompanionColor, String>,
    val background: CompanionThemeBackground,
    val blur: String,
    val mask: String,
    iconLicenses: Map<CompanionIconRole, CompanionIconLicenseInputs>,
) {
    val colors: Map<CompanionColor, String> = Collections.unmodifiableMap(colors.toMap())
    val iconLicenses: Map<CompanionIconRole, CompanionIconLicenseInputs> = Collections.unmodifiableMap(iconLicenses.toMap())
    val draftId: String get() = baseline.id
    val revision: Long get() = baseline.revision
    val dirty: Boolean get() = name != baseline.name || author != baseline.author ||
        licenseName != baseline.licenseName || licenseText != baseline.licenseText || colors != baseline.colors ||
        background != baseline.background || blur != baseline.blurLevel.toString() || mask != baseline.darkMaskPercent.toString() ||
        CompanionIconRole.entries.any { iconLicenses.getValue(it) != baselineLicense(baseline, it) }

    init {
        require(name.length <= 512 && author.length <= 512 && licenseName.length <= 512 && licenseText.length <= 16 * 1024)
        require(colors.keys == CompanionColor.entries.toSet() && colors.values.all { it.length <= 7 })
        require(blur.length <= 2 && mask.length <= 3)
        require(iconLicenses.keys == CompanionIconRole.entries.toSet())
    }

    fun edited(
        name: String = this.name, author: String = this.author,
        licenseName: String = this.licenseName, licenseText: String = this.licenseText,
        colors: Map<CompanionColor, String> = this.colors, background: CompanionThemeBackground = this.background,
        blur: String = this.blur, mask: String = this.mask,
    ): CompanionThemeEditor = CompanionThemeEditor(baseline, target, identity, name, author, licenseName,
        licenseText, colors, background, blur, mask, iconLicenses)

    fun editedIcon(role: CompanionIconRole, name: String, text: String): CompanionThemeEditor =
        CompanionThemeEditor(baseline, target, identity, this.name, author, licenseName, licenseText,
            colors, background, blur, mask, iconLicenses + (role to CompanionIconLicenseInputs(name, text)))

    /** 输入变化保留绑定；即使草稿相同，放弃输入也建立新身份。 */
    fun sameBinding(other: CompanionThemeEditor): Boolean = identity === other.identity &&
        draftId == other.draftId && revision == other.revision && target == other.target

    fun current(saved: CompanionThemeDraft, target: TransferFingerprint?): Boolean = this.target == target &&
        draftId == saved.id && revision == saved.revision && sameFields(baseline, saved) && sameIcons(baseline, saved)

    fun reconcile(saved: CompanionThemeDraft, target: TransferFingerprint?): CompanionThemeEditor {
        if (current(saved, target)) return this
        if (!dirty) return start(saved, target)
        // 图标准备或移除只推进素材修订；仅更新未编辑的许可输入，其他基线变化保留为冲突。
        if (this.target == target && draftId == saved.id && saved.revision > revision && sameFields(baseline, saved)) {
            return CompanionThemeEditor(saved, target, identity, name, author, licenseName, licenseText,
                colors, background, blur, mask, rebasedLicenses(saved))
        }
        return this
    }

    fun saved(saved: CompanionThemeDraft, target: TransferFingerprint?): CompanionThemeEditor {
        if (this.target != target || saved.id != draftId || saved.revision != revision + 1L) return this
        return CompanionThemeEditor(saved, target, identity, saved.name, saved.author, saved.licenseName,
            saved.licenseText, saved.colors, saved.background, saved.blurLevel.toString(),
            saved.darkMaskPercent.toString(), rebasedLicenses(saved))
    }

    fun applyTo(saved: CompanionThemeDraft, target: TransferFingerprint?): CompanionThemeDraft {
        if (this.target != target) throw TransferException(TransferIssue.WRONG_TARGET)
        if (!current(saved, target)) throw TransferException(TransferIssue.CONFLICT)
        val blurLevel = blur.toIntOrNull() ?: throw TransferException(TransferIssue.INVALID_INPUT)
        val maskPercent = mask.toIntOrNull() ?: throw TransferException(TransferIssue.INVALID_INPUT)
        return saved.edited(name, author, licenseName, licenseText, colors, background, blurLevel, maskPercent)
    }

    private fun rebasedLicenses(saved: CompanionThemeDraft): Map<CompanionIconRole, CompanionIconLicenseInputs> =
        CompanionIconRole.entries.associateWith { role ->
            val input = iconLicenses.getValue(role)
            if (input == baselineLicense(baseline, role)) baselineLicense(saved, role) else input
        }

    override fun toString(): String = "<unsaved-theme-inputs>"

    companion object {
        fun start(saved: CompanionThemeDraft, target: TransferFingerprint?): CompanionThemeEditor =
            CompanionThemeEditor(saved, target, Any(), saved.name, saved.author, saved.licenseName,
                saved.licenseText, saved.colors, saved.background, saved.blurLevel.toString(),
                saved.darkMaskPercent.toString(), CompanionIconRole.entries.associateWith { baselineLicense(saved, it) })

        private fun baselineLicense(draft: CompanionThemeDraft, role: CompanionIconRole): CompanionIconLicenseInputs {
            val icon = draft.icons.firstOrNull { it.role == role }
            return CompanionIconLicenseInputs(icon?.licenseName ?: draft.licenseName, icon?.licenseText ?: draft.licenseText)
        }

        private fun sameFields(left: CompanionThemeDraft, right: CompanionThemeDraft): Boolean =
            left.name == right.name && left.author == right.author && left.licenseName == right.licenseName &&
                left.licenseText == right.licenseText && left.colors == right.colors && left.background == right.background &&
                left.blurLevel == right.blurLevel && left.darkMaskPercent == right.darkMaskPercent

        private fun sameIcons(left: CompanionThemeDraft, right: CompanionThemeDraft): Boolean = left.icons.size == right.icons.size &&
            left.icons.zip(right.icons).all { (first, second) -> first.role == second.role && first.fileId == second.fileId &&
                first.sha256 == second.sha256 && first.byteCount == second.byteCount && first.licenseName == second.licenseName &&
                first.licenseText == second.licenseText }
    }
}

internal fun companionThemeTarget(state: CompanionUiState): TransferFingerprint? =
    state.connection.target?.fingerprint ?: state.local?.target?.fingerprint

internal fun reconcileCompanionThemeEditor(state: CompanionUiState): CompanionUiState {
    val saved = state.local?.theme ?: return state
    val target = companionThemeTarget(state)
    return state.copy(themeEditor = state.themeEditor?.reconcile(saved, target) ?: CompanionThemeEditor.start(saved, target))
}
