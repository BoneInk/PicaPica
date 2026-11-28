package com.boneink.picapica.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.boneink.picapica.AppContainer
import com.boneink.picapica.data.*
import com.boneink.picapica.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class Screen { ACCOUNTS, BLOCKING, SETTINGS, HOME, SEARCH, CATEGORIES, CATEGORY, RANKINGS, LIBRARY, PROFILE, EDIT_PROFILE, MY_COMMENTS, LOGIN, REGISTER, DETAIL, COMMENTS, READER }
enum class LibraryTab { DOWNLOADS, HISTORY, CLOUD }
data class BlockUndo(val before: ContentBlockRules, val after: ContentBlockRules, val message: String)
data class ReplyComposer(val comment: ComicComment, val comicId: String, val loading: Boolean = true, val allowed: Boolean = false, val error: String? = null)
data class ReaderChapter(val chapter: Chapter, val pages: List<PageImage>)
data class InlineRepliesState(
    val expanded: Boolean = false, val loading: Boolean = false, val loaded: Boolean = false,
    val items: List<ComicComment> = emptyList(), val page: Int = 1, val pages: Int = 1,
    val total: Int = 0, val error: String? = null,
)
data class UiState(
    val captchaImage: ByteArray? = null,
    val captchaLoading: Boolean = false,
    val captchaError: String? = null,
    val blockUndo: BlockUndo? = null,
    val replyComposer: ReplyComposer? = null,
    val inlineReplySending: Boolean = false,
    val blockRules: ContentBlockRules = ContentBlockRules(),
    val knownComics: Map<String, Comic> = emptyMap(),
    val revealedComics: Set<String> = emptySet(),
    val inlineReplies: Map<String, InlineRepliesState> = emptyMap(),
    val preferences: AppPreferences = AppPreferences(),
    val clearingCache: Boolean = false,
    val selfProfile: UserProfile? = null,
    val registeredAccount: String? = null,
    val registrationCodeSending: Boolean = false, val registrationCodeRetryAt: Long = 0,
    val registrationCodeError: String? = null,
    val profileLoading: Boolean = false, val profileError: String? = null,
    val checkIn: DailyCheckIn? = null,
    val checkInLoading: Boolean = false, val checkInBusy: Boolean = false, val checkInError: String? = null,
    val siteSwitching: Boolean = false, val siteError: String? = null, val connectedSite: String = "",
    val myComments: List<RecentComment> = emptyList(),
    val myCommentPage: Int = 1, val myCommentPages: Int = 1, val myCommentTotal: Int = 0,
    val myCommentsLoading: Boolean = false, val myCommentsError: String? = null,
    val viewedUser: UserProfile? = null, val avatarPreview: UserProfile? = null,
    val readingMode: ReadingMode = ReadingMode.VERTICAL,
    val chapterSort: ChapterSort = ChapterSort.ASCENDING,
    val comments: List<ComicComment> = emptyList(),
    val pinnedComments: List<ComicComment> = emptyList(),
    val commentPage: Int = 1, val commentPages: Int = 1, val commentTotal: Int = 0,
    val commentLoading: Boolean = false, val commentSending: Boolean = false,
    val commentError: String? = null, val commentSent: Int = 0,
    val replyParent: ComicComment? = null,
    val replies: List<ComicComment> = emptyList(),
    val replyPage: Int = 1, val replyPages: Int = 1,
    val commentLikeBusy: Set<String> = emptySet(),
    val commentDrafts: Map<String, String> = emptyMap(),
    val historyCommentId: String? = null,
    val isOfficialDiscussion: Boolean = false,
    val commentContextReady: Boolean = true,
    val replyUnavailable: Boolean = false,
    val screen: Screen = Screen.HOME,
    val signedIn: Boolean = false,
    val name: String = "PicaPica 读者",
    val loading: Boolean = false,
    val error: String? = null,
    val errorDetails: String? = null,
    val notice: String? = null,
    val query: String = "",
    val searchSort: SearchSort = SearchSort.NEWEST,
    val searchCategories: Set<String> = emptySet(),
    val searchSubmitted: Boolean = false,
    val results: List<Comic> = emptyList(),
    val currentPage: Int = 1,
    val totalPages: Int = 1,
    val home: List<Comic> = emptyList(),
    val homeFeed: HomeFeed? = null,
    val selectedHomeSection: HomeSection? = null,
    val homePage: Int = 1, val homePages: Int = 1,
    val categories: List<ComicCategory> = emptyList(),
    val categoriesLoading: Boolean = false,
    val categoriesError: String? = null,
    val selectedCategory: ComicCategory? = null,
    val categorySort: ComicSort = ComicSort.UPDATED,
    val categoryComics: List<Comic> = emptyList(),
    val categoryPage: Int = 1,
    val categoryPages: Int = 1,
    val rankingPeriod: RankingPeriod = RankingPeriod.DAY,
    val ranking: List<Comic> = emptyList(),
    val libraryTab: LibraryTab = LibraryTab.DOWNLOADS,
    val favourites: List<Comic> = emptyList(),
    val favouriteSort: ComicSort = ComicSort.UPDATED,
    val favouritePage: Int = 1,
    val favouritePages: Int = 1,
    val comic: Comic? = null,
    val requestedComicId: String? = null,
    val chapters: List<Chapter> = emptyList(),
    val lastRead: ReadingProgress? = null,
    val chapterProgress: Map<Int, ChapterReadingProgress> = emptyMap(),
    val chapter: Chapter? = null,
    val images: List<PageImage> = emptyList(),
    val readerChapters: List<ReaderChapter> = emptyList(),
    val readerSessionId: Long = 0,
    val nextChapterLoading: Boolean = false,
    val nextChapterError: String? = null,
    val initialPage: Int = 0,
    val offline: Boolean = false,
    val downloads: List<DownloadRecord> = emptyList(),
    val recent: List<Comic> = emptyList(),
)

fun UiState.visibleComics(comics: List<Comic>): List<Comic> = comics.map { it.withKnownMetadata(knownComics[it.id]) }.filterNot(blockRules::blocks)
fun UiState.detailBlocked(): Boolean = comic?.let { it.id !in revealedComics && blockRules.blocks(it) } ?: false
internal fun UiState.nextReaderChapter(): Chapter? {
    val tail = readerChapters.lastOrNull()?.chapter ?: return null
    return chapters.firstOrNull { it.order > tail.order }
}

class PicaViewModel(val container: AppContainer, private val onAccountSwitch: () -> Unit = {}) : ViewModel() {
    val repo = container.repo
    val account = container.accounts.active.value
    private val downloads = com.boneink.picapica.download.DownloadScheduler(container.appContext, repo)
    val source get() = repo.config.kind
    val capabilities get() = repo.api.capabilities
    private var captchaJob: Job? = null
    fun switchAccount(id: String) {
        if (id == account.id) { tab(if (repo.signedIn.value) Screen.PROFILE else Screen.LOGIN); return }
        onAccountSwitch() // Dispose the old account ViewModel and cancel all in-flight UI requests first.
        container.accounts.select(id)
    }
    fun addAccount(source: SourceKind) {
        if (container.accounts.accounts.value.size >= 20) { mutable.update { it.copy(notice = "最多保存 20 个账号") }; return }
        switchAccount(container.accounts.add(source).id)
    }
    fun loadCaptcha() {
        if (source != SourceKind.XIANGXIANG) return
        captchaJob?.cancel()
        captchaJob = viewModelScope.launch {
            mutable.update { it.copy(captchaLoading = true, captchaError = null, captchaImage = null) }
            try { val data = withContext(Dispatchers.IO) { repo.api.captcha() }; mutable.update { it.copy(captchaImage = data) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutable.update { it.copy(captchaError = (e as? PicaException)?.message ?: "验证码加载失败，请重试") } }
            finally { if (isActive) mutable.update { it.copy(captchaLoading = false) } }
        }
    }
    private val mutable = MutableStateFlow(UiState(signedIn = repo.signedIn.value, preferences = container.settings.values.value,
        readingMode = container.readerSettings.mode.value, chapterSort = container.readerSettings.chapterSort.value))
    val state = mutable.asStateFlow()
    private var replyComposerJob: Job? = null
    private val inlineJobs = mutableMapOf<String, Job>()
    private var profileJob: Job? = null
    private var myCommentsJob: Job? = null
    private var checkInStatusJob: Job? = null
    private data class ReplyFrame(val parent: ComicComment?, val replies: List<ComicComment>, val page: Int, val pages: Int, val unavailable: Boolean)
    private val replyBack = mutableListOf<ReplyFrame>()
    private var commentJob: Job? = null
    private var loadingJob: Job? = null
    private var categoriesJob: Job? = null
    private var progressSaveJob: Job? = null
    private var nextChapterJob: Job? = null
    private val back = mutableListOf<Screen>()

    init {
        viewModelScope.launch { container.blocking.rules.collect { value -> mutable.update { it.copy(blockRules = value, revealedComics = emptySet()) } } }
        viewModelScope.launch { repo.dao.comics(repo.config.key).collect { rows -> mutable.update { it.copy(knownComics = rows.associate { row -> row.remoteId to row.comic() }) } } }
        viewModelScope.launch { container.settings.values.collect { value ->
            if (!value.autoLoadNextChapter) cancelNextChapter()
            mutable.update { it.copy(preferences = value) }
        } }
        viewModelScope.launch { container.readerSettings.mode.collect { mode -> mutable.update { it.copy(readingMode = mode) } } }
        viewModelScope.launch { container.readerSettings.chapterSort.collect { sort -> mutable.update { it.copy(chapterSort = sort) } } }
        // Once per process, repair covers of existing completed downloads without polling or changing their state.
        viewModelScope.launch(Dispatchers.IO) {
            repo.downloads.first().filter { it.state == DownloadRecord.COMPLETE }.map { it.coverUrl }.distinct().forEach { url ->
                try { repo.files.cacheCover(url); repo.dao.clearCoverWarning(url) } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Retry on next launch or explicit repair. */ }
            }
        }
        viewModelScope.launch { repo.signedIn.collect { value ->
            mutable.update { if (value) it.copy(signedIn = true) else it.copy(signedIn = false, screen = if (it.screen == Screen.EDIT_PROFILE) Screen.LOGIN else it.screen, selfProfile = null, myComments = emptyList(),
                myCommentPage = 1, myCommentPages = 1, myCommentTotal = 0, myCommentsLoading = false, myCommentsError = null, commentDrafts = emptyMap(), inlineReplies = emptyMap(), replyComposer = null, inlineReplySending = false) }
        } }
        viewModelScope.launch { repo.selfProfile.collect { user -> mutable.update { it.copy(selfProfile = user) } } }
        viewModelScope.launch { repo.displayName.collect { value -> mutable.update { it.copy(name = value) } } }
        viewModelScope.launch { repo.downloads.collect { rows -> mutable.update { it.copy(downloads = rows) } } }
        viewModelScope.launch { repo.recent.collect { rows -> mutable.update { it.copy(recent = rows.map(ComicRecord::comic)) } } }
        viewModelScope.launch {
            state.map { it.comic?.id }.distinctUntilChanged().collectLatest { id ->
                mutable.update { it.copy(lastRead = null, chapterProgress = emptyMap()) }
                if (id != null) {
                    val key = repo.config.comicKey(id)
                    combine(repo.dao.observeProgress(key), repo.dao.chapterProgress(key)) { last, chapters -> last to chapters }
                        .collect { (last, chapters) -> mutable.update { if (it.comic?.id == id) it.copy(lastRead = last,
                            chapterProgress = chapters.associateBy(ChapterReadingProgress::chapterOrder)) else it } }
                }
            }
        }
        if (repo.signedIn.value) loadHome()
    }

    fun tab(screen: Screen) {
        if (state.value.screen == Screen.READER) cancelNextChapter()
        cancelProfileLoads()
        commentJob?.cancel()
        loadingJob?.cancel()
        back.clear()
        mutable.update { it.copy(screen = screen, error = null, loading = false, viewedUser = null, avatarPreview = null) }
        if (screen == Screen.PROFILE && repo.signedIn.value) { loadSelfProfile(); if (capabilities.recentComments) loadMyComments() }
        if (screen == Screen.HOME && repo.signedIn.value && state.value.home.isEmpty() && state.value.homeFeed == null) loadHome()
        if (screen == Screen.CATEGORIES && state.value.categories.isEmpty()) loadCategories()
        if (screen == Screen.RANKINGS && state.value.ranking.isEmpty()) loadRanking()
        if (screen == Screen.LIBRARY && state.value.libraryTab == LibraryTab.CLOUD) loadFavourites()
    }
    fun navigate(screen: Screen) {
        if (state.value.screen == Screen.READER && screen != Screen.READER) cancelNextChapter()
        cancelProfileLoads()
        if (state.value.screen != screen) back += state.value.screen
        loadingJob?.cancel()
        mutable.update { it.copy(screen = screen, error = null, loading = false, viewedUser = null, avatarPreview = null) }
    }
    fun goBack() {
        if (state.value.loading && state.value.screen in setOf(Screen.REGISTER, Screen.EDIT_PROFILE)) return
        if (state.value.avatarPreview != null) { closeAvatar(); return }
        if (state.value.viewedUser != null) { closeUserDetails(); return }
        cancelProfileLoads()
        if (state.value.screen == Screen.COMMENTS && replyBack.isNotEmpty()) {
            commentJob?.cancel()
            val frame = replyBack.removeAt(replyBack.lastIndex)
            mutable.update { it.copy(replyParent = frame.parent, replies = frame.replies, replyPage = frame.page, replyPages = frame.pages,
                replyUnavailable = frame.unavailable, commentLoading = false, commentError = null) }
            return
        }
        val returningToComments = state.value.screen == Screen.DETAIL && back.lastOrNull() == Screen.COMMENTS
        if (!returningToComments) commentJob?.cancel()
        loadingJob?.cancel()
        if (state.value.screen == Screen.READER) cancelNextChapter()
        val dest = back.removeLastOrNull() ?: Screen.HOME
        mutable.update { it.copy(screen = dest, error = null, loading = false) }
        if (dest == Screen.LIBRARY && state.value.libraryTab == LibraryTab.CLOUD && repo.signedIn.value) loadFavourites()
    }
    fun clearNotice() { mutable.update { it.copy(notice = null, blockUndo = null) } }
    fun quickBlockComic(comic: Comic) = quickBlock("已屏蔽这部作品") { it.copy(comics = it.comics + (comic.id to comic.title)) }
    fun quickBlockTag(tag: String) = quickBlock("已屏蔽标签：$tag") { if (it.tags.any { label -> normalizeLabel(label) == normalizeLabel(tag) }) it else it.copy(tags = it.tags + tag) }
    fun quickBlockCategory(category: String) {
        if (category != OfficialDiscussion.category.title) quickBlock("已屏蔽分类：$category") { if (it.categories.any { label -> normalizeLabel(label) == normalizeLabel(category) }) it else it.copy(categories = it.categories + category) }
    }
    private fun quickBlock(message: String, transform: (ContentBlockRules) -> ContentBlockRules) {
        val before = container.blocking.rules.value
        val proposed = transform(before).copy(enabled = true)
        if (proposed.comics.size > 2000 || proposed.tags.size > 200 || proposed.categories.size > 200) {
            mutable.update { it.copy(notice = "屏蔽规则已达上限，请先清理规则", blockUndo = null) }; return
        }
        container.blocking.update { proposed }
        val after = container.blocking.rules.value
        mutable.update { it.copy(notice = message, blockUndo = BlockUndo(before, after, message)) }
    }
    fun undoQuickBlock(undo: BlockUndo) {
        if (container.blocking.rules.value == undo.after) container.blocking.update { undo.before }
        mutable.update { it.copy(notice = null, blockUndo = null) }
    }
    fun openRankings() { navigate(Screen.RANKINGS); loadRanking() }

    private fun work(block: suspend () -> Unit) {
        loadingJob?.cancel()
        loadingJob = viewModelScope.launch {
            mutable.update { it.copy(loading = true, error = null, errorDetails = null) }
            try { withContext(Dispatchers.IO) { block() } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed(e) }
            finally { if (isActive) mutable.update { it.copy(loading = false) } }
        }
    }
    private fun failed(e: Exception) {
        if (e is PicaException && e.kind == PicaException.Kind.AUTH) repo.invalidateSession()
        mutable.update { it.copy(errorDetails = (e as? PicaException)?.safeDetails(), error = when (e) {
            is PicaException -> e.message
            is java.io.IOException -> "网络连接中断，请重试"
            is IllegalStateException, is IllegalArgumentException -> e.message?.take(120) ?: "操作失败，请重试"
            else -> "数据暂时无法读取，请重试"
        }) }
    }
    fun login(account: String, password: String, captcha: String = "") = work {
        try { repo.login(account, password, captcha) }
        catch (e: PicaException) { if (source == SourceKind.XIANGXIANG) loadCaptcha(); throw e }
        container.accounts.rename(this.account.id, repo.selfProfile.value?.name ?: account.trim())
        back.clear()
        mutable.update { it.copy(screen = Screen.HOME, error = null, notice = null, home = emptyList()) }
        if (capabilities.homepage) {
            val feed = repo.api.homepage()
            mutable.update { it.copy(homeFeed = feed) }
        } else {
            val values = repo.home()
            mutable.update { it.copy(home = values.items, homePage = values.page, homePages = values.pages) }
        }
    }
    fun register(form: Registration) {
        if (state.value.loading) return
        work {
            repo.api.register(form)
            if (back.lastOrNull() == Screen.LOGIN) back.removeLastOrNull()
            mutable.update { it.copy(screen = Screen.LOGIN, registeredAccount = form.account.trim(), error = null, notice = "账号已创建，请登录") }
        }
    }
    fun requestRegistrationCode(email: String) {
        if (state.value.registrationCodeSending || state.value.registrationCodeRetryAt > android.os.SystemClock.elapsedRealtime()) return
        try { XiangxiangRegistration.validateEmail(email) }
        catch (e: IllegalArgumentException) { mutable.update { it.copy(registrationCodeError = e.message) }; return }
        mutable.update { it.copy(registrationCodeSending = true, registrationCodeError = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { repo.api.requestRegistrationCode(email) }
                mutable.update { it.copy(registrationCodeRetryAt = android.os.SystemClock.elapsedRealtime() + 60_000, notice = "验证码已发送，请查看邮箱") }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutable.update { it.copy(registrationCodeError = (e as? PicaException)?.message ?: "验证码发送结果尚未确认，请稍后重试",
                registrationCodeRetryAt = if (e is PicaException && e.kind == PicaException.Kind.CREDENTIALS) 0 else android.os.SystemClock.elapsedRealtime() + 60_000) } }
            finally { mutable.update { it.copy(registrationCodeSending = false) } }
        }
    }
    fun registerXiangxiang(form: XiangxiangRegistration) {
        if (state.value.loading || state.value.registrationCodeSending) return
        work {
            form.validate()
            try { repo.api.registerXiangxiang(form) }
            catch (e: Exception) {
                loadCaptcha()
                if (e is PicaException && e.kind in setOf(PicaException.Kind.NETWORK, PicaException.Kind.SERVICE))
                    throw PicaException(e.kind, "注册结果尚未确认，可先尝试登录，或稍后重新提交")
                throw e
            }
            if (back.lastOrNull() == Screen.LOGIN) back.removeLastOrNull()
            mutable.update { it.copy(screen = Screen.LOGIN, registeredAccount = form.account.trim(), error = null, notice = "账号已创建，请登录") }
            loadCaptcha()
        }
    }
    fun editProfile() {
        if (!repo.signedIn.value || state.value.selfProfile == null || !capabilities.editProfile) return
        navigate(Screen.EDIT_PROFILE)
    }
    fun saveProfile(slogan: String, avatar: AvatarUpload?) {
        if (state.value.loading || !repo.signedIn.value) return
        val previous = state.value.selfProfile ?: return
        work {
            if (avatar != null) repo.updateAvatar(avatar)
            if (capabilities.editSlogan && slogan.trim() != previous.slogan) repo.updateSlogan(slogan)
            back.removeLastOrNull()
            mutable.update { it.copy(screen = Screen.PROFILE, error = null, notice = "个人资料已保存") }
            loadMyComments()
        }
    }
    fun loadHome() = loadHomePage(false)
    fun loadHomePage(more: Boolean) {
        if (more && state.value.loading) return
        val page = if (more) state.value.homePage + 1 else 1
        work {
            if (capabilities.homepage) {
                val feed = repo.api.homepage()
                mutable.update { it.copy(homeFeed = feed, home = emptyList(), homePage = 1, homePages = 1) }
                return@work
            }
            val values = repo.home(page)
            mutable.update { it.copy(home = (if (more) it.home + values.items else values.items).distinctBy(Comic::id), homePage = values.page, homePages = values.pages) }
        }
    }
    private fun requireLogin(): Boolean {
        if (repo.signedIn.value) return true
        navigate(Screen.LOGIN)
        return false
    }
    fun loadCategories() {
        if (!requireLogin()) return
        categoriesJob?.cancel()
        val official = if (capabilities.officialDiscussion) listOf(OfficialDiscussion.category) else emptyList()
        if (state.value.categories.isEmpty()) mutable.update { it.copy(categories = official) }
        mutable.update { it.copy(categoriesLoading = true, categoriesError = null) }
        categoriesJob = viewModelScope.launch {
            try {
                val values = withContext(Dispatchers.IO) { repo.api.categories() }
                mutable.update { it.copy(categories = official + values.filterNot { c -> c.id == OfficialDiscussion.category.id || c.title == OfficialDiscussion.category.title }) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is PicaException && e.kind == PicaException.Kind.AUTH) repo.invalidateSession()
                mutable.update { it.copy(categoriesError = (e as? PicaException)?.message ?: "分类暂时无法加载，请重试") }
            } finally { if (isActive) mutable.update { it.copy(categoriesLoading = false) } }
        }
    }
    fun showCategory(category: ComicCategory) {
        if (!requireLogin()) return
        if (category.id == OfficialDiscussion.category.id) { openOfficialDiscussion(); return }
        navigate(Screen.CATEGORY)
        mutable.update { it.copy(selectedHomeSection = null, selectedCategory = category, categoryComics = emptyList(), categoryPage = 1, categoryPages = 1) }
        loadCategory()
    }
    fun openHomeSection(section: HomeSection) {
        if (!requireLogin()) return
        navigate(Screen.CATEGORY)
        mutable.update { it.copy(selectedHomeSection = section, selectedCategory = ComicCategory("home-${section.key}", section.title), categoryComics = emptyList(), categoryPage = 1, categoryPages = 1) }
        loadCategory()
    }
    fun loadCategory(sort: ComicSort = state.value.categorySort, more: Boolean = false) {
        val category = state.value.selectedCategory ?: return
        if (!requireLogin() || more && state.value.loading) return
        val page = if (more) state.value.categoryPage + 1 else 1
        mutable.update { it.copy(categorySort = sort, categoryComics = if (more) it.categoryComics else emptyList()) }
        val section = state.value.selectedHomeSection
        work { val values = if (section != null) repo.api.homeSection(section.key, page) else repo.api.category(category.title, sort, page)
            mutable.update { it.copy(categoryComics = (if (more) it.categoryComics + values.items else values.items).distinctBy(Comic::id), categoryPage = values.page, categoryPages = values.pages) } }
    }
    fun loadRanking(period: RankingPeriod = state.value.rankingPeriod) {
        if (!requireLogin()) return
        mutable.update { it.copy(rankingPeriod = period, ranking = if (period == it.rankingPeriod) it.ranking else emptyList()) }
        work { val values = repo.api.ranking(period); mutable.update { it.copy(ranking = values) } }
    }
    fun selectLibraryTab(tab: LibraryTab) {
        loadingJob?.cancel()
        mutable.update { it.copy(libraryTab = tab, error = null, loading = false) }
        if (tab == LibraryTab.CLOUD) loadFavourites()
    }
    fun refreshVisibleAccountContent() {
        if (!repo.signedIn.value || state.value.loading) return
        when (state.value.screen) {
            Screen.PROFILE -> { loadSelfProfile(); if (capabilities.recentComments) loadMyComments() }
            Screen.LIBRARY -> if (state.value.libraryTab == LibraryTab.CLOUD) loadFavourites()
            else -> Unit
        }
    }
    fun openFavourites() { mutable.update { it.copy(libraryTab = LibraryTab.CLOUD) }; tab(Screen.LIBRARY) }
    fun loadFavourites(sort: ComicSort = state.value.favouriteSort, more: Boolean = false) {
        if (!requireLogin() || more && state.value.loading) return
        val page = if (more) state.value.favouritePage + 1 else 1
        mutable.update { it.copy(favouriteSort = sort) }
        work { val values = repo.api.favourites(page, sort)
            mutable.update { it.copy(favourites = (if (more) it.favourites + values.items else values.items).distinctBy(Comic::id), favouritePage = values.page, favouritePages = values.pages) } }
    }
    fun toggleFavourite() {
        val comic = state.value.comic ?: return
        if (state.value.loading || state.value.offline || !requireLogin()) return
        work { val selected = repo.api.toggleFavourite(comic.id)
            mutable.update { it.copy(comic = it.comic?.takeIf { c -> c.id == comic.id }?.copy(isFavourite = selected) ?: it.comic,
                favourites = if (selected) listOf(comic.copy(isFavourite = true)) + it.favourites.filterNot { c -> c.id == comic.id } else it.favourites.filterNot { c -> c.id == comic.id }, notice = if (selected) "已加入云收藏" else "已取消云收藏") } }
    }
    private fun cancelProfileLoads() {
        profileJob?.cancel(); myCommentsJob?.cancel()
        mutable.update { it.copy(profileLoading = false, myCommentsLoading = false) }
    }
    fun loadSelfProfile() {
        if (!repo.signedIn.value) return
        loadCheckInStatus()
        profileJob?.cancel()
        mutable.update { it.copy(profileLoading = true, profileError = null) }
        profileJob = viewModelScope.launch {
            try { val profile = withContext(Dispatchers.IO) { repo.refreshProfile() }; if (container.accounts.accounts.value.firstOrNull { it.id == account.id }?.name != profile.name) container.accounts.rename(account.id, profile.name) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is PicaException && e.kind == PicaException.Kind.AUTH) repo.invalidateSession()
                mutable.update { it.copy(profileError = (e as? PicaException)?.message ?: "个人资料暂时无法加载") }
            } finally { if (isActive) mutable.update { it.copy(profileLoading = false) } }
        }
    }
    fun loadCheckInStatus() {
        if (!repo.signedIn.value || state.value.checkInBusy) return
        checkInStatusJob?.cancel()
        mutable.update { it.copy(checkInLoading = true, checkInError = null) }
        checkInStatusJob = viewModelScope.launch {
            try { val status = withContext(Dispatchers.IO) { repo.api.checkInStatus() }; mutable.update { it.copy(checkIn = status) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutable.update { it.copy(checkInError = (e as? PicaException)?.message ?: "签到状态暂时无法读取") } }
            finally { if (isActive) mutable.update { it.copy(checkInLoading = false) } }
        }
    }
    fun checkIn() {
        if (!requireLogin() || state.value.checkInBusy || state.value.checkInLoading) return
        checkInStatusJob?.cancel()
        mutable.update { it.copy(checkInBusy = true, checkInError = null) }
        viewModelScope.launch {
            try {
                val status = withContext(Dispatchers.IO) { repo.api.checkIn() }
                mutable.update { it.copy(checkIn = status, notice = "今日已签到") }
                loadSelfProfile()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // Resolve an uncertain POST through a read, without automatically replaying it.
                val confirmed = try { withContext(Dispatchers.IO) { repo.api.checkInStatus() } } catch (_: Exception) { null }
                mutable.update { it.copy(checkIn = confirmed ?: it.checkIn,
                    checkInError = if (confirmed?.signed == true) null else (e as? PicaException)?.message ?: "签到结果尚未确认，请刷新状态后查看") }
            } finally { mutable.update { it.copy(checkInBusy = false) } }
        }
    }
    fun selectXiangxiangSite(site: XiangxiangSite) {
        val api = repo.api as? XiangxiangClient ?: return
        if (state.value.siteSwitching) return
        mutable.update { it.copy(siteSwitching = true, siteError = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { api.selectSite(site) }
                container.network.selectXiangxiang(site)
                mutable.update { it.copy(connectedSite = api.currentOrigin().host, home = emptyList(), homeFeed = null, captchaImage = null, notice = "访问站点已切换") }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutable.update { it.copy(siteError = (e as? PicaException)?.message ?: "站点切换失败，请稍后重试") } }
            finally { mutable.update { it.copy(siteSwitching = false) } }
        }
    }
    fun openMyComments() {
        if (!requireLogin()) return
        navigate(Screen.MY_COMMENTS)
        loadMyComments()
    }
    fun loadMyComments(more: Boolean = false) {
        if (!capabilities.recentComments) return
        if (!repo.signedIn.value || more && state.value.myCommentsLoading) return
        val page = if (more) state.value.myCommentPage + 1 else 1
        myCommentsJob?.cancel()
        if (!more) {
            inlineJobs.values.forEach { it.cancel() }; inlineJobs.clear()
            mutable.update { it.copy(inlineReplies = emptyMap()) }
        }
        mutable.update { it.copy(myCommentsLoading = true, myCommentsError = null) }
        myCommentsJob = viewModelScope.launch {
            try {
                val values = withContext(Dispatchers.IO) { repo.api.myComments(page) }
                mutable.update { it.copy(myComments = (if (more) it.myComments + values.items else values.items).distinctBy(RecentComment::id),
                    myCommentPage = values.page, myCommentPages = values.pages, myCommentTotal = values.total) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is PicaException && e.kind == PicaException.Kind.AUTH) repo.invalidateSession()
                mutable.update { it.copy(myCommentsError = (e as? PicaException)?.message ?: "最近评论暂时无法加载，请重试") }
            } finally { if (isActive) mutable.update { it.copy(myCommentsLoading = false) } }
        }
    }
    fun updateBlocking(transform: (ContentBlockRules) -> ContentBlockRules) { container.blocking.update(transform) }
    fun revealComic() { state.value.comic?.let { comic -> mutable.update { it.copy(revealedComics = it.revealedComics + comic.id) } } }
    fun toggleInlineReplies(id: String) {
        val current = state.value.inlineReplies[id] ?: InlineRepliesState()
        mutable.update { it.copy(inlineReplies = it.inlineReplies + (id to current.copy(expanded = !current.expanded))) }
        if (!current.expanded && !current.loaded && !current.loading) loadInlineReplies(id)
    }
    fun loadInlineReplies(id: String, more: Boolean = false) {
        if (!repo.signedIn.value) return
        val current = state.value.inlineReplies[id] ?: InlineRepliesState(expanded = true)
        if (current.loading || more && current.page >= current.pages) return
        val page = if (more) current.page + 1 else 1
        mutable.update { it.copy(inlineReplies = it.inlineReplies + (id to current.copy(loading = true, error = null))) }
        inlineJobs[id] = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { repo.api.replies(id, page) }
                mutable.update { value ->
                    val row = value.inlineReplies[id] ?: return@update value
                    value.copy(inlineReplies = value.inlineReplies + (id to row.copy(loading = false, loaded = true,
                        items = (if (more) row.items + result.items else result.items).distinctBy(ComicComment::id), page = result.page, pages = result.pages, total = result.total)))
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is PicaException && e.kind == PicaException.Kind.AUTH) repo.invalidateSession()
                mutable.update { value -> val row = value.inlineReplies[id] ?: return@update value
                    value.copy(inlineReplies = value.inlineReplies + (id to row.copy(loading = false, error = (e as? PicaException)?.message ?: "回复暂时无法加载，请重试"))) }
            } finally { if (inlineJobs[id] === coroutineContext[Job]) inlineJobs.remove(id) }
        }
    }
    fun openInlineReply(comment: ComicComment, comicId: String?) {
        if (comment.hidden || comicId == null || state.value.inlineReplySending || !requireLogin()) return
        replyComposerJob?.cancel()
        mutable.update { it.copy(replyComposer = ReplyComposer(comment, comicId)) }
        replyComposerJob = viewModelScope.launch {
            try {
                val detail = withContext(Dispatchers.IO) { if (comicId == OfficialDiscussion.COMIC_ID) Comic(comicId, OfficialDiscussion.category.title) else repo.api.comic(comicId) }
                mutable.update { value -> if (value.replyComposer?.comment?.id != comment.id) value else value.copy(replyComposer = ReplyComposer(comment, comicId, loading = false, allowed = detail.allowComment)) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is PicaException && e.kind == PicaException.Kind.AUTH) repo.invalidateSession()
                mutable.update { value -> if (value.replyComposer?.comment?.id != comment.id) value else value.copy(replyComposer = ReplyComposer(comment, comicId, loading = false, error = (e as? PicaException)?.message ?: "暂时无法确认评论权限，请重试")) }
            }
        }
    }
    fun closeInlineReply() {
        if (state.value.inlineReplySending) return
        replyComposerJob?.cancel()
        mutable.update { it.copy(replyComposer = null) }
    }
    fun inlineDraftKey(form: ReplyComposer): String = "inline:${form.comicId}:${form.comment.id}"
    fun setInlineDraft(content: String) {
        val form = state.value.replyComposer ?: return
        if (content.length <= 1000) mutable.update { it.copy(commentDrafts = it.commentDrafts + (inlineDraftKey(form) to content)) }
    }
    fun sendInlineReply() {
        val form = state.value.replyComposer ?: return
        val key = inlineDraftKey(form)
        val content = state.value.commentDrafts[key].orEmpty()
        if (!form.allowed || form.loading || state.value.inlineReplySending || !repo.signedIn.value || content.isBlank() || content.trim().length > 1000) return
        mutable.update { it.copy(inlineReplySending = true, replyComposer = form.copy(error = null)) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { repo.api.postReply(form.comment.id, content) }
                val increment: (ComicComment) -> ComicComment = { if (it.id == form.comment.id) it.copy(replies = it.replies + 1) else it }
                for (i in replyBack.indices) replyBack[i] = replyBack[i].let { it.copy(parent = it.parent?.let(increment), replies = it.replies.map(increment)) }
                inlineJobs[form.comment.id]?.cancel()
                mutable.update { value ->
                    val rows = value.inlineReplies.mapValues { (id, row) -> row.copy(items = row.items.map(increment), loading = if (id == form.comment.id) false else row.loading) }
                    val target = (rows[form.comment.id] ?: InlineRepliesState()).copy(expanded = true, loading = false)
                    value.copy(replyComposer = null, inlineReplySending = false, notice = "回复已发送", blockUndo = null,
                        comments = value.comments.map(increment), pinnedComments = value.pinnedComments.map(increment), replies = value.replies.map(increment), replyParent = value.replyParent?.let(increment),
                        myComments = value.myComments.map { if (it.id == form.comment.id) it.copy(replies = it.replies + 1) else it },
                        inlineReplies = rows + (form.comment.id to target),
                        commentDrafts = if (value.commentDrafts[key] == content) value.commentDrafts - key else value.commentDrafts)
                }
                if (state.value.screen == Screen.COMMENTS && state.value.replyParent?.id == form.comment.id) loadComments() else loadInlineReplies(form.comment.id)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is PicaException && e.kind == PicaException.Kind.AUTH) repo.invalidateSession()
                mutable.update { value -> value.copy(replyComposer = value.replyComposer?.copy(error = if (e is PicaException && e.kind !in setOf(PicaException.Kind.NETWORK, PicaException.Kind.SERVICE)) e.message else "发送未确认，请先刷新回复查看，避免重复发送")) }
            } finally { mutable.update { it.copy(inlineReplySending = false) } }
        }
    }
    fun showUser(user: UserProfile) { mutable.update { it.copy(viewedUser = user) } }
    fun closeUserDetails() { mutable.update { it.copy(viewedUser = null) } }
    fun showAvatar(user: UserProfile) { if (user.avatarUrl.isNotBlank()) mutable.update { it.copy(avatarPreview = user) } }
    fun closeAvatar() { mutable.update { it.copy(avatarPreview = null) } }
    fun updatePreferences(transform: (AppPreferences) -> AppPreferences) { container.settings.update(transform) }
    fun clearImageCache() {
        if (state.value.clearingCache) return
        mutable.update { it.copy(clearingCache = true) }
        viewModelScope.launch {
            try {
                val loader = coil.Coil.imageLoader(container.appContext)
                withContext(Dispatchers.IO) { loader.diskCache?.clear() }
                loader.memoryCache?.clear()
                mutable.update { it.copy(notice = "临时图片缓存已清除") }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { mutable.update { it.copy(notice = "缓存暂时无法清除，请重试") } }
            finally { mutable.update { it.copy(clearingCache = false) } }
        }
    }
    fun setReadingMode(mode: ReadingMode) {
        if (mode == state.value.readingMode) return
        cancelNextChapter()
        mutable.update { value -> value.copy(readingMode = mode, readerSessionId = value.readerSessionId + 1,
            readerChapters = value.chapter?.let { listOf(ReaderChapter(it, value.images)) }.orEmpty()) }
        container.readerSettings.setMode(mode)
    }
    fun commentDraftKey(): String = "${state.value.comic?.id}:${state.value.replyParent?.id.orEmpty()}"
    fun setCommentDraft(content: String) {
        if (content.length <= 1000) mutable.update { it.copy(commentDrafts = it.commentDrafts + (commentDraftKey() to content)) }
    }
    fun openComments() {
        if (state.value.offline || !requireLogin()) return
        navigate(Screen.COMMENTS)
        replyBack.clear()
        mutable.update { it.copy(comments = emptyList(), pinnedComments = emptyList(), replyParent = null, replies = emptyList(),
            commentError = null, historyCommentId = null, commentContextReady = true, replyUnavailable = false, isOfficialDiscussion = false) }
        loadComments()
    }
    fun openOfficialDiscussion() {
        if (!requireLogin()) return
        navigate(Screen.COMMENTS)
        replyBack.clear()
        mutable.update { it.copy(comic = Comic(OfficialDiscussion.COMIC_ID, OfficialDiscussion.category.title, allowDownload = false),
            requestedComicId = OfficialDiscussion.COMIC_ID, chapters = emptyList(), offline = false,
            comments = emptyList(), pinnedComments = emptyList(), replyParent = null, replies = emptyList(),
            commentPage = 1, commentPages = 1, commentTotal = 0, replyPage = 1, replyPages = 1,
            historyCommentId = null, commentError = null, isOfficialDiscussion = true, commentContextReady = true, replyUnavailable = false) }
        loadComments()
    }
    fun openCommentWork() {
        val comic = state.value.comic ?: return
        if (state.value.screen != Screen.COMMENTS || state.value.isOfficialDiscussion) return
        // Keep the comic and current thread in memory, including while the detail request loads.
        navigate(Screen.DETAIL)
        work {
            val detail = repo.comic(comic.id)
            mutable.update { it.copy(comic = detail, requestedComicId = detail.id, commentContextReady = true) }
            val chapters = repo.chapters(comic.id)
            mutable.update { it.copy(chapters = chapters) }
        }
    }
    fun openCommentHistory(comment: RecentComment) {
        val comicId = comment.comicId ?: return
        if (!requireLogin()) return
        navigate(Screen.COMMENTS)
        replyBack.clear()
        val board = comicId == OfficialDiscussion.COMIC_ID
        val user = comment.user ?: state.value.selfProfile ?: UserProfile("", "我")
        val target = ComicComment(comment.id, user.name, comment.content, comment.createdAt, comment.likes, comment.replies,
            comment.isLiked, user = user, parentId = comment.parentId, hidden = comment.hidden)
        mutable.update { it.copy(comic = Comic(comicId, if (board) OfficialDiscussion.category.title else comment.comicTitle, allowComment = board, allowDownload = !board), requestedComicId = comicId, chapters = emptyList(),
            offline = false, comments = emptyList(), pinnedComments = emptyList(), replyParent = target, replies = emptyList(), replyPage = 1, replyPages = 1,
            commentError = null, historyCommentId = comment.id, isOfficialDiscussion = board, commentContextReady = board, replyUnavailable = comment.hidden) }
        loadComments()
    }
    fun showAllComments() {
        commentJob?.cancel(); replyBack.clear()
        mutable.update { it.copy(replyParent = null, replies = emptyList(), comments = emptyList(), pinnedComments = emptyList(),
            replyUnavailable = false, commentError = null) }
        loadComments()
    }
    fun openReplies(parent: ComicComment) {
        val value = state.value
        if (parent.hidden || parent.id == value.replyParent?.id) return
        commentJob?.cancel()
        replyBack += ReplyFrame(value.replyParent, value.replies, value.replyPage, value.replyPages, value.replyUnavailable)
        mutable.update { it.copy(replyParent = parent, replies = emptyList(), replyPage = 1, replyPages = 1,
            commentError = null, replyUnavailable = false) }
        loadComments()
    }
    fun loadComments(more: Boolean = false) {
        val comic = state.value.comic ?: return
        if (more && state.value.commentLoading) return
        val parent = state.value.replyParent
        val page = if (!more) 1 else (if (parent != null) state.value.replyPage else state.value.commentPage) + 1
        commentJob?.cancel()
        mutable.update { it.copy(commentLoading = true, commentError = null) }
        commentJob = viewModelScope.launch {
            try {
                if (!state.value.commentContextReady) {
                    val detail = withContext(Dispatchers.IO) { repo.api.comic(comic.id) }
                    mutable.update { it.copy(comic = detail, commentContextReady = true) }
                }
                val values = withContext(Dispatchers.IO) { if (parent == null) repo.api.comments(comic.id, page) else repo.api.replies(parent.id, page) }
                mutable.update { if (parent == null) it.copy(
                    comments = (if (more) it.comments + values.items else values.items).distinctBy { c -> c.id },
                    pinnedComments = if (more) it.pinnedComments else values.pinned, commentPage = values.page, commentPages = values.pages, commentTotal = values.total,
                ) else it.copy(replies = (if (more) it.replies + values.items else values.items).distinctBy { c -> c.id }, replyPage = values.page, replyPages = values.pages,
                    replyParent = it.replyParent?.copy(replies = values.total), replyUnavailable = parent.hidden) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                if (e is PicaException && e.kind == PicaException.Kind.AUTH) repo.invalidateSession()
                val missing = (e as? PicaException)?.httpStatus == 404
                mutable.update { it.copy(replyUnavailable = missing || it.replyUnavailable, commentError = if (missing && it.historyCommentId != null)
                    "原评论或作品暂不可用，可查看作品评论区" else (e as? PicaException)?.message ?: "评论暂时无法加载，请重试") }
            } finally { if (isActive) mutable.update { it.copy(commentLoading = false) } }
        }
    }
    fun sendComment(content: String) {
        val value = state.value
        val comic = value.comic ?: return
        if (value.commentSending || !repo.signedIn.value || value.offline || !comic.allowComment || !value.commentContextReady || value.replyUnavailable) return
        if (content.isBlank() || content.trim().length > 1000) return
        val parent = value.replyParent
        val draftKey = commentDraftKey()
        mutable.update { it.copy(commentSending = true, commentError = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { if (parent == null) repo.api.postComment(comic.id, content) else repo.api.postReply(parent.id, content) }
                val increment: (ComicComment) -> ComicComment = { if (it.id == parent?.id) it.copy(replies = it.replies + 1) else it }
                for (i in replyBack.indices) replyBack[i] = replyBack[i].let { it.copy(parent = it.parent?.let(increment), replies = it.replies.map(increment)) }
                mutable.update { current ->
                    current.copy(commentSent = current.commentSent + 1, notice = "评论已发送", comments = current.comments.map(increment),
                        pinnedComments = current.pinnedComments.map(increment), replyParent = current.replyParent?.let(increment),
                        commentDrafts = if (current.commentDrafts[draftKey] == content) current.commentDrafts - draftKey else current.commentDrafts)
                }
                if (state.value.screen == Screen.COMMENTS && state.value.comic?.id == comic.id && state.value.replyParent?.id == parent?.id) loadComments()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                if (e is PicaException && e.kind == PicaException.Kind.AUTH) repo.invalidateSession()
                mutable.update { it.copy(commentError = if (e is PicaException && e.kind !in setOf(PicaException.Kind.NETWORK, PicaException.Kind.SERVICE)) e.message else "发送未确认，请先刷新列表查看，避免重复发送") }
            } finally { mutable.update { it.copy(commentSending = false) } }
        }
    }
    fun likeComment(comment: ComicComment) {
        if (!repo.signedIn.value || comment.id in state.value.commentLikeBusy) return
        mutable.update { it.copy(commentLikeBusy = it.commentLikeBusy + comment.id) }
        viewModelScope.launch {
            try {
                val liked = withContext(Dispatchers.IO) { repo.api.toggleCommentLike(comment.id) }
                val update: (ComicComment) -> ComicComment = { c -> if (c.id != comment.id) c else c.copy(isLiked = liked, likes = (c.likes + if (liked == c.isLiked) 0 else if (liked) 1 else -1).coerceAtLeast(0)) }
                for (i in replyBack.indices) replyBack[i] = replyBack[i].let { it.copy(parent = it.parent?.let(update), replies = it.replies.map(update)) }
                mutable.update { it.copy(comments = it.comments.map(update), pinnedComments = it.pinnedComments.map(update), replies = it.replies.map(update), replyParent = it.replyParent?.let(update)) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                if (e is PicaException && e.kind == PicaException.Kind.AUTH) repo.invalidateSession()
                mutable.update { it.copy(commentError = (e as? PicaException)?.message ?: "点赞未确认，请刷新评论") }
            } finally { mutable.update { it.copy(commentLikeBusy = it.commentLikeBusy - comment.id) } }
        }
    }
    fun openSearch(category: String? = null) {
        navigate(Screen.SEARCH)
        if (category != null) mutable.update { it.copy(searchCategories = setOf(category), results = emptyList(), currentPage = 1, totalPages = 1, searchSubmitted = false) }
        if (repo.signedIn.value && state.value.categories.none { it.id != OfficialDiscussion.category.id } && !state.value.categoriesLoading) loadCategories()
    }
    fun search(query: String, more: Boolean = false, sort: SearchSort = state.value.searchSort, categories: Set<String> = state.value.searchCategories) {
        if (!requireLogin() || more && state.value.loading) return
        // A subsequent page always uses the exact applied criteria, even if a draft changed.
        val keyword = if (more) state.value.query else query.trim()
        val appliedSort = if (more) state.value.searchSort else sort
        val appliedCategories = if (more) state.value.searchCategories else categories.filter(String::isNotBlank).toSet()
        val page = if (more) state.value.currentPage + 1 else 1
        mutable.update { it.copy(query = keyword, searchSort = appliedSort, searchCategories = appliedCategories, searchSubmitted = true,
            results = if (more) it.results else emptyList(), currentPage = if (more) it.currentPage else 1, totalPages = if (more) it.totalPages else 1) }
        work {
            val values = repo.search(keyword, page, appliedSort, appliedCategories)
            mutable.update { it.copy(results = (if (more) it.results + values.items else values.items).distinctBy(Comic::id), currentPage = values.page, totalPages = values.pages) }
        }
    }
    fun openComic(id: String, offline: Boolean = false) {
        navigate(Screen.DETAIL)
        mutable.update { it.copy(comic = null, requestedComicId = id, chapters = emptyList(), lastRead = null, chapterProgress = emptyMap(), offline = offline, isOfficialDiscussion = false) }
        work {
            val c = repo.comic(id, offline)
            mutable.update { it.copy(comic = c) }
            val eps = repo.chapters(id, offline)
            mutable.update { it.copy(chapters = eps) }
        }
    }
    fun toggleChapterSort() {
        container.readerSettings.setChapterSort(if (container.readerSettings.chapterSort.value == ChapterSort.ASCENDING) ChapterSort.DESCENDING else ChapterSort.ASCENDING)
    }
    fun continueReading() {
        val c = state.value.comic ?: return
        val chapters = state.value.chapters
        viewModelScope.launch {
            progressSaveJob?.join()
            val saved = withContext(Dispatchers.IO) { repo.progress(c.id) }
            val chapter = chapters.firstOrNull { it.order == saved?.chapterOrder } ?: chapters.firstOrNull()
            if (chapter != null) openChapter(chapter)
        }
    }
    fun openChapter(chapter: Chapter, forceOffline: Boolean = state.value.offline) {
        val c = state.value.comic ?: return
        if (state.value.screen != Screen.READER) navigate(Screen.READER)
        cancelNextChapter()
        mutable.update { it.copy(chapter = chapter, images = emptyList(), readerChapters = emptyList(), readerSessionId = it.readerSessionId + 1, offline = forceOffline) }
        work {
            val pages = repo.readerPages(c.id, chapter.order, forceOffline)
            progressSaveJob?.join()
            val saved = repo.chapterProgress(c.id, chapter.order)
            val initial = saved?.pageIndex?.coerceIn(0, pages.lastIndex) ?: 0
            withContext(Dispatchers.Main.immediate) { saveProgress(c.id, chapter.order, initial, pages.size) }
            mutable.update { it.copy(images = pages, initialPage = initial, readerChapters = listOf(ReaderChapter(chapter, pages))) }
        }
    }
    fun adjacentChapter(direction: Int) {
        val chapters = state.value.chapters
        val index = chapters.indexOfFirst { it.order == state.value.chapter?.order }
        chapters.getOrNull(index + direction)?.let { openChapter(it) }
    }
    fun openDownloaded(record: DownloadRecord) {
        navigate(Screen.READER)
        cancelNextChapter()
        mutable.update { it.copy(comic = null, chapter = Chapter("", record.chapterTitle, record.chapterOrder), images = emptyList(),
            readerChapters = emptyList(), readerSessionId = it.readerSessionId + 1, offline = true) }
        work {
            val c = repo.comic(record.remoteComicId, offline = true)
            val eps = repo.chapters(c.id, offline = true)
            val chapter = eps.firstOrNull { it.order == record.chapterOrder } ?: Chapter("", record.chapterTitle, record.chapterOrder)
            val pages = repo.readerPages(c.id, chapter.order, offline = true)
            progressSaveJob?.join()
            val saved = repo.chapterProgress(c.id, chapter.order)
            val initial = saved?.pageIndex?.coerceIn(0, pages.lastIndex) ?: 0
            mutable.update { it.copy(comic = c, chapters = eps, chapter = chapter, images = pages, initialPage = initial,
                readerChapters = listOf(ReaderChapter(chapter, pages))) }
            withContext(Dispatchers.Main.immediate) { saveProgress(c.id, chapter.order, initial, pages.size) }
        }
    }
    private fun cancelNextChapter() {
        nextChapterJob?.cancel()
        nextChapterJob = null
        mutable.update { it.copy(nextChapterLoading = false, nextChapterError = null) }
    }
    fun loadNextReaderChapter(retry: Boolean = false) {
        val value = state.value
        if (value.screen != Screen.READER || value.readingMode != ReadingMode.VERTICAL || !value.preferences.autoLoadNextChapter ||
            value.loading || value.nextChapterLoading || value.nextChapterError != null && !retry) return
        val comic = value.comic ?: return
        val next = value.nextReaderChapter() ?: return
        val sessionId = value.readerSessionId
        mutable.update { it.copy(nextChapterLoading = true, nextChapterError = null) }
        nextChapterJob = viewModelScope.launch {
            try {
                val pages = withContext(Dispatchers.IO) { repo.readerPages(comic.id, next.order, value.offline) }
                mutable.update { current ->
                    if (current.readerSessionId == sessionId && current.screen == Screen.READER && current.preferences.autoLoadNextChapter)
                        current.copy(readerChapters = current.readerChapters + ReaderChapter(next, pages)) else current
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is PicaException && e.kind == PicaException.Kind.AUTH) repo.invalidateSession()
                mutable.update { if (it.readerSessionId == sessionId) it.copy(nextChapterError = if (value.offline) "下一章尚未完整下载" else
                    (e as? PicaException)?.message ?: "下一章加载失败") else it }
            } finally {
                if (isActive) mutable.update { if (it.readerSessionId == sessionId) it.copy(nextChapterLoading = false) else it }
            }
        }
    }
    fun recordReaderPosition(id: String, sessionId: Long, order: Int, index: Int, pageCount: Int, persist: Boolean, lastPageVisible: Boolean = false) {
        val value = state.value
        if (value.comic?.id != id || value.readerSessionId != sessionId) {
            // An old list can dispose after a manual chapter or mode switch.
            if (persist) saveProgress(id, order, index, pageCount, makeCurrent = false, lastPageVisible = lastPageVisible)
            return
        }
        val section = value.readerChapters.firstOrNull { it.chapter.order == order } ?: return
        if (value.chapter?.order != order || value.initialPage != index) {
            mutable.update { it.copy(chapter = section.chapter, images = section.pages, initialPage = index) }
        }
        val previous = value.chapter?.order ?: order
        if (value.readingMode == ReadingMode.VERTICAL && order > previous) {
            value.readerChapters.filter { it.chapter.order >= previous && it.chapter.order < order }.forEach { passed ->
                saveProgress(id, passed.chapter.order, passed.pages.lastIndex, passed.pages.size, makeCurrent = false)
            }
        }
        if (persist || order != previous) saveProgress(id, order, index, pageCount, lastPageVisible = lastPageVisible)
    }
    private fun saveProgress(id: String, order: Int, index: Int, pageCount: Int, makeCurrent: Boolean = true, lastPageVisible: Boolean = false) {
        val previous = progressSaveJob
        progressSaveJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Flush queued positions even when account switching or Activity teardown clears this ViewModel.
            withContext(NonCancellable) {
                previous?.join()
                try { withContext(Dispatchers.IO) { repo.saveProgress(id, order, index, pageCount, makeCurrent, lastPageVisible) } }
                catch (_: Exception) { mutable.update { it.copy(notice = "阅读进度保存失败，请检查设备存储空间") } }
            }
        }
    }
    fun download(chapters: List<Chapter>) {
        val comic = state.value.comic ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                chapters.forEach { downloads.enqueue(comic, it) }
                mutable.update { it.copy(notice = "已加入 ${chapters.size} 个章节的下载队列") }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { failed(e) }
        }
    }
    fun pause(key: String) { downloadAction { downloads.pause(key) } }
    fun resume(key: String) { downloadAction { downloads.resume(key) } }
    private fun downloadAction(action: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try { action() } catch (e: CancellationException) { throw e } catch (e: Exception) { failed(e) }
        }
    }
    fun logout() {
        cancelProfileLoads()
        cancelNextChapter()
        loadingJob?.cancel()
        inlineJobs.values.forEach { it.cancel() }; inlineJobs.clear(); replyComposerJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            state.value.downloads.filter { it.state in setOf(DownloadRecord.QUEUED, DownloadRecord.RUNNING) }.forEach { downloads.pause(it.chapterKey) }
            repo.logout()
            mutable.update { it.copy(home = emptyList(), homeFeed = null, results = emptyList(), comic = null, chapters = emptyList(), images = emptyList(), favourites = emptyList(), selfProfile = null, checkIn = null, checkInError = null, myComments = emptyList(), myCommentPage = 1, myCommentPages = 1, myCommentTotal = 0, profileError = null, myCommentsError = null, viewedUser = null, avatarPreview = null) }
            withContext(Dispatchers.Main) { tab(Screen.PROFILE) }
        }
    }
}
