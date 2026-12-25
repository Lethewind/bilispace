package dev.lethewind.bilispace.state

import dev.lethewind.bilispace.api.*
import dev.lethewind.bilispace.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Login has its own temporary store. Only commit a session after nav confirms the account. */
internal class LoginSession(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<MainBrowseUiState>,
    private val cookies: BiliCookieStore,
    private val server: () -> LanLoginCompanionServer,
    private val client: (BiliCookieStore) -> BiliApiClient,
    private val signedIn: (UserProfile) -> Unit,
) {
    private var companion: LanLoginCompanionServer? = null
    private var job: Job? = null
    private val current get() = state.value.qrLogin

    private fun show(login: QrLoginState) = state.update { it.copy(qrLogin = login) }

    private fun cancel() {
        companion?.retire()
        companion = null
        job?.cancel()
    }

    fun dismiss() {
        cancel()
        show(QrLoginState())
    }

    fun select(method: LoginMethod) {
        cancel()
        show(QrLoginState(true, method = method))
        if (method != LoginMethod.WEB_LOGIN) start(method, null)
    }

    fun webLogin(header: String) {
        if (!current.visible || current.method != LoginMethod.WEB_LOGIN || job?.isActive == true) return
        start(LoginMethod.WEB_LOGIN, header)
    }

    private suspend fun awaitScan(api: BiliApiClient, qr: QrLoginState): Boolean =
        withTimeoutOrNull(QR_SESSION_MS) {
            repeat(90) {
                delay(1800)
                when (val status = api.pollQrCode(qr.qrcodeKey)) {
                    QrLoginStatus.SUCCESS -> return@withTimeoutOrNull true
                    QrLoginStatus.EXPIRED -> return@withTimeoutOrNull false
                    else -> show(current.copy(status = status))
                }
            }
            false
        } ?: false

    private fun start(method: LoginMethod, header: String?) {
        val pending = BiliCookieStore(emptyMap()) {}
        pending.save(cookies.header(true).split("; "))
        show(QrLoginState(true, QrLoginStatus.LOADING, method = method))
        job = scope.launch {
            var lan: LanLoginCompanionServer? = null
            try {
                if (header != null && !pending.importWebLogin(header)) {
                    show(current.copy(status = QrLoginStatus.ERROR, message = "网页登录凭证不完整，请重新登录"))
                    return@launch
                }
                val api = client(pending)
                if (header == null) {
                    if (method == LoginMethod.LAN_COMPANION) {
                        lan = server()
                        companion = lan
                    }
                    val qr = api.generateQrCode()
                    val address = withContext(Dispatchers.IO) { lan?.start(qr.qrUrl).orEmpty() }
                    show(qr.copy(method = method, lanUrl = address))
                    val confirmed = awaitScan(api, qr)
                    lan?.retire()
                    if (!confirmed) {
                        show(QrLoginState(true, QrLoginStatus.EXPIRED, method = method))
                        return@launch
                    }
                }
                val user = api.fetchUserProfile() ?: throw BiliApiException(-101, "无法获取登录信息")
                ensureActive()
                cookies.commitLogin(pending)
                lan?.markSuccess()
                signedIn(user)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                val message = if (header == null) e.uiMessage() else when (e) {
                    is java.io.IOException -> "网络连接失败，请检查网络后重试网页登录"
                    else -> "网页登录验证失败，请重新登录"
                }
                show(QrLoginState(true, QrLoginStatus.ERROR, message = message, method = method))
            } finally {
                lan?.retire()
                if (companion === lan) companion = null
                if (lan != null) withContext(NonCancellable + Dispatchers.IO) { lan.close() }
            }
        }
    }
}
