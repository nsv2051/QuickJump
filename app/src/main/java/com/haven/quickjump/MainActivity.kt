package com.haven.quickjump

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections

/**
 * 快捷跳转 —— 直达快递取件码/待取页面。
 * 不联网、不申请权限、不收集不存储任何数据。
 * 自定义入口链接仅保存在本机 App 私有目录（SharedPreferences），不上传。
 *
 * 跳转模型（入口核对参考开源项目 EidenLiu/pickup-code-launcher，MIT）：
 * 每个目标由多条「跳转链」组成（目标包名 + 该包名下多条 deeplink），按顺序尝试；
 * 全部失败后依次拉起候选包名的 App 首页；最后尝试网页兜底。
 *
 * 入口链接可自定义：长按按钮编辑，保存在本地后优先于内置默认链接生效。
 * 目标 App 更新导致链接失效时，无需重新打包，长按按钮改链接即可。
 */
class MainActivity : AppCompatActivity() {

    /** 一条跳转链：目标包名 + 该包名下按优先级排列的多条 deeplink */
    private data class Chain(val pkg: String, val uris: List<String>)

    /**
     * @param chains      跳转链列表，按顺序尝试（如：正版抖音链 → 极速版链）
     * @param openAppPkgs 链全部失败后，依次尝试直接拉起的 App 包名
     * @param webUri      网页兜底入口（先试目标 App 内打开，再试浏览器）
     */
    private data class Entry(
        val title: String,
        val chains: List<Chain>,
        val openAppPkgs: List<String> = emptyList(),
        val webUri: String? = null
    )

    /**
     * 统一的卡片模型：内置卡与自定义卡共用同一套渲染/跳转/排序逻辑。
     * iconKey 始终指向一个内置 key，自定义卡复制时也沿用来源的 iconKey，
     * 这样图标资源不必写进自定义 JSON。
     */
    private data class CardModel(
        val key: String,
        val title: String,
        val desc: String,
        val iconKey: String,
        val group: String,
        val entry: Entry,
        val custom: Boolean
    )

    private val prefs by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applyEdgeToEdge()

        // 按本地保存的顺序构建两个分组与卡片
        buildHome()

        // 处理桌面长按快捷方式带入的跳转请求
        handleDispatchIntent(intent)

        // 右上角铅笔：进入/退出排序编辑模式
        findViewById<View>(R.id.btn_edit).setOnClickListener { toggleEditMode() }

        // 左下角问号：点开「关于」（内容固定，不提供修改入口）
        findViewById<View>(R.id.btn_about).setOnClickListener { showAbout() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDispatchIntent(intent)
    }

    // ---------- 首页分组、排序与编辑模式 ----------

    /** 一个分组：标题、小图标、默认成员、每行列数 */
    private data class GroupDef(
        val key: String,
        val titleRes: Int,
        val iconRes: Int,
        val iconTintRes: Int,
        val defaultItems: List<String>,
        val columns: Int
    )

    /** 一张卡片的展示信息 */
    private data class ItemMeta(
        val titleRes: Int,
        val descRes: Int,
        val iconRes: Int,
        val tileTintRes: Int
    )

    /** 首页两个分组；linkedMapOf 保证默认顺序稳定 */
    private val groups = linkedMapOf(
        GROUP_CODE to GroupDef(
            GROUP_CODE, R.string.group_code, R.drawable.ic_section_code, R.color.group_code_tint,
            listOf(KEY_CAINIAO, KEY_TAOBAO, KEY_PDD), 3
        ),
        GROUP_PACKAGES to GroupDef(
            GROUP_PACKAGES, R.string.group_packages, R.drawable.ic_section_package, R.color.group_packages_tint,
            listOf(
                KEY_EXPRESS, KEY_PDD_PENDING, KEY_DOUYIN, KEY_JD,
                KEY_XHS, KEY_BILI, KEY_KS, KEY_DEWU, KEY_VIP, KEY_TAOBAO_ORDERS,
                KEY_CAINIAO_HOME
            ), 3
        )
    )

    private val itemMeta = mapOf(
        KEY_CAINIAO to ItemMeta(
            R.string.short_cainiao, R.string.desc_cainiao, R.drawable.ic_cainiao, R.color.tile_cainiao
        ),
        KEY_TAOBAO to ItemMeta(
            R.string.short_taobao, R.string.desc_taobao, R.drawable.ic_taobao, R.color.tile_taobao
        ),
        KEY_PDD to ItemMeta(
            R.string.short_pdd, R.string.desc_pdd, R.drawable.ic_pdd, R.color.tile_pdd
        ),
        KEY_EXPRESS to ItemMeta(
            R.string.short_express, R.string.desc_express, R.drawable.ic_express, R.color.tile_express
        ),
        KEY_PDD_PENDING to ItemMeta(
            R.string.short_pdd_pending, R.string.desc_pdd_pending, R.drawable.ic_pdd, R.color.tile_pdd_pending
        ),
        KEY_DOUYIN to ItemMeta(
            R.string.short_douyin, R.string.desc_douyin, R.drawable.ic_douyin, R.color.tile_douyin
        ),
        KEY_JD to ItemMeta(
            R.string.short_jd, R.string.desc_jd, R.drawable.ic_jd, R.color.tile_jd
        ),
        KEY_XHS to ItemMeta(
            R.string.short_xhs, R.string.desc_xhs, R.drawable.ic_xhs, R.color.tile_xhs
        ),
        KEY_BILI to ItemMeta(
            R.string.short_bili, R.string.desc_bili, R.drawable.ic_bili, R.color.tile_bili
        ),
        KEY_KS to ItemMeta(
            R.string.short_ks, R.string.desc_ks, R.drawable.ic_ks, R.color.tile_ks
        ),
        KEY_DEWU to ItemMeta(
            R.string.short_dewu, R.string.desc_dewu, R.drawable.ic_dewu, R.color.tile_dewu
        ),
        KEY_VIP to ItemMeta(
            R.string.short_vip, R.string.desc_vip, R.drawable.ic_vip, R.color.tile_vip
        ),
        KEY_TAOBAO_ORDERS to ItemMeta(
            R.string.short_taobao_orders, R.string.desc_taobao_orders, R.drawable.ic_taobao, R.color.tile_taobao
        ),
        KEY_CAINIAO_HOME to ItemMeta(
            R.string.short_cainiao_home, R.string.desc_cainiao_home, R.drawable.ic_cainiao, R.color.tile_cainiao
        )
    )

    private var editMode = false

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /**
     * 内容延伸到状态栏/导航栏后面：
     * 背景渐变铺满整屏（包括底部手势条区域），控件按 insets 让开系统栏；
     * 状态栏、导航栏图标颜色跟随深浅色反转。
     */
    private fun applyEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }

        val root = findViewById<View>(R.id.root)
        val baseTop = root.paddingTop
        val baseBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                view.paddingLeft,
                baseTop + bars.top,
                view.paddingRight,
                baseBottom + bars.bottom
            )
            insets
        }
    }

    /** 右上角铅笔：进入/退出排序编辑模式 */
    private fun toggleEditMode() {
        editMode = !editMode
        buildHome()
        Toast.makeText(
            this,
            if (editMode) R.string.edit_mode_on else R.string.edit_mode_off,
            Toast.LENGTH_SHORT
        ).show()
    }

    /** 按当前顺序重建整个首页（非编辑模式下跳过被隐藏的入口） */
    private fun buildHome() {
        val container = findViewById<LinearLayout>(R.id.group_container)
        container.removeAllViews()

        var rendered = 0
        currentGroupOrder().forEach { groupKey ->
            val all = currentItemOrder(groupKey)
            val visible = if (editMode) all else all.filter { !isHidden(it) }
            if (visible.isEmpty()) return@forEach

            if (rendered > 0) container.addView(makeDivider())
            container.addView(makeGroupView(groupKey, all, visible))
            rendered++
        }

        findViewById<ImageButton>(R.id.btn_edit).apply {
            setImageResource(if (editMode) R.drawable.ic_check else R.drawable.ic_edit)
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, if (editMode) R.color.accent else R.color.icon_secondary)
            )
        }
    }

    private fun makeDivider(): View = View(this).apply {
        val vertical = dp(12)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
        ).also { it.setMargins(0, vertical, 0, vertical) }
        setBackgroundColor(ContextCompat.getColor(context, R.color.divider))
    }

    /**
     * @param allItems     组内完整顺序（用于判断左右箭头是否还能移动）
     * @param visibleItems 当前要渲染的入口（非编辑模式会剔除被隐藏的）
     */
    private fun makeGroupView(
        groupKey: String,
        allItems: List<String>,
        visibleItems: List<String>
    ): View {
        val def = groups.getValue(groupKey)
        val view = layoutInflater.inflate(
            R.layout.section_group, findViewById<LinearLayout>(R.id.group_container), false
        )

        view.findViewById<ImageView>(R.id.section_icon).apply {
            setImageResource(def.iconRes)
            backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, R.color.section_icon_bg)
            )
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, def.iconTintRes)
            )
        }
        view.findViewById<TextView>(R.id.section_title).setText(def.titleRes)

        view.findViewById<ImageButton>(R.id.section_swap).apply {
            visibility = if (editMode && groups.size > 1) View.VISIBLE else View.GONE
            setOnClickListener { swapGroups() }
        }

        // 按列数切分成多行，行尾用占位控件补齐，保证每张卡片等宽。
        // 编辑模式下额外追加一个「+ 自定义」占位卡，它不属于 order/hidden。
        val rows = view.findViewById<LinearLayout>(R.id.items_container)
        val cardMap = cardsByKey()
        val rendered = visibleItems.mapNotNull { cardMap[it] }
        val cells: List<CardModel?> = if (editMode) rendered + listOf(null) else rendered
        cells.chunked(def.columns).forEach { chunk ->
            val row = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            chunk.forEach { card ->
                if (card == null) {
                    row.addView(makeAddCardView(groupKey))
                } else {
                    row.addView(
                        makeItemView(card, allItems.indexOf(card.key), allItems.size)
                    )
                }
            }
            repeat((def.columns - chunk.size).coerceAtLeast(0)) {
                row.addView(makePlaceholder())
            }
            rows.addView(row)
        }
        return view
    }

    /** 编辑模式下的「+ 自定义」占位卡，点击后以本组第一个内置卡为模板新建。 */
    private fun makeAddCardView(groupKey: String): View {
        val card = layoutInflater.inflate(
            R.layout.item_entry, findViewById<LinearLayout>(R.id.group_container), false
        )
        val gap = dp(4)
        card.layoutParams = LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ).also { it.setMargins(gap, gap, gap, gap) }

        card.findViewById<ImageView>(R.id.item_icon).apply {
            setImageResource(R.drawable.ic_section_package)
            backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, R.color.section_icon_bg)
            )
        }
        card.findViewById<TextView>(R.id.item_title).setText(R.string.custom_add_title)
        card.findViewById<TextView>(R.id.item_desc).setText(R.string.custom_add_desc)
        card.findViewById<LinearLayout>(R.id.edit_bar).visibility = View.GONE
        card.findViewById<ImageButton>(R.id.btn_hide).visibility = View.GONE
        card.isClickable = true
        card.isLongClickable = false
        card.setOnClickListener { createBlankCustom(groupKey) }
        return card
    }

    /** 补齐空位用，不可见但占同样宽度 */
    private fun makePlaceholder(): View {
        val gap = dp(4)
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 0, 1f)
                .also { it.setMargins(gap, gap, gap, gap) }
        }
    }

    private fun makeItemView(cardModel: CardModel, index: Int, count: Int): View {
        val meta = metaFor(cardModel.iconKey)
        val card = layoutInflater.inflate(
            R.layout.item_entry, findViewById<LinearLayout>(R.id.group_container), false
        )

        val gap = dp(4)
        card.layoutParams = LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ).also { it.setMargins(gap, gap, gap, gap) }

        card.findViewById<ImageView>(R.id.item_icon).apply {
            setImageResource(meta.iconRes)
            backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, meta.tileTintRes)
            )
        }
        card.findViewById<TextView>(R.id.item_title).setText(cardModel.title)
        card.findViewById<TextView>(R.id.item_desc).setText(cardModel.desc)
        card.findViewById<LinearLayout>(R.id.edit_bar).visibility =
            if (editMode) View.VISIBLE else View.GONE

        // 隐藏开关：仅编辑模式可见；处于隐藏状态时高亮并让整张卡片变暗
        val hidden = isHidden(cardModel.key)
        card.findViewById<ImageButton>(R.id.btn_hide).apply {
            visibility = if (editMode) View.VISIBLE else View.GONE
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, if (hidden) R.color.accent else R.color.icon_secondary)
            )
            setOnClickListener { toggleHidden(cardModel.key) }
        }
        card.alpha = if (editMode && hidden) 0.4f else 1f

        card.isClickable = !editMode
        // 复制不受编辑模式限制：编辑布局时也能长按复制
        card.isLongClickable = true
        card.setOnClickListener { if (!editMode) jumpFor(cardModel.key) }
        card.setOnLongClickListener {
            showCardMenu(cardModel)
            true
        }

        val left = card.findViewById<ImageButton>(R.id.move_left)
        val right = card.findViewById<ImageButton>(R.id.move_right)
        left.isEnabled = index > 0
        right.isEnabled = index < count - 1
        left.alpha = if (left.isEnabled) 1f else 0.25f
        right.alpha = if (right.isEnabled) 1f else 0.25f
        left.setOnClickListener { moveItem(cardModel.group, cardModel.key, -1) }
        right.setOnClickListener { moveItem(cardModel.group, cardModel.key, 1) }

        return card
    }

    /** 分组顺序：已保存的合法项 + 未出现过的新分组补在末尾 */
    private fun currentGroupOrder(): List<String> {
        val saved = prefs.getString(PREF_ORDER_GROUPS, null)
            ?.split(",")?.filter { groups.containsKey(it) } ?: emptyList()
        return saved + groups.keys.filter { it !in saved }
    }

    /** 组内顺序：内置卡在前，自定义卡按保存顺序补在后面；同样做兜底 */
    private fun currentItemOrder(groupKey: String): List<String> {
        val customKeys = customCards()
            .filter { it.group == groupKey }
            .map { it.key }
        val defaults = groups.getValue(groupKey).defaultItems + customKeys
        val saved = prefs.getString(PREF_ORDER_ITEMS + groupKey, null)
            ?.split(",")?.filter { it in defaults } ?: emptyList()
        return saved + defaults.filter { it !in saved }
    }

    private fun moveItem(groupKey: String, itemKey: String, delta: Int) {
        val order = currentItemOrder(groupKey).toMutableList()
        val from = order.indexOf(itemKey)
        val to = from + delta
        if (from < 0 || to !in order.indices) return
        Collections.swap(order, from, to)
        prefs.edit().putString(PREF_ORDER_ITEMS + groupKey, order.joinToString(",")).apply()
        buildHome()
    }

    private fun swapGroups() {
        val order = currentGroupOrder().toMutableList()
        if (order.size < 2) return
        Collections.swap(order, 0, 1)
        prefs.edit().putString(PREF_ORDER_GROUPS, order.joinToString(",")).apply()
        buildHome()
        Toast.makeText(this, R.string.groups_swapped, Toast.LENGTH_SHORT).show()
    }

    // ---------- 隐藏入口（仅保存在本机） ----------

    private fun hiddenKeys(): Set<String> =
        prefs.getString(PREF_HIDDEN, null)
            ?.split(",")?.filter { it.isNotEmpty() }?.toSet()
            ?: emptySet()

    private fun isHidden(itemKey: String): Boolean = itemKey in hiddenKeys()

    /** 编辑模式下点卡片右上角的小横线：隐藏 / 取消隐藏 */
    private fun toggleHidden(itemKey: String) {
        val keys = hiddenKeys().toMutableSet()
        val nowHidden = if (keys.contains(itemKey)) {
            keys.remove(itemKey)
            false
        } else {
            keys.add(itemKey)
            true
        }
        prefs.edit().putString(PREF_HIDDEN, keys.joinToString(",")).apply()
        buildHome()
        Toast.makeText(
            this,
            if (nowHidden) R.string.item_hidden else R.string.item_shown,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun handleDispatchIntent(intent: Intent?) {
        val key = intent?.getStringExtra(EXTRA_TARGET) ?: return
        if (cardsByKey().containsKey(key)) jumpFor(key)
    }

    /** 应用用户自定义链接（若有）后执行跳转；未知 key 直接忽略 */
    private fun jumpFor(key: String) {
        val card = cardsByKey()[key] ?: return
        if (card.custom) {
            // 自定义卡的链已完整存在 JSON 中，不再读内置链接覆盖
            jump(card.entry)
            return
        }
        val base = card.entry
        val custom = loadCustomUris(key)
        val first = base.chains.firstOrNull()
        val entry = if (custom.isNotEmpty()) {
            if (first != null) {
                // 自定义链接替换第一条链；其余内置链仍作为兜底
                base.copy(chains = listOf(first.copy(uris = custom)) + base.chains.drop(1))
            } else {
                // 原本无链的入口（如菜鸟首页）：用 openAppPkgs 首项新建链；空串表示不限定包名
                base.copy(chains = listOf(Chain(base.openAppPkgs.firstOrNull() ?: "", custom)))
            }
        } else {
            base
        }
        jump(entry)
    }

    /** 多级回退跳转：安装检查 → 链 → 拉起 App → 网页 */
    private fun jump(entry: Entry) {
        // 第 0 级：目标 App 一个都没装，直接提示去安装（跳到浏览器没有意义）
        val pkgs = (entry.openAppPkgs + entry.chains.map { it.pkg }).distinct()
        if (pkgs.none { isAppInstalled(it) }) {
            promptInstall(entry)
            return
        }
        // 第 1 级：逐条链、逐条 deeplink 尝试（setPackage 限定目标 App）
        for (chain in entry.chains) {
            for (uri in chain.uris) {
                if (tryOpen(uri, chain.pkg)) return
            }
        }
        // 第 2 级：直接拉起目标 App（支持多个候选包名，如正版/极速版）
        for (pkg in entry.openAppPkgs) {
            if (tryOpenApp(entry.title, pkg)) return
        }
        // 第 3 级：网页兜底——先试目标 App 内渲染，再退浏览器
        entry.webUri?.let { web ->
            for (chain in entry.chains) {
                if (tryOpen(web, chain.pkg)) return
            }
            if (tryOpen(web, null)) return
        }
        showDialog("暂时无法打开「${entry.title}」\n可长按按钮更新入口链接，或确认对应 App 已安装")
    }

    /** 目标 App 未安装：只提示，不跳浏览器也不跳商店 */
    private fun promptInstall(entry: Entry) {
        val appName = entry.title.removeSuffix("待取快递").removeSuffix("身份码")
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.not_installed_title, appName))
            .setMessage(R.string.not_installed_message)
            .setPositiveButton(R.string.got_it, null)
            .show()
    }

    private fun tryOpen(uri: String, pkg: String?): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        if (pkg != null) intent.setPackage(pkg)
        return try {
            startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        } catch (e: SecurityException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    private fun tryOpenApp(title: String, pkg: String): Boolean {
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        launch.addFlags(
            Intent.FLAG_ACTIVITY_CLEAR_TOP
                or Intent.FLAG_ACTIVITY_SINGLE_TOP
                or Intent.FLAG_ACTIVITY_NEW_TASK
        )
        return try {
            startActivity(launch)
            Toast.makeText(
                this,
                "${title}没有公开直达链接，已打开官方 App，请在 App 内查看",
                Toast.LENGTH_LONG
            ).show()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun showDialog(msg: String) {
        AlertDialog.Builder(this)
            .setTitle("无法打开")
            .setMessage(msg)
            .setPositiveButton("知道了", null)
            .show()
    }

    // ---------- 自定义入口链接（仅存本机） ----------

    /** 「关于」弹窗：展示说明文字，URL 自动可点击；附入口体检入口 */
    private fun showAbout() {
        val tv = TextView(this).apply {
            text = getString(R.string.about_text)
            textSize = 14f
            setLineSpacing(4f, 1f)
            setPadding(48, 32, 48, 16)
            movementMethod = LinkMovementMethod.getInstance()
            Linkify.addLinks(this, Linkify.WEB_URLS)
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.about_title))
            .setView(scroll)
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.diagnostics) { _, _ -> showDiagnostics() }
            .setNegativeButton(R.string.custom_manager_title) { _, _ -> showCustomManager() }
            .show()
    }

    /**
     * 入口体检：逐条检测每条 deeplink 在当前手机上是否有页面响应。
     * 结果可选中复制或截图发给作者，用于远程定位失效链接。
     */
    private fun showDiagnostics() {
        val sb = StringBuilder()
        sb.appendLine("设备: Android ${android.os.Build.VERSION.RELEASE} (${android.os.Build.MODEL})")
        sb.appendLine("App 版本: ${BuildConfig.VERSION_NAME}")
        sb.appendLine()
        for (card in allCards()) {
            sb.appendLine("【${card.title}】")
            for (chain in card.entry.chains) {
                val installed = isAppInstalled(chain.pkg)
                sb.appendLine(" 目标App ${if (installed) "✓已安装" else "✗未安装"} (${chain.pkg})")
                for (uri in chain.uris) {
                    val ok = installed && canResolve(uri, chain.pkg)
                    sb.appendLine("  ${if (ok) "✓可用" else "✗无响应"} ${shortUri(uri)}")
                }
            }
            sb.appendLine()
        }
        sb.appendLine("✗无响应 = 该链接在当前版本上没有页面处理（未安装或链接已失效）")
        sb.append("长按对应按钮可更新链接；截图发给作者可远程修复")
        val tv = TextView(this).apply {
            text = sb.toString()
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(40, 24, 40, 8)
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this)
            .setTitle("入口体检")
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun shortUri(uri: String): String =
        if (uri.length <= 60) uri else uri.substring(0, 60) + "..."

    private fun isAppInstalled(pkg: String): Boolean = try {
        packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: Exception) {
        false
    }

    private fun canResolve(uri: String, pkg: String): Boolean = try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        if (pkg != null) intent.setPackage(pkg)
        packageManager.queryIntentActivities(intent, 0).isNotEmpty()
    } catch (e: Exception) {
        false
    }

    private fun loadCustomUris(key: String): List<String> =
        prefs.getString(key, null)
            ?.split("\n")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

    /** 长按按钮：编辑该入口的 deeplink 列表，每行一条，按顺序尝试 */
    private fun showEditDialog(key: String) {
        val base = ENTRIES.getValue(key)
        val current = loadCustomUris(key).ifEmpty { base.chains.firstOrNull()?.uris ?: emptyList() }
        val input = EditText(this).apply {
            setText(current.joinToString("\n"))
            setSingleLine(false)
            minLines = 4
            gravity = Gravity.TOP
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("编辑「${base.title}」入口")
            .setMessage(
                "每行一条 deeplink，按顺序尝试。\n" +
                    "目标 App 更新后链接失效时，用「开发者助手」App 查看新链接后填到这里即可。\n" +
                    "选择「恢复默认」将清除自定义内容。"
            )
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val lines = input.text.toString()
                    .split("\n")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                prefs.edit().putString(key, lines.joinToString("\n")).apply()
                Toast.makeText(
                    this,
                    if (lines.isEmpty()) "已清空，将使用内置默认链接" else "已保存 ${lines.size} 条自定义链接",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNeutralButton("恢复默认") { _, _ ->
                prefs.edit().remove(key).apply()
                Toast.makeText(this, "已恢复内置默认链接", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------- 统一卡片模型：内置卡 + 自定义卡 ----------

    /** iconKey 找不到时回退到拼多多图标，避免自定义数据损坏导致渲染崩溃 */
    private fun metaFor(iconKey: String): ItemMeta =
        itemMeta[iconKey]
            ?: itemMeta[KEY_PDD_PENDING]
            ?: ItemMeta(
                R.string.short_pdd_pending,
                R.string.desc_pdd_pending,
                R.drawable.ic_pdd,
                R.color.tile_pdd_pending
            )

    private fun builtinCards(): List<CardModel> {
        val result = mutableListOf<CardModel>()
        groups.forEach { (groupKey, def) ->
            def.defaultItems.forEach itemLoop@ { key ->
                val entry = ENTRIES[key] ?: return@itemLoop
                val meta = itemMeta[key] ?: return@itemLoop
                result.add(
                    CardModel(
                        key = key,
                        title = getString(meta.titleRes),
                        desc = getString(meta.descRes),
                        iconKey = key,
                        group = groupKey,
                        entry = entry,
                        custom = false
                    )
                )
            }
        }
        return result
    }

    private fun customCards(): List<CardModel> {
        val raw = prefs.getString(PREF_CUSTOM_CARDS, null)
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            val result = mutableListOf<CardModel>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                cardFromJson(obj)?.let { result.add(it) }
            }
            result
        } catch (e: Exception) {
            // 数据损坏时退回空列表，首页仍可正常显示内置卡片
            emptyList()
        }
    }

    private fun allCards(): List<CardModel> = builtinCards() + customCards()

    private fun cardsByKey(): Map<String, CardModel> = allCards().associateBy { it.key }

    private fun cardFromJson(obj: JSONObject): CardModel? {
        val key = obj.optString("key")
        if (!key.startsWith(CUSTOM_KEY_PREFIX)) return null

        val group = obj.optString("group", GROUP_CODE)
            .takeIf { groups.containsKey(it) } ?: GROUP_CODE

        val chains = mutableListOf<Chain>()
        val chainsJson = obj.optJSONArray("chains")
        if (chainsJson != null) {
            for (i in 0 until chainsJson.length()) {
                val chainJson = chainsJson.optJSONObject(i) ?: continue
                val pkg = chainJson.optString("pkg")
                val uris = mutableListOf<String>()
                val urisJson = chainJson.optJSONArray("uris")
                if (urisJson != null) {
                    for (j in 0 until urisJson.length()) {
                        val uri = urisJson.optString(j)
                        if (uri.isNotEmpty()) uris.add(uri)
                    }
                }
                if (pkg.isNotEmpty() || uris.isNotEmpty()) {
                    chains.add(Chain(pkg, uris))
                }
            }
        }

        val openAppPkgs = mutableListOf<String>()
        val pkgsJson = obj.optJSONArray("openAppPkgs")
        if (pkgsJson != null) {
            for (i in 0 until pkgsJson.length()) {
                val pkg = pkgsJson.optString(i)
                if (pkg.isNotEmpty()) openAppPkgs.add(pkg)
            }
        }

        val title = obj.optString("title")
        val desc = obj.optString("desc")
        val iconKey = obj.optString("iconKey").ifEmpty { KEY_PDD_PENDING }
        val webUri = obj.optString("webUri").takeIf { it.isNotEmpty() }
        val entry = Entry(
            title = title,
            chains = chains,
            openAppPkgs = openAppPkgs,
            webUri = webUri
        )
        return CardModel(
            key = key,
            title = title,
            desc = desc,
            iconKey = iconKey,
            group = group,
            entry = entry,
            custom = true
        )
    }

    private fun cardToJson(card: CardModel): JSONObject {
        val obj = JSONObject()
        obj.put("key", card.key)
        obj.put("title", card.title)
        obj.put("desc", card.desc)
        obj.put("iconKey", card.iconKey)
        obj.put("group", card.group)
        obj.put("webUri", card.entry.webUri ?: "")
        val chains = JSONArray()
        card.entry.chains.forEach { chain ->
            val chainJson = JSONObject()
            chainJson.put("pkg", chain.pkg)
            chainJson.put("uris", JSONArray(chain.uris))
            chains.put(chainJson)
        }
        obj.put("chains", chains)
        obj.put("openAppPkgs", JSONArray(card.entry.openAppPkgs))
        return obj
    }

    private fun saveCustomCards(cards: List<CardModel>) {
        val array = JSONArray()
        cards.forEach { array.put(cardToJson(it)) }
        prefs.edit().putString(PREF_CUSTOM_CARDS, array.toString()).apply()
    }

    private fun upsertCustomCard(card: CardModel) {
        val cards = customCards().toMutableList()
        val index = cards.indexOfFirst { it.key == card.key }
        if (index >= 0) cards[index] = card else cards.add(card)
        saveCustomCards(cards)
    }

    /** 时间戳 key，冲突时加后缀，避免同一毫秒内连续复制产生重复 key */
    private fun newCustomKey(used: Set<String>): String {
        var suffix = 0
        while (true) {
            val base = CUSTOM_KEY_PREFIX + System.currentTimeMillis()
            val key = if (suffix == 0) base else "${base}_$suffix"
            if (key !in used) return key
            suffix++
        }
    }

    private fun newCustomKey(): String = newCustomKey(allCards().map { it.key }.toSet())

    /** 复制任意卡片为自定义卡：内置链原样深拷贝，自定义卡则沿用其 iconKey */
    private fun newCustomFrom(source: CardModel) {
        val card = CardModel(
            key = newCustomKey(),
            title = source.title + " 副本",
            desc = source.desc,
            iconKey = source.iconKey,
            group = source.group,
            entry = source.entry.copy(
                chains = source.entry.chains.map { Chain(it.pkg, it.uris.toList()) },
                openAppPkgs = source.entry.openAppPkgs.toList(),
                webUri = source.entry.webUri
            ),
            custom = true
        )
        saveCustomCards(customCards() + card)
        appendToSavedOrder(card)
        buildHome()
        // 复制后立即让用户改名，避免多张「副本」难以区分
        showCustomEditDialog(card)
    }

    /** 以本组第一个内置卡为模板新建空白自定义卡 */
    private fun createBlankCustom(groupKey: String) {
        val templateKey = groups[groupKey]?.defaultItems?.firstOrNull()
        val template = templateKey?.let { ENTRIES[it] }
        val entry = template?.copy(
            title = getString(R.string.custom_entry_title),
            chains = emptyList(),
            webUri = null
        ) ?: Entry(getString(R.string.custom_entry_title), chains = emptyList())
        val card = CardModel(
            key = newCustomKey(),
            title = getString(R.string.custom_entry_title),
            desc = "",
            iconKey = templateKey ?: KEY_PDD_PENDING,
            group = groupKey,
            entry = entry,
            custom = true
        )
        saveCustomCards(customCards() + card)
        appendToSavedOrder(card)
        buildHome()
        showCustomEditDialog(card)
    }

    /** 只有在用户已经保存过顺序时才需要手动追加；否则 currentItemOrder 会自动补到末尾 */
    private fun appendToSavedOrder(card: CardModel) {
        val prefKey = PREF_ORDER_ITEMS + card.group
        val saved = prefs.getString(prefKey, null) ?: return
        val keys = saved.split(",").filter { it.isNotEmpty() }.toMutableList()
        if (card.key !in keys) {
            keys.add(card.key)
            prefs.edit().putString(prefKey, keys.joinToString(",")).apply()
        }
    }

    // ---------- 长按菜单、自定义卡编辑与删除 ----------

    private fun showCardMenu(card: CardModel) {
        val actions = if (card.custom) {
            arrayOf(
                getString(R.string.menu_edit_card),
                getString(R.string.menu_copy_custom),
                getString(R.string.menu_delete_custom)
            )
        } else {
            arrayOf(
                getString(R.string.menu_edit_links),
                getString(R.string.menu_copy_custom)
            )
        }
        AlertDialog.Builder(this)
            .setTitle(card.title)
            .setItems(actions) { _, which ->
                if (card.custom) {
                    when (which) {
                        0 -> showCustomEditDialog(card)
                        1 -> newCustomFrom(card)
                        2 -> confirmDeleteCustom(card)
                    }
                } else {
                    when (which) {
                        0 -> showEditDialog(card.key)
                        1 -> newCustomFrom(card)
                    }
                }
            }
            .show()
    }

    private fun confirmDeleteCustom(card: CardModel) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.delete_confirm, card.title))
            .setPositiveButton(R.string.delete) { _, _ -> deleteCustomCard(card) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun deleteCustomCard(card: CardModel) {
        saveCustomCards(customCards().filter { it.key != card.key })

        // 级联清理，避免残留 key 继续影响隐藏状态与排序
        val hidden = hiddenKeys().toMutableSet()
        if (hidden.remove(card.key)) {
            prefs.edit().putString(PREF_HIDDEN, hidden.joinToString(",")).apply()
        }
        val orderKey = PREF_ORDER_ITEMS + card.group
        prefs.getString(orderKey, null)?.let { saved ->
            val remaining = saved.split(",")
                .filter { it.isNotEmpty() && it != card.key }
            prefs.edit().putString(orderKey, remaining.joinToString(",")).apply()
        }
        buildHome()
    }

    private fun showCustomEditDialog(card: CardModel) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val titleInput = EditText(this).apply {
            hint = getString(R.string.custom_title_hint)
            setText(card.title)
            setSingleLine(true)
            setSelection(text.length)
        }
        val descInput = EditText(this).apply {
            hint = getString(R.string.custom_desc_hint)
            setText(card.desc)
            setSingleLine(true)
        }
        val linkInput = EditText(this).apply {
            hint = getString(R.string.custom_link_hint)
            setText(card.entry.chains.flatMap { it.uris }.joinToString("\n"))
            setSingleLine(false)
            minLines = 4
            gravity = Gravity.TOP
        }
        val iconHint = TextView(this).apply {
            text = getString(R.string.custom_icon_hint)
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.text_tertiary))
            setPadding(0, dp(8), 0, 0)
        }
        container.addView(titleInput)
        container.addView(descInput)
        container.addView(linkInput)
        container.addView(iconHint)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.custom_edit_title)
            .setView(container)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = titleInput.text.toString().trim()
                if (title.isEmpty()) {
                    Toast.makeText(this, R.string.title_required, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val lines = linkInput.text.toString()
                    .split("\n")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                // 没有包名输入框：保留原链的 pkg；空白新建卡则用空 pkg 表示不限定包名
                val pkg = card.entry.chains.firstOrNull()?.pkg ?: ""
                val chains = if (lines.isEmpty()) emptyList() else listOf(Chain(pkg, lines))
                upsertCustomCard(
                    card.copy(
                        title = title,
                        desc = descInput.text.toString().trim(),
                        entry = card.entry.copy(title = title, chains = chains)
                    )
                )
                buildHome()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    // ---------- 自定义卡管理：列表、导出、导入 ----------

    private fun showCustomManager() {
        val cards = customCards()
        val listText = if (cards.isEmpty()) {
            getString(R.string.custom_none)
        } else {
            cards.joinToString("\n") { "· ${it.title}" }
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.custom_manager_title)
            .setMessage(listText)
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.export_clipboard) { _, _ -> exportCustomCards() }
            .setNegativeButton(R.string.import_clipboard) { _, _ -> importCustomCards() }
            .show()
    }

    private fun exportCustomCards() {
        if (customCards().isEmpty()) {
            Toast.makeText(this, R.string.export_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val json = prefs.getString(PREF_CUSTOM_CARDS, "[]") ?: "[]"
        val encoded = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("QuickJump custom cards", encoded))
        Toast.makeText(this, R.string.export_done, Toast.LENGTH_SHORT).show()
    }

    private fun importCustomCards() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip
            ?.getItemAt(0)
            ?.coerceToText(this)
            ?.toString()
            ?.trim()
        if (text.isNullOrEmpty()) {
            Toast.makeText(this, R.string.import_failed, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val decoded = Base64.decode(text, Base64.DEFAULT)
            val array = JSONArray(String(decoded, Charsets.UTF_8))
            val merged = customCards().toMutableList()
            val existingKeys = merged.map { it.key }.toMutableSet()
            val usedKeys = allCards().map { it.key }.toMutableSet()
            var imported = 0
            var skipped = 0
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i)
                if (obj == null) {
                    skipped++
                    continue
                }
                var key = obj.optString("key")
                if (!key.startsWith(CUSTOM_KEY_PREFIX)) {
                    key = newCustomKey(usedKeys)
                    obj.put("key", key)
                }
                if (key in existingKeys) {
                    // 与已有自定义卡重复：跳过，避免重复导入
                    skipped++
                    continue
                }
                if (key in usedKeys) {
                    key = newCustomKey(usedKeys)
                    obj.put("key", key)
                }
                val card = cardFromJson(obj)
                if (card == null) {
                    skipped++
                    continue
                }
                merged.add(card)
                existingKeys.add(card.key)
                usedKeys.add(card.key)
                imported++
            }
            saveCustomCards(merged)
            buildHome()
            Toast.makeText(
                this,
                getString(R.string.import_result, imported, skipped),
                Toast.LENGTH_SHORT
            ).show()
        } catch (e: Exception) {
            Toast.makeText(this, R.string.import_failed, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val PREFS_NAME = "entry_config"
        private const val EXTRA_TARGET = "jump_target"

        private const val KEY_CAINIAO = "cainiao"
        private const val KEY_TAOBAO = "taobao"
        private const val KEY_PDD = "pdd"
        private const val KEY_EXPRESS = "express"
        private const val KEY_PDD_PENDING = "pdd_pending"
        private const val KEY_DOUYIN = "douyin"
        private const val KEY_JD = "jd"
        private const val KEY_XHS = "xhs"
        private const val KEY_BILI = "bili"
        private const val KEY_KS = "ks"
        private const val KEY_DEWU = "dewu"
        private const val KEY_VIP = "vip"
        private const val KEY_TAOBAO_ORDERS = "taobao_orders"
        private const val KEY_CAINIAO_HOME = "cainiao_home"

        // 分组与排序（保存在本机）
        private const val GROUP_CODE = "code"
        private const val GROUP_PACKAGES = "packages"
        private const val PREF_ORDER_GROUPS = "order_groups"
        private const val PREF_ORDER_ITEMS = "order_items_"
        private const val PREF_HIDDEN = "hidden_items"
        private const val PREF_CUSTOM_CARDS = "custom_cards"
        private const val CUSTOM_KEY_PREFIX = "custom:"

        // 常用包名
        private const val PKG_DOUYIN = "com.ss.android.ugc.aweme"          // 抖音
        private const val PKG_DOUYIN_LITE = "com.ss.android.ugc.aweme.lite" // 抖音极速版

        // ⚠️ 内置默认入口链接，核对日期：2026-09~10。失效时可长按按钮临时改，或更新此处在打包。
        private val ENTRIES = mapOf(

            // 1) 菜鸟身份码：菜鸟裹裹「出库码」页（实测直达 identity_code.IdentityCodeActivity）
            KEY_CAINIAO to Entry(
                title = "菜鸟身份码",
                chains = listOf(
                    Chain(
                        pkg = "com.cainiao.wireless",
                        uris = listOf("cainiao://router/station_code")
                    )
                ),
                openAppPkgs = listOf("com.cainiao.wireless"),
                webUri = "https://market.m.taobao.com/app/cn-yz/multi-activity/authCode.html?bizEntry=ALIPAY_GUOGUO"
            ),

            // 2) 淘宝身份码：tbopen 壳链接打开淘宝内 H5 身份码页
            KEY_TAOBAO to Entry(
                title = "淘宝身份码",
                chains = listOf(
                    Chain(
                        pkg = "com.taobao.taobao",
                        uris = listOf(
                            "taobao://m.taobao.com/tbopen/index.html?h5Url=https%3A%2F%2Fpages-fast.m.taobao.com%2Fwow%2Fz%2Funiapp%2F1011717%2Flast-mile-fe%2Fend-collect-platform%2Fidentity-code%3Fx-ssr%3Dtrue",
                            "tbopen://m.taobao.com/tbopen/index.html?h5Url=https%3A%2F%2Fpages-fast.m.taobao.com%2Fwow%2Fz%2Funiapp%2F1011717%2Flast-mile-fe%2Fend-collect-platform%2Fidentity-code%3Fx-ssr%3Dtrue"
                        )
                    )
                ),
                webUri = "https://pages-fast.m.taobao.com/wow/z/uniapp/1011717/last-mile-fe/end-collect-platform/identity-code?x-ssr=true"
            ),

            // 3) 淘宝待取快递：淘宝内菜鸟包裹待取列表页（校园版页面）
            KEY_EXPRESS to Entry(
                title = "淘宝待取快递",
                chains = listOf(
                    Chain(
                        pkg = "com.taobao.taobao",
                        uris = listOf(
                            "taobao://m.taobao.com/tbopen/index.html?h5Url=https%3A%2F%2Fpages-fast.m.taobao.com%2Fwow%2Fz%2Funiapp%2F1100333%2Flast-mile-fe%2Fm-end-school-tab%2Fhome",
                            "tbopen://m.taobao.com/tbopen/index.html?h5Url=https%3A%2F%2Fpages-fast.m.taobao.com%2Fwow%2Fz%2Funiapp%2F1100333%2Flast-mile-fe%2Fm-end-school-tab%2Fhome"
                        )
                    )
                ),
                webUri = "https://pages-fast.m.taobao.com/wow/z/uniapp/1100333/last-mile-fe/m-end-school-tab/home"
            ),

            // 4) 拼多多身份码：多多驿站取件码页（tab=ID_CODE），多条降级参数
            KEY_PDD to Entry(
                title = "拼多多身份码",
                chains = listOf(
                    Chain(
                        pkg = "com.xunmeng.pinduoduo",
                        uris = listOf(
                            "pinduoduo://com.xunmeng.pinduoduo/mdkd/package?tab=ID_CODE&entry_source=11&refer_page_name=login&refer_page_sn=10169",
                            "pinduoduo://com.xunmeng.pinduoduo/mdkd/package?tab=ID_CODE&entry_source=11",
                            "pinduoduo://com.xunmeng.pinduoduo/mdkd/package"
                        )
                    )
                ),
                webUri = "https://m.pinduoduo.net/mdkd/package?entry_source=18&extra_params=from_wx_jump%3D1&p_channel=0"
            ),

            // 5) 拼多多待取快递：多多驿站包裹列表页（默认 tab）
            KEY_PDD_PENDING to Entry(
                title = "拼多多待取快递",
                chains = listOf(
                    Chain(
                        pkg = "com.xunmeng.pinduoduo",
                        uris = listOf("pinduoduo://com.xunmeng.pinduoduo/mdkd/package")
                    )
                ),
                openAppPkgs = listOf("com.xunmeng.pinduoduo"),
                webUri = "https://m.pinduoduo.net/mdkd/package?entry_source=18&extra_params=from_wx_jump%3D1&p_channel=0"
            ),

            // 6) 抖音待取快递：商城订单列表（可看待收货/物流）→ 钱包（我的快递入口）
            //    兼容正版抖音（snssdk1128）与抖音极速版（snssdk2329）
            KEY_DOUYIN to Entry(
                title = "抖音待取快递",
                chains = listOf(
                    Chain(
                        pkg = PKG_DOUYIN,
                        uris = listOf(
                            "snssdk1128://ecom_order_list",
                            "snssdk1128://wallet"
                        )
                    ),
                    Chain(
                        pkg = PKG_DOUYIN_LITE,
                        uris = listOf(
                            "snssdk2329://ecom_order_list",
                            "snssdk2329://wallet"
                        )
                    )
                ),
                openAppPkgs = listOf(PKG_DOUYIN, PKG_DOUYIN_LITE)
            ),

            // 7) 京东待取快递：京东订单列表（来自上游 df94cd7「新增京东入口」）
            KEY_JD to Entry(
                title = "京东待取快递",
                chains = listOf(
                    Chain(
                        pkg = "com.jingdong.app.mall",
                        uris = listOf(
                            "openjd://virtual?params=%7B%22category%22%3A%22jump%22%2C%22des%22%3A%22orderlist%22%7D"
                        )
                    )
                ),
                openAppPkgs = listOf("com.jingdong.app.mall"),
                webUri = "https://order.jd.com/center/list.action"
            ),

            // 8) 小红书待取快递：订单列表（深链来自 EidenLiu/pickup-code-launcher）
            KEY_XHS to Entry(
                title = "小红书待取快递",
                chains = listOf(
                    Chain(
                        pkg = "com.xingin.xhs",
                        uris = listOf("xhsdiscover://rn/lancer-order/order/list")
                    )
                ),
                openAppPkgs = listOf("com.xingin.xhs"),
                webUri = "https://www.xiaohongshu.com/"
            ),

            // 9) 哔哩哔哩待取快递：会员购订单页
            //    先用 https 在 App 内打开商城订单页，再退到 App 首页
            KEY_BILI to Entry(
                title = "哔哩哔哩待取快递",
                chains = listOf(
                    Chain(
                        pkg = "tv.danmaku.bili",
                        uris = listOf(
                            "bilibili://mall/order/list",
                            "bilibili://"
                        )
                    )
                ),
                openAppPkgs = listOf("tv.danmaku.bili"),
                webUri = "https://mall.bilibili.com/neul/index.html?page=box_me&noTitleBar=1"
            ),

            // 10) 快手待取快递：快手小店订单
            //     兼容正版快手（kwai）与快手极速版（ksnebula）
            KEY_KS to Entry(
                title = "快手待取快递",
                chains = listOf(
                    Chain(
                        pkg = "com.smile.gifmaker",
                        uris = listOf(
                            "kwai://webview?url=https%3A%2F%2Fapp.kwaixiaodian.com%2Fpage%2Fkwaishop-trade-order-list-app%3FlayoutType%3D4%26hyId%3DkwaishopOrder",
                            "kwai://merchanthome",
                            "kwai://mywallet",
                            "kwai://"
                        )
                    ),
                    Chain(
                        pkg = "com.kuaishou.nebula",
                        uris = listOf(
                            "ksnebula://webview?url=https%3A%2F%2Fapp.kwaixiaodian.com%2Fpage%2Fkwaishop-trade-order-list-app%3FlayoutType%3D4%26hyId%3DkwaishopOrder",
                            "ksnebula://merchanthome",
                            "ksnebula://mywallet",
                            "ksnebula://"
                        )
                    )
                ),
                openAppPkgs = listOf("com.smile.gifmaker", "com.kuaishou.nebula"),
                webUri = "https://app.kwaixiaodian.com/page/kwaishop-trade-order-list-app?layoutType=4&hyId=kwaishopOrder"
            ),

            // 11) 得物待取快递：买家订单列表（默认「全部」tab）
            KEY_DEWU to Entry(
                title = "得物待取快递",
                chains = listOf(
                    Chain(
                        pkg = "com.shizhuang.duapp",
                        uris = listOf("dewuapp://m.dewu.com/router/order/buyer/orderList?tabId=0")
                    )
                ),
                openAppPkgs = listOf("com.shizhuang.duapp"),
                webUri = "https://m.dewu.com/"
            ),

            // 12) 唯品会待取快递：订单列表
            KEY_VIP to Entry(
                title = "唯品会待取快递",
                chains = listOf(
                    Chain(
                        pkg = "com.achievo.vipshop",
                        uris = listOf("vipshop://showOrderList")
                    )
                ),
                openAppPkgs = listOf("com.achievo.vipshop"),
                webUri = "https://m.vip.com/"
            ),

            // 13) 淘宝订单：淘宝「我的订单」页非官方开放入口，App 大版本更新后可能失效；失效可长按改链。
            //     若 taobao://go/my_orders 在部分版本失效，会自动退到「直接拉起淘宝 App」，
            //     不再使用 tbopen H5 壳（H5 壳会顶掉原生订单页）。
            KEY_TAOBAO_ORDERS to Entry(
                title = "淘宝订单",
                chains = listOf(
                    Chain(
                        pkg = "com.taobao.taobao",
                        uris = listOf(
                            "taobao://go/my_orders",
                            "taobao://m.taobao.com/tbopen/index.html?h5Url=https%3A%2F%2Fh5.m.taobao.com%2Fawp%2Fmtb%2Folist.htm&action=ali.open.nav&module=h5&bootImage=0",
                            "https://h5.m.taobao.com/awp/mtb/olist.htm"
                        )
                    )
                ),
                openAppPkgs = listOf("com.taobao.taobao"),
                webUri = "https://h5.m.taobao.com/awp/mtb/olist.htm"
            ),

            // 14) 菜鸟首页：刻意不配深链——菜鸟 router 路径随版本多变，
            //     塞失效路径会误判为「未安装」，故直接拉起 App。
            KEY_CAINIAO_HOME to Entry(
                title = "菜鸟首页",
                chains = emptyList(),
                openAppPkgs = listOf("com.cainiao.wireless"),
                webUri = null
            )
        )
    }
}
