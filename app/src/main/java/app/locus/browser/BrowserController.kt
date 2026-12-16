package app.locus.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.MainThread
import app.locus.agent.Browser
import app.locus.agent.Page
import app.locus.agent.WebElement
import app.locus.agent.WebException
import app.locus.agent.WebUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlin.coroutines.resume

data class BrowserState(
    val url: String = "",
    val title: String = "",
    val loading: Boolean = false,
    val canBack: Boolean = false,
    val canForward: Boolean = false,
    /** The agent used the browser during the task that is running now. */
    val agentActive: Boolean = false,
)

/**
 * One app-wide WebView shared by the agent tools and the Browser screen, so the user can watch the agent and log in
 * to sites themselves (cookies persist). It is created lazily on the main thread with the application context; the
 * Browser screen swaps in the Activity context while it shows the view (needed for select pop-ups and dialogs).
 * No JavaScript interface is exposed to pages; the agent only uses evaluateJavascript.
 */
class BrowserController(private val app: Context) : Browser {
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = _state.asStateFlow()
    private var web: WebView? = null

    val userAgent: String by lazy { WebSettings.getDefaultUserAgent(app) }

    @MainThread
    fun view(): WebView = web ?: WebView(MutableContextWrapper(app)).also { setup(it); web = it }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setup(w: WebView) {
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            safeBrowsingEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
        CookieManager.getInstance().setAcceptCookie(true)
        w.setDownloadListener { _, _, _, _, _ -> } // downloads are disabled
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = WebUrl.check(request.url.toString()) == null
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = sync(view, loading = true)
            override fun onPageFinished(view: WebView, url: String?) = sync(view, loading = false)
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) = sync(view)
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // Without this a renderer crash kills the app. Drop the dead view; the next use creates a new one.
                if (web === view) { web = null; _state.value = BrowserState() }
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, title: String?) = sync(view)
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback) = callback.invoke(origin, false, false)
        }
        // Give the page a phone-sized viewport even while no screen shows it, so layout and scrolling work for the agent.
        val dm = app.resources.displayMetrics
        w.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        w.layout(0, 0, dm.widthPixels, dm.heightPixels)
    }

    private fun sync(w: WebView, loading: Boolean = _state.value.loading) = _state.update {
        it.copy(url = w.url.orEmpty(), title = w.title.orEmpty(), loading = loading, canBack = w.canGoBack(), canForward = w.canGoForward())
    }

    // --- Browser screen ---

    /** Moves the shared WebView into a new parent (the Browser screen), using that screen's context. */
    @MainThread
    fun attach(screen: Context): WebView = view().also { w ->
        (w.parent as? ViewGroup)?.removeView(w)
        (w.context as MutableContextWrapper).baseContext = screen
    }

    @MainThread
    fun detach(w: WebView) {
        (w.parent as? ViewGroup)?.removeView(w)
        (w.context as MutableContextWrapper).baseContext = app
    }

    @MainThread fun load(url: String) { WebUrl.check(url)?.let { view().loadUrl(it) } }
    @MainThread fun goBack() { web?.takeIf { it.canGoBack() }?.goBack() }
    @MainThread fun goForward() { web?.takeIf { it.canGoForward() }?.goForward() }
    @MainThread fun reload() { web?.reload() }
    @MainThread fun resume() { web?.onResume() }
    @MainThread fun pause() { web?.onPause(); CookieManager.getInstance().flush() }

    /** Called when an agent task ends. */
    fun agentFinished() = _state.update { it.copy(agentActive = false) }

    // --- Agent tools (all WebView access on the main thread) ---

    private fun touched() = _state.update { it.copy(agentActive = true) }

    private suspend fun awaitLoad() {
        withTimeoutOrNull(20_000) { state.first { !it.loading } }
        delay(400) // pages often render content just after onPageFinished
    }

    private suspend fun js(script: String): String = withTimeoutOrNull(10_000) {
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { c -> view().evaluateJavascript(script) { if (c.isActive) c.resume(it ?: "null") } }
        }
    } ?: throw WebException("The page did not respond.")

    /** evaluateJavascript returns JSON; our scripts return JSON.stringify(...) or null. */
    private fun unwrap(raw: String): String? = if (raw == "null") null else json.decodeFromString(String.serializer(), raw)

    override suspend fun open(url: String) {
        touched()
        val ok = withContext(Dispatchers.Main) { WebUrl.check(url)?.let { _state.update { s -> s.copy(loading = true) }; view().loadUrl(it) } != null }
        if (!ok) throw WebException("Only http and https web addresses can be opened.")
        awaitLoad()
    }

    override suspend fun page(): Page {
        touched()
        return unwrap(js(SNAPSHOT))?.let { json.decodeFromString(Page.serializer(), it) } ?: Page(state.value.url, state.value.title, "")
    }

    override suspend fun element(id: Int): WebElement? = unwrap(js(call("locusElement($id)")))?.let { json.decodeFromString(WebElement.serializer(), it) }

    override suspend fun click(id: Int) {
        touched()
        if (js(call("locusClick($id)")) != "true") throw WebException("Element $id is gone. Call browser_read again.")
        delay(700) // a click may start a navigation; give it time to begin
        awaitLoad()
    }

    override suspend fun type(id: Int, text: String, submit: Boolean) {
        touched()
        if (js(call("locusType($id, ${JsonPrimitive(text)}, $submit)")) != "true") throw WebException("Could not type into element $id (for a select, use an option's text).")
        if (submit) { delay(700); awaitLoad() }
    }

    override suspend fun back(): Boolean {
        touched()
        val went = withContext(Dispatchers.Main) { web?.takeIf { it.canGoBack() }?.let { _state.update { s -> s.copy(loading = true) }; it.goBack(); true } ?: false }
        if (went) awaitLoad()
        return went
    }

    override suspend fun scroll(down: Boolean) {
        touched()
        js("window.scrollBy(0, ${if (down) 1 else -1} * window.innerHeight * 0.8)")
        delay(300)
    }

    private companion object {
        /** Runs [expr] with the helpers in a private scope, so nothing is added to the page's globals. */
        fun call(expr: String) = "(function(){$PRELUDE\nreturn $expr;})()"

        val PRELUDE = """
            function locusKind(e){var t=e.tagName.toLowerCase(),y=(e.type||'').toLowerCase();
              if(t==='a'&&e.hasAttribute('href'))return 'link';if(t==='select')return 'select';if(t==='textarea')return 'input';
              if(t==='input'){if(['submit','button','reset','image','file'].indexOf(y)>=0)return 'button';if(y==='checkbox'||y==='radio')return y;return 'input';}
              return 'button';}
            function locusLabel(e,k){var v=(k==='button')?(e.value||''):'';
              return (e.getAttribute('aria-label')||(k==='input'||k==='select'?'':e.innerText)||e.getAttribute('placeholder')||v||e.title||e.name||e.getAttribute('alt')||'').replace(/\s+/g,' ').trim().slice(0,80);}
            function locusInfo(e,id){var k=locusKind(e);return {id:id,kind:k,label:locusLabel(e,k),href:(k==='link'&&typeof e.href==='string')?e.href:'',type:(e.type||'').toLowerCase(),page:location.href};}
            function locusFind(id){return document.querySelector('[data-locus-id="'+id+'"]');}
            function locusElement(id){var e=locusFind(id);return e?JSON.stringify(locusInfo(e,id)):null;}
            function locusClick(id){var e=locusFind(id);if(!e)return false;e.scrollIntoView({block:'center'});e.click();return true;}
            function locusType(id,v,submit){var e=locusFind(id);if(!e)return false;e.focus();
              if(e.tagName==='SELECT'){var o=Array.prototype.find.call(e.options,function(o){return o.text.trim()===v||o.value===v;});if(!o)return false;e.value=o.value;}
              else{var p=e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
                Object.getOwnPropertyDescriptor(p,'value').set.call(e,v);e.dispatchEvent(new Event('input',{bubbles:true}));}
              e.dispatchEvent(new Event('change',{bubbles:true}));
              if(submit){var k={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true};
                var go=e.dispatchEvent(new KeyboardEvent('keydown',k));e.dispatchEvent(new KeyboardEvent('keyup',k));
                if(go&&e.form){if(e.form.requestSubmit)e.form.requestSubmit();else e.form.submit();}}
              return true;}
        """.trimIndent()

        /** Numbers visible interactive elements from the current scroll position down and returns text from there. */
        val SNAPSHOT = """
            (function(){$PRELUDE
              document.querySelectorAll('[data-locus-id]').forEach(function(e){e.removeAttribute('data-locus-id');});
              var els=[],q=document.querySelectorAll('a[href],button,input,select,textarea,[role=button],[role=link],[onclick]');
              for(var i=0;i<q.length&&els.length<60;i++){var e=q[i];
                if((e.type||'').toLowerCase()==='hidden'||e.disabled||e.getClientRects().length===0||e.getBoundingClientRect().bottom<0)continue;
                var id=els.length+1;e.setAttribute('data-locus-id',String(id));var x=locusInfo(e,id);x.page='';els.push(x);}
              var full=document.body?document.body.innerText:'',h=Math.max(1,document.documentElement.scrollHeight),s=Math.floor(full.length*window.scrollY/h);
              return JSON.stringify({url:location.href,title:document.title,text:full.slice(s,s+8000),els:els});})()
        """.trimIndent()
    }
}
